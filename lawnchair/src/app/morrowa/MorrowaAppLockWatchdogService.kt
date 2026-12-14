package app.morrowa

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat

/**
 * Morrowa app lock watchdog (docs/Morrowa_議事録_アプリロック_2026-12-06.md). The launcher's own
 * gates only see launches that go through it; resuming a locked app from Recents, or unlocking
 * the device while one is still foreground, never touches the launcher. This service watches
 * window changes and, when a locked app surfaces outside its auth session, lays an opaque
 * cover over it, records it as the pending-auth package and bounces to HOME; the launcher's
 * window event lifts the cover and LawnchairLauncher.onResume runs the usual auth-then-launch
 * flow. It never calls startActivity itself (background activity launch restrictions) and never
 * reads window content (canRetrieveWindowContent=false).
 *
 * Hard-won device facts (SC-52C / One UI 8, see 議事録): ACTION_USER_PRESENT is never delivered;
 * GLOBAL_ACTION_HOME is a home-key injection that the keyguard swallows (and wakes the device if
 * asleep); TYPE_ACCESSIBILITY_OVERLAY draws ABOVE the keyguard; locked apps fire window events
 * on mere screen-on while the keyguard still shows. Hence the shape of this class: while the
 * keyguard is up we observe nothing and touch nothing, and unlock is detected by polling
 * KeyguardManager from SCREEN_ON — the instant it reports unlocked, cover first, then bounce.
 */
class MorrowaAppLockWatchdogService : AccessibilityService() {

    /** Last non-SystemUI, non-IME, screen-on + keyguard-dismissed window owner. */
    private var lastForegroundPackage: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var cover: View? = null
    private val hideCoverRunnable = Runnable { hideCover() }

    // Recents thumbnails: the system task snapshot is the locked app's own content and can't be
    // blacked out per-app without privilege. IWindowManager.setTaskSnapshotEnabled has no
    // permission check, so we flip it off (globally) only while a locked app is foreground, and
    // back on once a non-locked window has settled in front — new snapshots stop being recorded
    // and the cached one is purged, leaving a blank Recents card. ponytail: global switch; every
    // app's new snapshots pause during that window, acceptable since it's brief and foreground-
    // bound. Degrades to a no-op (fail-open, thumbnail shows) if the hidden API is ever blocked.
    private var snapshotsDisabled = false
    private val reenableSnapshotsRunnable = Runnable { setSnapshotsEnabled(true) }

    // IME windows report their own package while a locked app stays visible behind them;
    // letting them overwrite lastForegroundPackage would blind the unlock re-check.
    // ponytail: enabled-IME set computed once per service bind; IMEs installed mid-session
    // are only ever a cosmetic false gate, re-toggle the service if it bothers anyone.
    private val imePackages: Set<String> by lazy {
        getSystemService(InputMethodManager::class.java)
            ?.enabledInputMethodList?.mapTo(mutableSetOf()) { it.packageName }.orEmpty()
    }

    private val unlockPollRunnable = object : Runnable {
        override fun run() {
            if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false) {
                Log.d(TAG, "unlock detected, lastForeground=$lastForegroundPackage")
                if (!enforce(lastForegroundPackage)) hideCover()
            } else {
                mainHandler.postDelayed(this, UNLOCK_POLL_MS)
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    Log.d(TAG, "SCREEN_OFF, lastForeground=$lastForegroundPackage")
                    mainHandler.removeCallbacks(unlockPollRunnable)
                    val pkg = lastForegroundPackage
                    val ctx = this@MorrowaAppLockWatchdogService
                    if (pkg != null && pkg != packageName && Settings.canDrawOverlays(ctx) &&
                        MorrowaAppLockController.isLocked(ctx, pkg)
                    ) {
                        // TYPE_APPLICATION_OVERLAY sits BELOW the keyguard, so the lock screen
                        // stays fully visible and usable while the app behind it is already
                        // hidden — the dismissal animation can only ever reveal the cover.
                        // Covering at unlock time instead is a race the animation always wins.
                        showCover()
                    } else {
                        // Without the overlay permission the cover is an accessibility overlay,
                        // which draws ABOVE the keyguard; never leave that up while asleep.
                        hideCover()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    val pkg = lastForegroundPackage
                    if (pkg != null && pkg != packageName &&
                        MorrowaAppLockController.isLocked(this@MorrowaAppLockWatchdogService, pkg)
                    ) {
                        Log.d(TAG, "SCREEN_ON, polling for unlock over $pkg")
                        mainHandler.removeCallbacks(unlockPollRunnable)
                        mainHandler.post(unlockPollRunnable)
                    }
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg in IGNORED_PACKAGES || pkg in imePackages) return
        // AOD / doze windows surface while the screen is off, and locked apps fire events on
        // mere screen-on while the keyguard still shows; neither is the user going anywhere.
        // Judging during the keyguard is also actively harmful: the HOME injection would be
        // swallowed and the pending-auth marker left stranded. Observe nothing until unlocked.
        if (getSystemService(PowerManager::class.java)?.isInteractive != true ||
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        ) {
            Log.d(TAG, "event $pkg ignored (asleep or keyguard)")
            return
        }
        Log.d(TAG, "event $pkg")
        lastForegroundPackage = pkg
        updateSnapshotGate(pkg)
        if (pkg == packageName) {
            // The bounce landed, but this event fires while the HOME transition animation is
            // still drawing the locked app on its way out; lift the cover only after it settles.
            if (cover != null) {
                mainHandler.removeCallbacks(hideCoverRunnable)
                mainHandler.postDelayed(hideCoverRunnable, HOME_SETTLE_MS)
            }
            return
        }
        if (!enforce(pkg)) hideCover()
    }

    /** Pauses task snapshots while a locked app is foreground; restores them once it leaves. */
    private fun updateSnapshotGate(pkg: String) {
        if (pkg != packageName && MorrowaAppLockController.isLocked(this, pkg)) {
            mainHandler.removeCallbacks(reenableSnapshotsRunnable)
            if (!snapshotsDisabled) setSnapshotsEnabled(false)
        } else if (snapshotsDisabled) {
            // Keep snapshots off through the locked app's background transition (the snapshot is
            // taken ~100ms into it), then restore so other apps keep their thumbnails.
            mainHandler.removeCallbacks(reenableSnapshotsRunnable)
            mainHandler.postDelayed(reenableSnapshotsRunnable, SNAPSHOT_REENABLE_MS)
        }
    }

    private fun setSnapshotsEnabled(enabled: Boolean) {
        if (setSystemTaskSnapshotEnabled(enabled)) {
            snapshotsDisabled = !enabled
            Log.d(TAG, "task snapshots enabled=$enabled")
        } else {
            Log.w(TAG, "task snapshot toggle unavailable (API blocked); thumbnails not hidden")
        }
    }

    /**
     * Reflective IWindowManager.setTaskSnapshotEnabled — no permission check on the service side,
     * so reachable without Shizuku if hidden-API access is allowed. Returns false on any failure
     * (fail-open: snapshots simply stay on).
     */
    private fun setSystemTaskSnapshotEnabled(enabled: Boolean): Boolean = runCatching {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, Context.WINDOW_SERVICE) as IBinder
        val wm = Class.forName("android.view.IWindowManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)
        wm.javaClass.getMethod("setTaskSnapshotEnabled", Boolean::class.javaPrimitiveType)
            .invoke(wm, enabled)
        true
    }.getOrElse { Log.w(TAG, "setTaskSnapshotEnabled failed", it); false }

    /**
     * Bounces to HOME when [pkg] must not stay in front, covering it first — the cover owns the
     * screen while HOME animates in, and the launcher's window event lifts it. Returns false
     * when [pkg] may stay visible. Retries the bounce for an already-pending package instead of
     * letting it through on dedupe (a bounce can get lost in a keyguard transition).
     */
    private fun enforce(pkg: String?): Boolean {
        if (pkg == null || pkg == packageName) return false
        val pending = MorrowaAppLockController.isPendingAuth(pkg)
        if (!pending && !MorrowaAppLockController.notePendingAuthIfNeeded(this, pkg)) return false
        Log.d(TAG, if (pending) "retrying HOME for pending $pkg" else "gating $pkg -> HOME")
        showCover()
        // Whatever happens to the bounce, never leave the screen blocked for long.
        mainHandler.removeCallbacks(hideCoverRunnable)
        mainHandler.postDelayed(hideCoverRunnable, COVER_FAILSAFE_MS)
        performGlobalAction(GLOBAL_ACTION_HOME)
        return true
    }

    /**
     * Opaque, touch-consuming cover. With the overlay permission it is a TYPE_APPLICATION_OVERLAY
     * (below the keyguard — safe to keep up across sleep); otherwise a TYPE_ACCESSIBILITY_OVERLAY
     * (no permission needed, but above the keyguard, so only usable while unlocked).
     */
    private fun showCover() {
        if (cover != null) return
        val view = View(this).apply { setBackgroundColor(Color.BLACK) }
        val type = if (Settings.canDrawOverlays(this)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE,
        )
        // No failsafe here: the sleep cover must survive arbitrarily long screen-off periods.
        // enforce() arms the failsafe once a bounce is actually in flight.
        runCatching { getSystemService(WindowManager::class.java)?.addView(view, lp) }
            .onSuccess { cover = view; Log.d(TAG, "cover shown") }
            .onFailure { Log.w(TAG, "cover failed", it) }
    }

    private fun hideCover() {
        mainHandler.removeCallbacks(hideCoverRunnable)
        val view = cover ?: return
        cover = null
        Log.d(TAG, "cover hidden")
        runCatching { getSystemService(WindowManager::class.java)?.removeView(view) }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenReceiver) }
        mainHandler.removeCallbacks(unlockPollRunnable)
        mainHandler.removeCallbacks(reenableSnapshotsRunnable)
        // Never leave the global snapshot switch off after we're gone.
        if (snapshotsDisabled) setSnapshotsEnabled(true)
        hideCover()
        super.onDestroy()
    }

    override fun onInterrupt() {}

    private companion object {
        const val TAG = "MorrowaAppLock"
        const val COVER_FAILSAFE_MS = 3000L
        const val UNLOCK_POLL_MS = 100L
        const val HOME_SETTLE_MS = 400L
        const val SNAPSHOT_REENABLE_MS = 1200L

        // Window owners that are overlays over whatever is really foreground, never a
        // destination: SystemUI (keyguard, shades) and Samsung's biometric prompt/fingerprint
        // UI — the latter fires during auth prompts and must not lift the cover (seen on SC-52C).
        val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
            "com.samsung.android.biometrics.app.setting",
        )
    }
}
