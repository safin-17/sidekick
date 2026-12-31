package com.safin.sidekick.actions

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager

/**
 * Translucent helper activity used when Samsung Extend Unlock (trusted Bluetooth PC) is active.
 * Wakes the screen and dismisses a non-secure swipe lockscreen so SideKick can run UI tasks,
 * then locks back via SideKickAccessibilityService.lockScreenNow().
 */
class WakeUnlockActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }

        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!km.isKeyguardLocked) {
            notifyAndFinish(true)
            return
        }
        if (km.isDeviceLocked) {
            // Device requires PIN/fingerprint — cannot bypass securely.
            notifyAndFinish(false)
            return
        }

        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                notifyAndFinish(true)
            }

            override fun onDismissCancelled() {
                notifyAndFinish(false)
            }

            override fun onDismissError() {
                notifyAndFinish(false)
            }
        })
    }

    private fun notifyAndFinish(unlocked: Boolean) {
        val cb = pendingCallback
        pendingCallback = null
        cb?.invoke(unlocked)
        finish()
    }

    companion object {
        @Volatile
        private var pendingCallback: ((Boolean) -> Unit)? = null

        fun tryWakeAndUnlock(context: Context, onResult: (Boolean) -> Unit) {
            pendingCallback = onResult
            val intent = Intent(context, WakeUnlockActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            val started = runCatching { context.startActivity(intent) }.isSuccess
            if (!started) {
                pendingCallback = null
                onResult(false)
            }
        }
    }
}
