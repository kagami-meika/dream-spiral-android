package com.dreamspiral.android

import android.app.Application
import org.conscrypt.Conscrypt
import java.security.Security

class DreamSpiralApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Install Conscrypt as highest-priority TLS provider for Android 11+ ADB TLSv1.3 pairing
        if (Security.getProvider("Conscrypt") == null) {
            Security.insertProviderAt(Conscrypt.newProvider(), 1)
        }
    }
}
