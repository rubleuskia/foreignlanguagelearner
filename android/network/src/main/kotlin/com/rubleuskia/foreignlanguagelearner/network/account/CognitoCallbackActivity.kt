package com.rubleuskia.foreignlanguagelearner.network.account

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Receives `fll://operator/callback` from the browser, hands it to [CognitoLoginFlow] and brings the app back to the
 * front, which closes the Custom Tab above it. The intent filter is declared in this module's manifest. A plain
 * `Activity` (no AppCompat in this module), so the flow comes through a Hilt entry point rather than field injection.
 */
class CognitoCallbackActivity : Activity() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun loginFlow(): CognitoLoginFlow
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val flow = EntryPointAccessors.fromApplication(applicationContext, Dependencies::class.java).loginFlow()
        intent?.dataString?.let { flow.handleCallback(it) }
        packageManager.getLaunchIntentForPackage(packageName)?.let { launcher ->
            launcher.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            startActivity(launcher)
        }
        finish()
    }
}
