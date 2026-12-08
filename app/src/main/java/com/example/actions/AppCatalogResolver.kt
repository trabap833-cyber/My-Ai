package com.example.actions

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

enum class AppInstallState(val label: String) {
    INSTALLED("Installed"),
    DISABLED("Disabled"),
    NOT_INSTALLED("Not Installed")
}

data class KnownAppSpec(
    val canonicalName: String,
    val candidatePackages: List<String>,
    val aliases: List<String>
)

data class ResolvedAppResult(
    val query: String,
    val displayName: String,
    val packageName: String?,
    val installState: AppInstallState,
    val canLaunch: Boolean
)

/**
 * Resolves installed Android apps reliably across Android 11+ `<queries>` package visibility,
 * distinguishing Installed, Disabled, and Not Installed states and matching English, Urdu,
 * and Roman Urdu app names.
 */
object AppCatalogResolver {

    val popularApps: List<KnownAppSpec> = listOf(
        KnownAppSpec(
            canonicalName = "WhatsApp",
            candidatePackages = listOf("com.whatsapp"),
            aliases = listOf("whatsapp", "whats app", "watsapp", "واٹس ایپ", "وٹس ایپ", "واٹسایپ")
        ),
        KnownAppSpec(
            canonicalName = "WhatsApp Business",
            candidatePackages = listOf("com.whatsapp.w4b"),
            aliases = listOf("whatsapp business", "wa business", "واٹس ایپ بزنس")
        ),
        KnownAppSpec(
            canonicalName = "TikTok",
            candidatePackages = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
            aliases = listOf("tiktok", "tik tok", "ٹک ٹاک", "ٹک ٹوک")
        ),
        KnownAppSpec(
            canonicalName = "YouTube",
            candidatePackages = listOf("com.google.android.youtube"),
            aliases = listOf("youtube", "you tube", "yt", "یوٹیوب")
        ),
        KnownAppSpec(
            canonicalName = "Instagram",
            candidatePackages = listOf("com.instagram.android"),
            aliases = listOf("instagram", "insta", "انسٹاگرام", "انسٹا")
        ),
        KnownAppSpec(
            canonicalName = "Facebook",
            candidatePackages = listOf("com.facebook.katana"),
            aliases = listOf("facebook", "fb", "فیس بک", "فیسبک")
        ),
        KnownAppSpec(
            canonicalName = "Messenger",
            candidatePackages = listOf("com.facebook.orca"),
            aliases = listOf("messenger", "fb messenger", "میسنجر")
        ),
        KnownAppSpec(
            canonicalName = "Chrome",
            candidatePackages = listOf("com.android.chrome"),
            aliases = listOf("chrome", "google chrome", "browser", "internet", "کروم", "براؤزر")
        ),
        KnownAppSpec(
            canonicalName = "Gmail",
            candidatePackages = listOf("com.google.android.gm"),
            aliases = listOf("gmail", "email", "جی میل")
        ),
        KnownAppSpec(
            canonicalName = "Telegram",
            candidatePackages = listOf("org.telegram.messenger"),
            aliases = listOf("telegram", "tele", "ٹیلی گرام")
        ),
        KnownAppSpec(
            canonicalName = "X (Twitter)",
            candidatePackages = listOf("com.twitter.android"),
            aliases = listOf("twitter", "x", "ٹویٹر")
        ),
        KnownAppSpec(
            canonicalName = "Snapchat",
            candidatePackages = listOf("com.snapchat.android"),
            aliases = listOf("snapchat", "snap", "سنیپ چیٹ")
        ),
        KnownAppSpec(
            canonicalName = "Gallery",
            candidatePackages = listOf("com.google.android.apps.photos", "com.sec.android.gallery3d", "com.miui.gallery"),
            aliases = listOf("gallery", "photos", "google photos", "گیلری", "تصویریں", "فوٹوز")
        ),
        KnownAppSpec(
            canonicalName = "Contacts",
            candidatePackages = listOf("com.google.android.contacts", "com.android.contacts"),
            aliases = listOf("contacts", "phonebook", "contact book", "کانٹیکٹس", "نمبر بک")
        ),
        KnownAppSpec(
            canonicalName = "Files",
            candidatePackages = listOf("com.google.android.apps.nbu.files", "com.google.android.documentsui"),
            aliases = listOf("files", "file manager", "my files", "فائل مینیجر", "فائلیں")
        ),
        KnownAppSpec(
            canonicalName = "Phone",
            candidatePackages = listOf("com.google.android.dialer", "com.android.dialer"),
            aliases = listOf("phone", "dialer", "phone app", "فون", "ڈائلر")
        )
    )

    fun normalizeQuery(raw: String): String {
        return raw.trim()
            .trimEnd('.', '۔', '!', '?', '؟', ',', '،')
            .replace(Regex("\\s+"), " ")
            .lowercase()
    }

    fun findKnownSpec(query: String): KnownAppSpec? {
        val norm = normalizeQuery(query)
        if (norm.isEmpty()) return null
        return popularApps.firstOrNull { spec ->
            spec.canonicalName.equals(norm, ignoreCase = true) ||
                spec.aliases.any { it.equals(norm, ignoreCase = true) }
        } ?: popularApps.firstOrNull { spec ->
            spec.aliases.any { alias -> alias.length >= 3 && (norm.contains(alias) || alias.contains(norm)) }
        }
    }

    fun getPackageInstallState(pm: PackageManager, packageName: String): AppInstallState {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(
                    packageName,
                    PackageManager.ApplicationInfoFlags.of(PackageManager.MATCH_DISABLED_COMPONENTS.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
            }
            if (info.enabled) AppInstallState.INSTALLED else AppInstallState.DISABLED
        } catch (_: PackageManager.NameNotFoundException) {
            AppInstallState.NOT_INSTALLED
        } catch (_: Exception) {
            AppInstallState.NOT_INSTALLED
        }
    }

    fun resolveApp(context: Context, appQuery: String): ResolvedAppResult {
        val pm = context.packageManager
        val cleanQuery = appQuery.trim().trimEnd('.', '۔', '!', '?', '؟')

        // 1. Check known packages explicitly via <queries> (handles WhatsApp, TikTok, etc. reliably)
        val knownSpec = findKnownSpec(cleanQuery)
        if (knownSpec != null) {
            for (pkg in knownSpec.candidatePackages) {
                val state = getPackageInstallState(pm, pkg)
                if (state == AppInstallState.INSTALLED) {
                    val launchable = pm.getLaunchIntentForPackage(pkg) != null
                    val label = runCatching {
                        val ai = pm.getApplicationInfo(pkg, 0)
                        pm.getApplicationLabel(ai).toString().ifBlank { knownSpec.canonicalName }
                    }.getOrDefault(knownSpec.canonicalName)
                    return ResolvedAppResult(
                        query = cleanQuery,
                        displayName = label,
                        packageName = pkg,
                        installState = AppInstallState.INSTALLED,
                        canLaunch = launchable
                    )
                } else if (state == AppInstallState.DISABLED) {
                    return ResolvedAppResult(
                        query = cleanQuery,
                        displayName = knownSpec.canonicalName,
                        packageName = pkg,
                        installState = AppInstallState.DISABLED,
                        canLaunch = false
                    )
                }
            }
        }

        // 2. Fallback: query all launchable activities visible under <intent> MAIN/LAUNCHER
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }
        }.getOrDefault(emptyList())

        val norm = normalizeQuery(cleanQuery)
        val labeledApps = activities.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = info.loadLabel(pm).toString().trim()
            if (label.isEmpty()) null else label to pkg
        }.distinctBy { it.second }

        val match = labeledApps.firstOrNull { (label, _) -> label.equals(norm, ignoreCase = true) }
            ?: labeledApps.firstOrNull { (label, _) ->
                label.lowercase().startsWith(norm) || label.lowercase().contains(norm)
            }
            ?: labeledApps.firstOrNull { (label, _) ->
                val l = label.lowercase()
                l.length >= 3 && norm.contains(l)
            }

        if (match != null) {
            val (label, pkg) = match
            val state = getPackageInstallState(pm, pkg)
            val launchable = state == AppInstallState.INSTALLED && pm.getLaunchIntentForPackage(pkg) != null
            return ResolvedAppResult(
                query = cleanQuery,
                displayName = label,
                packageName = pkg,
                installState = state,
                canLaunch = launchable
            )
        }

        return ResolvedAppResult(
            query = cleanQuery,
            displayName = knownSpec?.canonicalName ?: cleanQuery,
            packageName = knownSpec?.candidatePackages?.firstOrNull(),
            installState = AppInstallState.NOT_INSTALLED,
            canLaunch = false
        )
    }

    fun listInstalledPopularApps(context: Context): List<ResolvedAppResult> {
        return popularApps.map { spec ->
            resolveApp(context, spec.canonicalName)
        }
    }
}
