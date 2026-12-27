package dev.vpsdeck

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import dev.vpsdeck.ui.Deck

class MainActivity : FragmentActivity() {
    private val model: DeckVm by viewModels()
    private var prompting = false
    private var firstPrompt = true
    private val keyguard
        get() = getSystemService(KeyguardManager::class.java)

    private val screenLock =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                model.lock()
            }
        }
    private val credential =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            prompting = false
            if (it.resultCode == RESULT_OK && !keyguard.isDeviceLocked) model.unlock()
            else model.lockMessage = "请验证锁屏凭据"
        }
    private lateinit var prompt: BiometricPrompt

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30)
            window.decorView.importantForContentCapture =
                View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        // A missing or temporarily updating WebView must not prevent access to the vault.
        runCatching { WebView.setWebContentsDebuggingEnabled(false) }
        val screenFilter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33)
            registerReceiver(screenLock, screenFilter, RECEIVER_NOT_EXPORTED)
        else
            registerReceiver(
                screenLock,
                screenFilter,
            ) // ACTION_SCREEN_OFF is a protected system broadcast.
        prompt =
            BiometricPrompt(
                this,
                ContextCompat.getMainExecutor(this),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult
                    ) {
                        prompting = false
                        if (!keyguard.isDeviceLocked) model.unlock()
                        else model.lockMessage = "请先解锁设备"
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        prompting = false
                        if (
                            errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                                Build.VERSION.SDK_INT == 29
                        ) {
                            authenticate(true)
                        } else model.lockMessage = "未完成身份验证，可以重新解锁"
                    }
                },
            )
        setContent { Deck(model, ::authenticate) }
    }

    @Suppress("DEPRECATION")
    private fun authenticate(pin: Boolean = false) {
        if (prompting || model.busy || model.catalog != null) return
        if (!keyguard.isDeviceSecure) {
            model.lockMessage = "请先在系统设置中启用安全锁屏，再返回解锁"
            return
        }
        val strong = BiometricManager.Authenticators.BIOMETRIC_STRONG
        val device = BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val biometric =
            BiometricManager.from(this).canAuthenticate(strong) ==
                BiometricManager.BIOMETRIC_SUCCESS
        prompting = true
        if (Build.VERSION.SDK_INT == 29 && (pin || !biometric)) {
            val intent = keyguard.createConfirmDeviceCredentialIntent("解锁 VPS Deck", "验证后可读取本机凭据")
            if (intent != null) credential.launch(intent)
            else {
                prompting = false
                model.lockMessage = "锁屏验证不可用"
            }
            return
        }
        val builder =
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("解锁 VPS Deck")
                .setSubtitle("访问本机加密的服务器和代理配置")
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setAllowedAuthenticators(if (pin || !biometric) device else strong or device)
        } else builder.setAllowedAuthenticators(strong).setNegativeButtonText("使用锁屏密码")
        prompt.authenticate(builder.build())
    }

    override fun onStart() {
        super.onStart()
        model.resume()
    }

    override fun onPostResume() {
        super.onPostResume()
        if (firstPrompt && model.catalog == null) {
            firstPrompt = false
            authenticate()
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        model.touch()
    }

    override fun onStop() {
        model.background()
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(screenLock)
        super.onDestroy()
    }
}
