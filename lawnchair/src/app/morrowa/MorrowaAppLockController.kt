package app.morrowa

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.view.accessibility.AccessibilityManager
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Morrowa app lock. Locked packages persist in private prefs; the per-package
 * "authenticated" session lives in memory only and is wiped on ACTION_SCREEN_OFF,
 * so any launch after the display sleeps (or after process death) re-requires
 * authentication. Nothing about the session is ever written to disk.
 */
object MorrowaAppLockController {
    private const val PREFS_NAME = "morrowa_app_lock"
    private const val KEY_LOCKED_PACKAGES = "locked_packages"

    private val sessionAuthenticated = mutableSetOf<String>()
    private val receiverRegistered = AtomicBoolean(false)

    /** Set by the watchdog service, consumed by LawnchairLauncher.onResume. */
    @Volatile
    private var pendingAuthPackage: String? = null

    @JvmStatic
    fun isLocked(context: Context, packageName: String?): Boolean =
        packageName != null && packageName in getLockedPackages(context)

    @JvmStatic
    fun setLocked(context: Context, packageName: String, locked: Boolean) {
        val current = getLockedPackages(context).toMutableSet()
        if (locked) current.add(packageName) else current.remove(packageName)
        if (!locked) {
            synchronized(sessionAuthenticated) { sessionAuthenticated.remove(packageName) }
        }
        getPrefs(context).edit().putStringSet(KEY_LOCKED_PACKAGES, current).apply()
    }

    /** True when launching [packageName] must be preceded by authentication. */
    @JvmStatic
    fun shouldAuthenticate(context: Context, packageName: String?): Boolean {
        ensureScreenOffReceiver(context)
        if (packageName == null || !isLocked(context, packageName)) return false
        synchronized(sessionAuthenticated) { return packageName !in sessionAuthenticated }
    }

    /**
     * Runs [launch] directly when no authentication is needed, otherwise only after a
     * successful authentication (which also opens the package's session). Failure or
     * cancel does nothing.
     */
    @JvmStatic
    fun launchWithAuthIfNeeded(context: Context, packageName: String?, launch: Runnable) {
        if (!shouldAuthenticate(context, packageName)) {
            launch.run()
            return
        }
        requestAuth(context) {
            synchronized(sessionAuthenticated) { sessionAuthenticated.add(packageName!!) }
            launch.run()
        }
    }

    /**
     * Watchdog path: remembers [packageName] as needing authentication and returns true when
     * the caller should bounce to HOME. False while the same package is already pending, so a
     * stream of window events during the HOME transition fires the global action only once.
     */
    @JvmStatic
    fun notePendingAuthIfNeeded(context: Context, packageName: String?): Boolean {
        if (packageName == null || packageName == pendingAuthPackage) return false
        if (!shouldAuthenticate(context, packageName)) return false
        pendingAuthPackage = packageName
        return true
    }

    /** True while [packageName] is the one the watchdog bounced home for. */
    @JvmStatic
    fun isPendingAuth(packageName: String?): Boolean =
        packageName != null && packageName == pendingAuthPackage

    /** Returns and clears the package the watchdog bounced home for, or null. */
    @JvmStatic
    fun consumePendingAuthPackage(): String? {
        val pkg = pendingAuthPackage
        pendingAuthPackage = null
        return pkg
    }

    /** True when the watchdog accessibility service is enabled in system settings. */
    @JvmStatic
    fun isWatchdogEnabled(context: Context): Boolean {
        val am = context.getSystemService(AccessibilityManager::class.java) ?: return false
        return am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any {
                it.resolveInfo.serviceInfo.packageName == context.packageName &&
                    it.resolveInfo.serviceInfo.name == MorrowaAppLockWatchdogService::class.java.name
            }
    }

    /**
     * Always shows the authentication prompt (ignores the session); the lock/unlock
     * menu toggle uses this directly.
     */
    @JvmStatic
    fun requestAuth(context: Context, onSuccess: Runnable) {
        ensureScreenOffReceiver(context)
        val callback = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                if (resultCode == Activity.RESULT_OK) onSuccess.run()
            }
        }
        val intent = Intent(context, MorrowaAuthActivity::class.java)
            .putExtra(MorrowaAuthActivity.EXTRA_CALLBACK, callback)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun getLockedPackages(context: Context): Set<String> {
        val stored = getPrefs(context).getStringSet(KEY_LOCKED_PACKAGES, emptySet()).orEmpty()
        if (stored.isEmpty()) return stored
        // Prune uninstalled packages lazily instead of listening for removal broadcasts.
        val pm = context.packageManager
        val installed = stored.filterTo(mutableSetOf()) { isInstalled(pm, it) }
        if (installed.size != stored.size) {
            getPrefs(context).edit().putStringSet(KEY_LOCKED_PACKAGES, installed).apply()
        }
        return installed
    }

    private fun isInstalled(pm: PackageManager, packageName: String): Boolean = try {
        pm.getApplicationInfo(packageName, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun ensureScreenOffReceiver(context: Context) {
        if (!receiverRegistered.compareAndSet(false, true)) return
        ContextCompat.registerReceiver(
            context.applicationContext,
            object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    synchronized(sessionAuthenticated) { sessionAuthenticated.clear() }
                }
            },
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private fun getPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
