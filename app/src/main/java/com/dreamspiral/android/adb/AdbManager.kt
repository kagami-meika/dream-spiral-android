package com.dreamspiral.android.adb

import android.content.Context
import android.os.Build
import android.util.Base64
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.security.PrivateKey
import java.security.cert.Certificate

enum class AdbConnectionStatus {
    DISCONNECTED,
    PAIRING,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class AdbUiState(
    val status: AdbConnectionStatus = AdbConnectionStatus.DISCONNECTED,
    val message: String = "未连接无线调试",
    val connectedEndpoint: String? = null,
    val detectedSavePath: String? = null
)

class AdbManager private constructor(context: Context) : AbsAdbConnectionManager() {
    companion object {
        const val SEED_FILE_NAME = "D431CBD808398A085F4F075B89C9715A690983600001F768"
        const val HP_FILE_NAME = "8E3191D74A308B0E7562394E9AD764745B22F15E73399550"

        @Volatile
        private var instance: AdbManager? = null

        fun getInstance(context: Context): AdbManager {
            return instance ?: synchronized(this) {
                instance ?: AdbManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val certStore = AdbCertStore(context.applicationContext)
    private val ioMutex = Mutex()

    private val _uiState = MutableStateFlow(AdbUiState())
    val uiState: StateFlow<AdbUiState> = _uiState.asStateFlow()

    init {
        api = Build.VERSION.SDK_INT
    }

    override fun getPrivateKey(): PrivateKey = certStore.privateKey

    override fun getCertificate(): Certificate = certStore.certificate

    override fun getDeviceName(): String = "DreamSpiralAndroid"

    suspend fun pairDevice(host: String, port: Int, pairingCode: String): Result<Boolean> =
        withContext(Dispatchers.IO) {
            ioMutex.withLock {
                _uiState.value = _uiState.value.copy(
                    status = AdbConnectionStatus.PAIRING,
                    message = "正在向 $host:$port 配对…"
                )
                try {
                    val ok = pair(host, port, pairingCode.trim())
                    if (ok) {
                        _uiState.value = _uiState.value.copy(
                            status = AdbConnectionStatus.CONNECTING,
                            message = "配对成功，正在等待无线调试连接端口…"
                        )
                        Result.success(true)
                    } else {
                        _uiState.value = _uiState.value.copy(
                            status = AdbConnectionStatus.ERROR,
                            message = "配对失败：请核对 6 位配对码是否过期"
                        )
                        Result.success(false)
                    }
                } catch (t: Throwable) {
                    _uiState.value = _uiState.value.copy(
                        status = AdbConnectionStatus.ERROR,
                        message = "配对异常：${t.message ?: t.javaClass.simpleName}"
                    )
                    Result.failure(t)
                }
            }
        }

    suspend fun connectDevice(host: String, port: Int): Result<Boolean> =
        withContext(Dispatchers.IO) {
            ioMutex.withLock {
                _uiState.value = _uiState.value.copy(
                    status = AdbConnectionStatus.CONNECTING,
                    message = "正在连接 $host:$port…"
                )
                try {
                    val ok = connect(host, port)
                    if (ok) {
                        val save = locateSavePathInternal()
                        _uiState.value = AdbUiState(
                            status = AdbConnectionStatus.CONNECTED,
                            message = if (save != null) "已连接并定位到存档" else "已连接 ADB（暂未找到游戏存档）",
                            connectedEndpoint = "$host:$port",
                            detectedSavePath = save
                        )
                        Result.success(true)
                    } else {
                        _uiState.value = _uiState.value.copy(
                            status = AdbConnectionStatus.ERROR,
                            message = "连接失败：请确认已配对且无线调试已开启"
                        )
                        Result.success(false)
                    }
                } catch (t: Throwable) {
                    _uiState.value = _uiState.value.copy(
                        status = AdbConnectionStatus.ERROR,
                        message = "连接异常：${t.message ?: t.javaClass.simpleName}"
                    )
                    Result.failure(t)
                }
            }
        }

    suspend fun disconnectDevice() = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            try {
                disconnect()
            } catch (_: Throwable) {
            }
            _uiState.value = AdbUiState(
                status = AdbConnectionStatus.DISCONNECTED,
                message = "已断开无线调试"
            )
        }
    }

    suspend fun runShell(command: String): String = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            runShellInternal(command)
        }
    }

    private fun runShellInternal(command: String): String {
        val stream = openStream("shell:$command")
        return stream.use { s ->
            val input = s.openInputStream()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    suspend fun locateSavePath(): String? = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val path = locateSavePathInternal()
            if (path != null) {
                _uiState.value = _uiState.value.copy(detectedSavePath = path)
            }
            path
        }
    }

    private fun locateSavePathInternal(): String? {
        val cmd = "ls -1 /sdcard/Android/data/*/files/_bcdb0_/$SEED_FILE_NAME 2>/dev/null | head -n 1"
        val res = runShellInternal(cmd).trim()
        return res.takeIf { it.startsWith("/") && it.endsWith(SEED_FILE_NAME) }
    }

    suspend fun readFileBytes(remotePath: String): ByteArray = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val safe = shellQuote(remotePath)
            val b64 = runShellInternal("base64 $safe 2>/dev/null").replace(Regex("\\s+"), "")
            if (b64.isEmpty()) throw IllegalStateException("无法读取远程文件: $remotePath")
            Base64.decode(b64, Base64.DEFAULT)
        }
    }

    suspend fun listDirFilesWithMtime(remoteDir: String, limit: Int = 48): List<Pair<String, Long>> =
        withContext(Dispatchers.IO) {
            ioMutex.withLock {
                val safe = shellQuote(remoteDir)
                val out = runShellInternal("stat -c '%Y %s %n' $safe/* 2>/dev/null | sort -rn | head -n $limit")
                out.lineSequence()
                    .mapNotNull { line ->
                        val parts = line.trim().split(' ', limit = 3)
                        if (parts.size < 3) return@mapNotNull null
                        val mtime = parts[0].toLongOrNull() ?: return@mapNotNull null
                        val size = parts[1].toLongOrNull() ?: return@mapNotNull null
                        if (size < 10L) return@mapNotNull null
                        parts[2] to mtime
                    }
                    .toList()
            }
        }

    suspend fun statMtimes(paths: List<String>): Map<String, Long> = withContext(Dispatchers.IO) {
        val valid = paths.filter { it.isNotBlank() }
        if (valid.isEmpty()) return@withContext emptyMap()
        ioMutex.withLock {
            val args = valid.joinToString(" ") { shellQuote(it) }
            val out = runShellInternal("stat -c '%Y %n' $args 2>/dev/null")
            val result = HashMap<String, Long>(valid.size)
            for (line in out.lineSequence()) {
                val idx = line.indexOf(' ')
                if (idx <= 0) continue
                val ts = line.substring(0, idx).trim().toLongOrNull() ?: continue
                val p = line.substring(idx + 1).trim()
                result[p] = ts
            }
            result
        }
    }

    private fun shellQuote(path: String): String = "'" + path.replace("'", "'\"'\"'") + "'"
}
