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
import kotlinx.coroutines.tasks.await
import java.util.UUID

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

    /**
     * Active App Check debug secret for Firebase Console registration.
     * STRICTLY null in release builds (`!BuildConfig.DEBUG`).
     */
    @Volatile
    var activeDebugToken: String? = null
        private set

    @Volatile
    var requiresRestartForNewToken: Boolean = false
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

    private var installedProviderKey: String? = null

    internal fun recordSuccess(
        provider: String,
        hasDebugToken: Boolean,
        debugToken: String? = null,
        providerKey: String? = null,
        restartNeeded: Boolean = false
    ) {
        isInitialized = true
        providerName = provider
        hasLaunchDebugToken = hasDebugToken
        activeDebugToken = if (BuildConfig.DEBUG) debugToken else null
        requiresRestartForNewToken = if (BuildConfig.DEBUG) restartNeeded else false
        lastInitError = null
        if (providerKey != null) {
            installedProviderKey = providerKey
        }
    }

    internal fun markProviderInstalled(key: String) {
        installedProviderKey = key
    }

    internal fun currentInstalledProviderKey(): String? = installedProviderKey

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

private fun debugStorePrefs(context: Context): android.content.SharedPreferences? {
    if (!BuildConfig.DEBUG) return null
    val appCtx = context.applicationContext
    return runCatching {
        if (FirebaseApp.getApps(appCtx).isEmpty()) {
            FirebaseApp.initializeApp(appCtx)
        }
        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        appCtx.getSharedPreferences("$DEBUG_STORE_PREFIX$persistenceKey", Context.MODE_PRIVATE)
    }.getOrNull()
}

fun getSavedAppCheckDebugToken(context: Context): String? {
    if (!BuildConfig.DEBUG) return null
    val prefs = context.applicationContext.getSharedPreferences(DEV_PREFS_NAME, Context.MODE_PRIVATE)
    return prefs.getString(CUSTOM_DEBUG_TOKEN_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * Returns the active Firebase App Check debug token stored for this debug build, checking:
 * 1) In-memory status, 2) custom token saved in dev prefs, 3) Firebase's debug store prefs.
 * Always returns null in release builds.
 */
fun getActiveAppCheckDebugToken(context: Context): String? {
    if (!BuildConfig.DEBUG) return null
    AppCheckStatus.activeDebugToken?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    getSavedAppCheckDebugToken(context)?.let { return it }
    return debugStorePrefs(context)
        ?.getString(DEBUG_SECRET_KEY, null)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}

@SuppressLint("ApplySharedPref")
private fun writeDebugSecretToFirebaseStore(context: Context, token: String): Boolean {
    if (!BuildConfig.DEBUG) return false
    val prefs = debugStorePrefs(context) ?: return false
    return prefs.edit().putString(DEBUG_SECRET_KEY, token).commit()
}

@SuppressLint("ApplySharedPref")
private fun ensureDebugTokenPersisted(context: Context, preferredToken: String?): String {
    val cleanPreferred = preferredToken?.trim()?.takeIf { it.isNotEmpty() }
    val existingStoreToken = debugStorePrefs(context)
        ?.getString(DEBUG_SECRET_KEY, null)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    val resolved = cleanPreferred ?: existingStoreToken ?: UUID.randomUUID().toString()
    if (resolved != existingStoreToken) {
        val committed = writeDebugSecretToFirebaseStore(context, resolved)
        Log.d(TAG, "App Check debug secret persisted to store (committed=$committed).")
    }
    return resolved
}

@SuppressLint("ApplySharedPref")
fun saveCustomAppCheckDebugToken(context: Context, token: String): String? {
    if (!BuildConfig.DEBUG) return null
    val appCtx = context.applicationContext
    val clean = token.trim()
    val devPrefs = appCtx.getSharedPreferences(DEV_PREFS_NAME, Context.MODE_PRIVATE)
    if (clean.isEmpty()) {
        devPrefs.edit().remove(CUSTOM_DEBUG_TOKEN_KEY).commit()
        val fallback = debugStorePrefs(appCtx)
            ?.getString(DEBUG_SECRET_KEY, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: UUID.randomUUID().toString()
        writeDebugSecretToFirebaseStore(appCtx, fallback)
    } else {
        devPrefs.edit().putString(CUSTOM_DEBUG_TOKEN_KEY, clean).commit()
        writeDebugSecretToFirebaseStore(appCtx, clean)
    }
    AppCheckStatus.clearRuntimeFailure()
    val alreadyInstalled = AppCheckStatus.currentInstalledProviderKey() == "debug"
    configureAppCheck(appCtx, null)
    if (alreadyInstalled) {
        AppCheckStatus.recordSuccess(
            provider = "DebugAppCheckProviderFactory (Token Updated — Restart App)",
            hasDebugToken = true,
            debugToken = getActiveAppCheckDebugToken(appCtx),
            providerKey = "debug",
            restartNeeded = true
        )
    }
    return getActiveAppCheckDebugToken(appCtx)
}

@SuppressLint("ApplySharedPref")
fun regenerateAppCheckDebugToken(context: Context): String? {
    if (!BuildConfig.DEBUG) return null
    val freshToken = UUID.randomUUID().toString()
    return saveCustomAppCheckDebugToken(context, freshToken)
}

suspend fun requestFreshAppCheckToken(forceRefresh: Boolean = true): Result<String> {
    return runCatching {
        val tokenResult = FirebaseAppCheck.getInstance().getAppCheckToken(forceRefresh).await()
        val token = tokenResult.token
        if (token.isBlank()) {
            throw IllegalStateException("Firebase App Check returned an empty token.")
        }
        AppCheckStatus.clearRuntimeFailure()
        token
    }.onFailure { err ->
        val msg = err.localizedMessage?.takeIf { it.isNotBlank() } ?: err::class.java.simpleName
        AppCheckStatus.recordRuntimeAttestationFailure(msg)
    }
}

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        if (BuildConfig.DEBUG) {
            val intentDebugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.trim()?.takeIf { it.isNotEmpty() }
            val savedCustomToken = getSavedAppCheckDebugToken(context)
            val resolvedDebugToken = ensureDebugTokenPersisted(
                context = context,
                preferredToken = intentDebugToken ?: savedCustomToken
            )

            val appCheck = FirebaseAppCheck.getInstance()
            appCheck.setTokenAutoRefreshEnabled(true)
            val wasAlreadyDebug = AppCheckStatus.currentInstalledProviderKey() == "debug"
            val factoryResult = runCatching {
                appCheck.installAppCheckProviderFactory(
                    DebugAppCheckProviderFactory.getInstance()
                )
            }
            if (factoryResult.isFailure && !wasAlreadyDebug) {
                throw factoryResult.exceptionOrNull()!!
            }
            AppCheckStatus.markProviderInstalled("debug")
            AppCheckStatus.recordSuccess(
                provider = "DebugAppCheckProviderFactory (Debug Token Ready)",
                hasDebugToken = resolvedDebugToken.isNotBlank(),
                debugToken = resolvedDebugToken,
                providerKey = "debug",
                restartNeeded = wasAlreadyDebug && !intentDebugToken.isNullOrBlank()
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else {
            // Production builds ALWAYS enforce reCAPTCHA Enterprise attestation — never bypass App Check.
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
                        hasDebugToken = false,
                        debugToken = null,
                        providerKey = "recaptcha",
                        restartNeeded = false
                    )
                    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
                } else {
                    val msg = "recaptcha_site_key resource string is blank; App Check attestation cannot initialize."
                    AppCheckStatus.recordError(msg)
                    AppCheckStatus.recordRuntimeAttestationFailure(msg)
                    Log.w(TAG, msg)
                }
            } else {
                val msg = "recaptcha_site_key string resource not found; App Check attestation cannot initialize."
                AppCheckStatus.recordError(msg)
                AppCheckStatus.recordRuntimeAttestationFailure(msg)
                Log.w(TAG, msg)
            }
        }
    } catch (e: Exception) {
        val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName
        AppCheckStatus.recordError(msg)
        AppCheckStatus.recordRuntimeAttestationFailure(msg)
        Log.w(TAG, "Firebase App Check unavailable: $msg", e)
    }
}

