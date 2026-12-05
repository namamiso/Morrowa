package app.morrowa

import android.app.KeyguardManager
import android.os.Bundle
import android.os.ResultReceiver
import android.widget.Toast
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentActivity
import com.android.launcher3.R

/**
 * Transparent one-shot gate showing the device's own screen-lock credentials
 * (biometrics or PIN/pattern/password). Reports RESULT_OK / RESULT_CANCELED through
 * the EXTRA_CALLBACK ResultReceiver and finishes. With no secure screen lock set it
 * only guides the user to set one.
 */
class MorrowaAuthActivity : FragmentActivity() {

    private var resultSent = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard?.isDeviceSecure != true) {
            Toast.makeText(this, R.string.morrowa_app_lock_no_keyguard, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        // Constructing the prompt on every onCreate re-associates the callback with a
        // prompt surviving recreation; authenticate() itself runs only on the first one.
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    sendResult(RESULT_OK)
                    finish()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    sendResult(RESULT_CANCELED)
                    finish()
                }
            },
        )
        if (savedInstanceState == null) {
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(getString(R.string.morrowa_app_lock_auth_title))
                    .setAllowedAuthenticators(
                        Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL,
                    )
                    .build(),
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!isChangingConfigurations) {
            sendResult(RESULT_CANCELED)
        }
    }

    private fun sendResult(code: Int) {
        if (resultSent) return
        resultSent = true
        IntentCompat.getParcelableExtra(intent, EXTRA_CALLBACK, ResultReceiver::class.java)
            ?.send(code, null)
    }

    companion object {
        const val EXTRA_CALLBACK = "morrowa_auth_callback"
    }
}
