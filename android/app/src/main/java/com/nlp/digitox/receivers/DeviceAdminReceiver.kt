package com.nlp.digitox.receivers

import android.app.admin.DeviceAdminReceiver

/**
 * Inert on purpose — kept declared only so [com.nlp.digitox.helpers.device.TamperProtection.migrateLegacyAdmin]
 * can call `DevicePolicyManager.removeActiveAdmin()` on installs that still hold
 * the old role.
 *
 * The previous implementation toasted "Tamper protection enabled/disabled" and
 * restarted the accessibility service. Both were wrong now: during the migration
 * the toast would claim protection had been *disabled* while it stayed on, and
 * there is no admin state left to react to.
 *
 * An **inactive** receiver is invisible to the `getActiveAdmins()` check that
 * payment apps run, which is the entire point of this change. It can be deleted
 * (together with `digitox_admin_config.xml` and the manifest entry) once no
 * supported install can still be holding the role.
 */
class DeviceAdminReceiver : DeviceAdminReceiver()
