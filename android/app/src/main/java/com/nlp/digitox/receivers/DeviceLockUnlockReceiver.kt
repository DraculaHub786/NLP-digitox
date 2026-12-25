
package com.nlp.digitox.receivers

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.annotation.WorkerThread
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import com.nlp.digitox.utils.Utils

/**
 * BroadcastReceiver that monitors device lock/unlock events and tracks app launches while the device is unlocked.
 */
class DeviceLockUnlockReceiver(
    @WorkerThread
    private val onDeviceLockChanged: (isUnLocked: Boolean) -> Unit,
) : BroadcastReceiver() {
    companion object {
        private const val TAG = "Digitox.DeviceLockUnlockReceiver"
    }

    fun register(context: Context) {
        try {
            Utils.safelyRegisterReceiver(
                context = context,
                receiver = this,
                exported = true,
                intentFilter = IntentFilter().apply {
                    addAction(Intent.ACTION_USER_PRESENT)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                },
            )
        } catch (e: Exception) {
            Log.e(TAG, "register: Failed to register receiver", e)
            SharedPrefsHelper.insertCrashLogToPrefs(context, e)
        }
    }

    fun unRegister(context: Context) {
        try {
            context.unregisterReceiver(this)
        } catch (e: Exception) {
            Log.e(TAG, "register: Failed to un-register receiver", e)
            SharedPrefsHelper.insertCrashLogToPrefs(context, e)
        }
    }


    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val action = intent.action
        Thread {
            when (action) {
                Intent.ACTION_USER_PRESENT -> {
                    Log.d(TAG, "onReceive: User UNLOCKED the device and device is ACTIVE")
                    val unlockCount = SharedPrefsHelper.getSetDeviceUnlockCount(appContext, null) + 1
                    SharedPrefsHelper.getSetDeviceUnlockCount(appContext, unlockCount)
                    onDeviceLockChanged.invoke(true)
                }

                Intent.ACTION_SCREEN_ON -> {
                    // Covers devices with no lock screen (swipe/none) or Smart Lock
                    // where ACTION_USER_PRESENT may not fire on wake. Does NOT
                    // increment unlockCount to avoid double-counting.
                    val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                    if (km?.isKeyguardLocked == false) {
                        Log.d(TAG, "onReceive: Screen ON with no lock — resuming tracking")
                        onDeviceLockChanged.invoke(true)
                    }
                }

                Intent.ACTION_SCREEN_OFF -> {
                    Log.d(TAG, "onReceive: User LOCKED the device and device is INACTIVE")
                    onDeviceLockChanged.invoke(false)
                }
            }
        }.start()
    }
}
