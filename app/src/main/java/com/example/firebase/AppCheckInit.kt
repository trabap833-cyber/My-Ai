package com.example.firebase

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"
private const val DEV_PREFS_NAME = "myai_dev_appcheck_prefs"
private const val CUSTOM_DEBUG_TOKEN_KEY = "custom_appcheck_debug_token"

object AppCheckStatus {
    @Volatile
    var isInitialized: Boolean = false
        private set

    @Volatile
    var providerName: String = "Not initialized"
        private set

    @Volatile
    var hasLaunchDebugToken: Boolean = false
        private set

    @Volatile
    var lastInitError: String? = null
        private set

    @Volatile
    var isRuntimeAttestationDegraded: Boolean = false
        private set

    @Volatile
    var runtimeFailureDetail: String? = null
        private set

    internal fun recordSuccess(provider: String, hasDebugToken: Boolean) {
        isInitialized = true
        providerName = provider
        hasLaunchDebugToken = hasDebugToken
        lastInitError = null
    }

    internal fun recordError(errorMessage: String) {
        lastInitError = errorMessage
    }

    fun recordRuntimeAttestationFailure(errorMessage: String) {
        isRuntimeAttestationDegraded = true
        runtimeFailureDetail = errorMessage
    }

    fun clearRuntimeFailure() {
        isRuntimeAttestationDegraded = false
        runtimeFailureDetail = null
    }
}

fun getSavedAppCheckDebugToken(context: Context): String? {
    val prefs = context.applicationContext.getSharedPreferences(DEV_PREFS_NAME, Context.MODE_PRIVATE)
    return prefs.getString(CUSTOM_DEBUG_TOKEN_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
}

@SuppressLint("ApplySharedPref")
fun saveCustomAppCheckDebugToken(context: Context, token: String) {
    val appCtx = context.applicationContext
    val clean = token.trim()
    val devPrefs = appCtx.getSharedPreferences(DEV_PREFS_NAME, Context.MODE_PRIVATE)
    if (clean.isEmpty()) {
        devPrefs.edit().remove(CUSTOM_DEBUG_TOKEN_KEY).commit()
    } else {
        devPrefs.edit().putString(CUSTOM_DEBUG_TOKEN_KEY, clean).commit()
    }
    AppCheckStatus.clearRuntimeFailure()
    configureAppCheck(appCtx, null)
}

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        if (BuildConfig.DEBUG) {
            val intentDebugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.trim()?.takeIf { it.isNotEmpty() }
            val debugToken = intentDebugToken ?: getSavedAppCheckDebugToken(context)

            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = FirebaseApp.getInstance().persistenceKey
                val prefs = context.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                // Synchronous commit() is required before installing DebugAppCheckProviderFactory
                @SuppressLint("ApplySharedPref")
                val committed = prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully (committed=$committed).")
            } else {
                Log.d(TAG, "No debug token found in Intent extra or dev prefs; using persisted DebugAppCheckProviderFactory token.")
            }

            val appCheck = FirebaseAppCheck.getInstance()
            appCheck.setTokenAutoRefreshEnabled(false)
            appCheck.installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            AppCheckStatus.recordSuccess(
                provider = if (!debugToken.isNullOrEmpty()) {
                    "DebugAppCheckProviderFactory (Token Configured)"
                } else {
                    "DebugAppCheckProviderFactory (Auto/Offline Fallback Ready)"
                },
                hasDebugToken = !debugToken.isNullOrEmpty()
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else {
            val resId = context.resources.getIdentifier(
                RECAPTCHA_SITE_KEY_RES,
                "string",
                context.packageName
            )
            if (resId != 0) {
                val siteKey = context.getString(resId)
                if (siteKey.isNotBlank()) {
                    val appCheck = FirebaseAppCheck.getInstance()
                    appCheck.setTokenAutoRefreshEnabled(true)
                    appCheck.installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                    AppCheckStatus.recordSuccess(
                        provider = "RecaptchaAppCheckProviderFactory",
                        hasDebugToken = false
                    )
                    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
                } else {
                    val msg = "recaptcha_site_key resource string is blank; offline fallback enabled."
                    AppCheckStatus.recordError(msg)
                    AppCheckStatus.recordRuntimeAttestationFailure(msg)
                    Log.w(TAG, msg)
                }
            } else {
                val msg = "recaptcha_site_key string resource not found; offline fallback enabled."
                AppCheckStatus.recordError(msg)
                AppCheckStatus.recordRuntimeAttestationFailure(msg)
                Log.w(TAG, msg)
            }
        }
    } catch (e: Exception) {
        val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName
        AppCheckStatus.recordError(msg)
        AppCheckStatus.recordRuntimeAttestationFailure(msg)
        Log.w(TAG, "Firebase App Check unavailable; offline fallback enabled: $msg", e)
    }
}
