package fyi.morsel.ui.common

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** Opens Morsel's system settings page, the only place to grant a permission Android won't ask for again. */
fun Context.openAppSettings() {
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
}
