package com.nlp.digitox.receivers

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import com.nlp.digitox.helpers.device.DeviceOwnerHardening

/**
 * Supports two roles safely:
 *
 * 1. **Normal (non-Device-Owner) installs:** remains inactive so
 *    `getActiveAdmins()` stays empty (banking/payment apps are unaffected) and
 *    [com.nlp.digitox.helpers.device.TamperProtection.migrateLegacyAdmin] can
 *    remove any legacy Device Admin grant.
 * 2. **Managed Mode (Device Owner):** provisioned explicitly via
 *    `dpm set-device-owner` or QR provisioning; [onEnabled] immediately applies
 *    OS-level hardening via [DeviceOwnerHardening.applyIfDeviceOwner].
 */
class DeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        DeviceOwnerHardening.applyIfDeviceOwner(context.applicationContext)
    }
}
