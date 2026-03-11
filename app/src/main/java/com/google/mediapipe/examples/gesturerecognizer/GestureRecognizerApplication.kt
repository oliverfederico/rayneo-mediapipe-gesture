package com.google.mediapipe.examples.gesturerecognizer

import android.app.Application
import com.ffalcon.mercury.android.sdk.MercurySDK

class GestureRecognizerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        MercurySDK.init(this)
    }
}
