package app.morrowa

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build

/**
 * Android 13+ shows no notification until the user grants POST_NOTIFICATIONS at runtime;
 * declaring it in the manifest is not enough. The system stops showing the prompt by itself
 * once the user has refused twice, so asking again is harmless.
 */
object MorrowaNotificationPermission {
    private const val REQUEST_CODE = 4201

    fun requestIfNeeded(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val activity = context.findActivity() ?: return
        if (
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_CODE)
    }

    private fun Context.findActivity(): Activity? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }
}
