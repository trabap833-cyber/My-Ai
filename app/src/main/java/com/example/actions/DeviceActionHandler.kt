package com.example.actions

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.DownloadManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import java.util.UUID

enum class MediaCommand(val displayLabel: String, val keyCode: Int) {
    PLAY_PAUSE("Play / Pause Media", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE),
    NEXT("Next Track", KeyEvent.KEYCODE_MEDIA_NEXT),
    PREVIOUS("Previous Track", KeyEvent.KEYCODE_MEDIA_PREVIOUS),
    VOLUME_UP("Increase Media Volume", KeyEvent.KEYCODE_VOLUME_UP),
    VOLUME_DOWN("Decrease Media Volume", KeyEvent.KEYCODE_VOLUME_DOWN)
}

data class DevicePermissionStatus(
    val microphoneGranted: Boolean,
    val cameraGranted: Boolean,
    val accessibilityEnabled: Boolean,
    val contactsGranted: Boolean = false
)

sealed interface DeviceAction {
    data class OpenApp(
        val appQuery: String,
        val resolvedLabel: String? = null,
        val packageName: String? = null
    ) : DeviceAction

    data class OpenSettings(
        val settingsLabel: String,
        val settingsAction: String
    ) : DeviceAction

    data class OpenUrl(val url: String) : DeviceAction

    data class DialNumber(val phoneNumber: String) : DeviceAction

    data class ShareText(val text: String) : DeviceAction

    data class AccessibilityNavigation(
        val commandLabel: String,
        val globalActionId: Int
    ) : DeviceAction

    data object ReadScreenContent : DeviceAction

    data class ClickUiElement(val targetLabel: String) : DeviceAction

    data class ScrollScreen(val direction: ScrollDirection) : DeviceAction

    data class MediaControl(val command: MediaCommand) : DeviceAction

    data object OpenCamera : DeviceAction

    data class ToggleFlashlight(val turnOn: Boolean? = null) : DeviceAction

    data class ManageFiles(
        val cleanTempCache: Boolean = false,
        val openDownloads: Boolean = true
    ) : DeviceAction

    data class DownloadUrl(
        val url: String,
        val fileName: String = ""
    ) : DeviceAction
}

data class DeviceActionProposal(
    val id: String = UUID.randomUUID().toString(),
    val action: DeviceAction,
    val title: String,
    val description: String,
    val permissionScope: String = "Android Intent (No extra permission required)",
    val requiresAccessibility: Boolean = false,
    val isAvailable: Boolean = true,
    val installState: AppInstallState? = null
)

object DeviceActionHandler {

    @Volatile
    private var lastKnownTorchOn: Boolean = false

    private val NON_ACTION_QUESTION_REGEX = Regex(
        "^\\s*(how\\s+(to|do|does|can)|what\\s+(is|are)|why\\s+(is|do|does|are)|explain|describe|tell\\s+me\\s+about|write\\s+(kotlin|java|python|code|a\\s+script))\\b",
        RegexOption.IGNORE_CASE
    )

    private val SCHEDULE_TIME_MARKER_REGEX = Regex(
        "(?:\\bafter\\s+\\w+|\\bin\\s+\\d+|\\bevery\\s+(?:day|night|morning|evening|week|hour|monday|tuesday|wednesday|thursday|friday|saturday|sunday)|\\bweekly\\b|\\btomorrow\\b|\\bat\\s+\\d{1,2}|\\bremind\\s+me\\b|منٹ\\s*بعد|گھنٹے\\s*بعد|گھنٹہ\\s*بعد|سیکنڈ\\s*بعد|روزانہ|ہر\\s*ہفتے|ہفتہ\\s*وار|کل\\s*صبح|یاد\\s*دہانی|baad\\s+khol|min(?:ute)?s?\\s+baad|\\b(?:shaam|raat|subah)\\s+\\d{1,2}\\s*baje|\\b\\d{1,2}\\s*baje|\\bhar\\s+hafte\\b|\\b\\d{4}-\\d{2}-\\d{2}\\b)",
        RegexOption.IGNORE_CASE
    )

    private val READ_SCREEN_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:can\\s+you\\s+)?(?:read\\s+(?:my\\s+|the\\s+|active\\s+)?screen(?:\\s+(?:text|content|contents|nodes))?|scan\\s+(?:my\\s+|the\\s+)?screen|what(?:'s|\\s+is)\\s+on\\s+(?:my\\s+|the\\s+)?screen|اسکرین\\s*(?:پڑھو|پڑھیں|پر\\s*کیا\\s*ہے))\\s*[?؟۔.]?\\s*$",
        RegexOption.IGNORE_CASE
    )

    private val SCROLL_DOWN_PHRASES = setOf(
        "scroll down", "swipe down", "page down", "scroll down on screen",
        "نیچے سکرول کرو", "نیچے اسکرول کریں", "نیچے جاؤ"
    )

    private val SCROLL_UP_PHRASES = setOf(
        "scroll up", "swipe up", "page up", "scroll up on screen",
        "اوپر سکرول کرو", "اوپر اسکرول کریں", "اوپر جاؤ"
    )

    private val CLICK_UI_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:can\\s+you\\s+)?(?:tap|click|press|select)(?:\\s+(?:the\\s+)?(?:button|option|item|tab|link))?\\s+(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val OPEN_VERB_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:can\\s+you\\s+|could\\s+you\\s+)?(?:open|launch|start|go\\s+to|show|take\\s+me\\s+to|turn\\s+on|turn\\s+off|enable|disable|toggle)\\s+(.+)$",
        RegexOption.IGNORE_CASE
    )

    // Urdu & Roman Urdu: "WhatsApp کھولو", "واٹس ایپ کھولیں", "TikTok open karo", "YouTube chala do"
    private val URDU_OPEN_SUFFIX_REGEX = Regex(
        "^\\s*(?:جی\\s+|براہ\\s*کرم\\s+|مہربانی\\s*کر\\s*کے\\s+)?(.+?)\\s+(?:کھولو|کھولیں|کھول\\s*دو|کھول\\s*دیں|اوپن\\s*کرو|اوپن\\s*کریں|چلاؤ|چلائیں|kholo|khol\\s*do|open\\s*karo|open\\s*karein|chalao|chala\\s*do)\\s*[۔.!?؟]*\\s*$",
        RegexOption.IGNORE_CASE
    )

    private val DIAL_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:can\\s+you\\s+)?(?:dial|call|phone)\\s+([+0-9*#()\\-\\s]{3,25})\\s*$",
        RegexOption.IGNORE_CASE
    )

    private val SHARE_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:can\\s+you\\s+)?share\\s+(?:this\\s*(?:text|message)?\\s*[:\\-]?\\s*)?(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val NON_APP_NOUNS = setOf(
        "chat", "new chat", "conversation", "new conversation", "this file", "file",
        "document", "pdf", "image", "photo", "picture", "my pc", "pc", "computer",
        "laptop", "desktop", "mac", "windows", "program", "software", "terminal",
        "command prompt", "cmd", "powershell"
    )

    private val NON_CLICK_TARGETS = setOf(
        "enter", "shift", "ctrl", "alt", "here to learn", "this link"
    )

    @JvmStatic
    fun extractDeviceActionFromPrompt(rawPrompt: String): DeviceAction? = parseDeviceActionRequest(rawPrompt)

    private fun stripPoliteTokens(raw: String): String {
        return raw.trim()
            .replace(Regex("^(?:please|kindly|جی|براہ\\s*کرم)\\s+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(?:please|kindly|now|جی|براہ\\s*کرم)[۔.!?؟]*$", RegexOption.IGNORE_CASE), "")
            .trim()
            .trimEnd('.', '۔', '!', '?', '؟')
            .trim()
    }

    fun parseDeviceActionRequest(rawPrompt: String): DeviceAction? {
        val trimmed = rawPrompt.trim()
        if (trimmed.isEmpty()) return null

        // Scheduled requests (e.g. "Open WhatsApp after one minute") belong to TaskScheduleParser, not immediate execution
        if (SCHEDULE_TIME_MARKER_REGEX.containsMatchIn(trimmed)) {
            return null
        }

        // Explicit active screen read request (check before general "what is" question filter)
        if (READ_SCREEN_REGEX.matches(trimmed)) {
            return DeviceAction.ReadScreenContent
        }

        if (NON_ACTION_QUESTION_REGEX.containsMatchIn(trimmed)) return null

        val cleaned = stripPoliteTokens(trimmed)
        val lower = cleaned.lowercase()
            .replace(Regex("\\b(the|my)\\s+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

        // Explicit Accessibility & Urdu hardware commands (always confirmation-gated)
        when {
            lower in setOf("go home", "press home", "home screen", "navigate home", "ہوم پر جاؤ", "ہوم اسکرین پر جاؤ") ->
                return DeviceAction.AccessibilityNavigation(
                    commandLabel = "Go to Android Home Screen",
                    globalActionId = AccessibilityService.GLOBAL_ACTION_HOME
                )
            lower in setOf("go back", "press back", "navigate back", "واپس جاؤ", "بیک جاؤ") ->
                return DeviceAction.AccessibilityNavigation(
                    commandLabel = "Press Android Back Button",
                    globalActionId = AccessibilityService.GLOBAL_ACTION_BACK
                )
            lower in setOf("open recents", "show recent apps", "recent apps", "حالیہ ایپس دکھاؤ") ->
                return DeviceAction.AccessibilityNavigation(
                    commandLabel = "Show Recent Apps",
                    globalActionId = AccessibilityService.GLOBAL_ACTION_RECENTS
                )
            lower in setOf("open notifications", "show notifications", "notification shade", "pull down notifications", "نوٹیفکیشنز کھولو") ->
                return DeviceAction.AccessibilityNavigation(
                    commandLabel = "Open Notifications Panel",
                    globalActionId = AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                )
            lower in setOf("open quick settings", "show quick settings") ->
                return DeviceAction.AccessibilityNavigation(
                    commandLabel = "Open Quick Settings",
                    globalActionId = AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
                )
            lower in SCROLL_DOWN_PHRASES ->
                return DeviceAction.ScrollScreen(ScrollDirection.DOWN)
            lower in SCROLL_UP_PHRASES ->
                return DeviceAction.ScrollScreen(ScrollDirection.UP)
            lower in setOf("open camera", "launch camera", "start camera", "کیمرہ کھولو", "کیمرہ چلاؤ") ->
                return DeviceAction.OpenCamera
            lower in setOf(
                "turn on flashlight", "switch on flashlight", "flashlight on", "enable flashlight",
                "turn on torch", "switch on torch", "torch on", "enable torch",
                "فلیش لائٹ آن کرو", "ٹارچ آن کرو"
            ) ->
                return DeviceAction.ToggleFlashlight(turnOn = true)
            lower in setOf(
                "turn off flashlight", "switch off flashlight", "flashlight off", "disable flashlight",
                "turn off torch", "switch off torch", "torch off", "disable torch",
                "فلیش لائٹ آف کرو", "فلیش لائٹ بند کرو", "ٹارچ بند کرو"
            ) ->
                return DeviceAction.ToggleFlashlight(turnOn = false)
            lower in setOf("toggle flashlight", "flashlight", "torch", "toggle torch") ->
                return DeviceAction.ToggleFlashlight(turnOn = null)
            lower in setOf("play music", "pause music", "play media", "pause media", "play pause", "resume music") ->
                return DeviceAction.MediaControl(MediaCommand.PLAY_PAUSE)
            lower in setOf("next song", "next track", "skip song", "skip track") ->
                return DeviceAction.MediaControl(MediaCommand.NEXT)
            lower in setOf("previous song", "previous track", "last song") ->
                return DeviceAction.MediaControl(MediaCommand.PREVIOUS)
            lower in setOf("volume up", "increase volume", "turn up volume", "louder", "آواز تیز کرو") ->
                return DeviceAction.MediaControl(MediaCommand.VOLUME_UP)
            lower in setOf("volume down", "decrease volume", "turn down volume", "quieter", "آواز کم کرو") ->
                return DeviceAction.MediaControl(MediaCommand.VOLUME_DOWN)
            lower in setOf(
                "turn on wifi", "turn off wifi", "turn on wi-fi", "turn off wi-fi",
                "wifi on", "wifi off", "wi-fi on", "wi-fi off", "toggle wifi", "toggle wi-fi",
                "wifi on karo", "wifi band karo", "wifi band kar dena",
                "wi-fi on karo", "wi-fi band karo", "wi-fi band kar dena",
                "وائی فائی بند کرو", "وائی فائی آن کرو"
            ) -> {
                val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Settings.Panel.ACTION_INTERNET_CONNECTIVITY
                } else {
                    Settings.ACTION_WIFI_SETTINGS
                }
                return DeviceAction.OpenSettings(
                    settingsLabel = "Wi-Fi & Internet Panel",
                    settingsAction = action
                )
            }
        }

        // Click / Tap visible UI element by label
        CLICK_UI_REGEX.matchEntire(cleaned)?.let { match ->
            var target = match.groupValues[1].trim().trim('"', '\'')
            if (target.lowercase().startsWith("on ")) target = target.drop(3).trim()
            if (target.lowercase().startsWith("the ")) target = target.drop(4).trim()
            val targetLower = target.lowercase()
            if (target.isNotEmpty() && targetLower !in NON_CLICK_TARGETS && target.length <= 60) {
                return DeviceAction.ClickUiElement(target)
            }
        }

        // Dial intent (zero permission - opens Android Dialer with prefilled number)
        DIAL_REGEX.matchEntire(cleaned)?.let { match ->
            val rawNumber = match.groupValues[1].trim()
            val digitCount = rawNumber.count { it.isDigit() }
            if (digitCount >= 3) {
                return DeviceAction.DialNumber(rawNumber)
            }
        }

        // Share intent
        SHARE_REGEX.matchEntire(cleaned)?.let { match ->
            val payload = match.groupValues[1].trim()
            if (payload.isNotEmpty() && !payload.equals("screen", ignoreCase = true) && !payload.equals("app", ignoreCase = true) && !payload.equals("my ai", ignoreCase = true)) {
                return DeviceAction.ShareText(payload)
            }
        }

        // Urdu & Roman Urdu suffix commands (e.g. "WhatsApp کھولو", "وائی فائی سیٹنگز کھولو")
        URDU_OPEN_SUFFIX_REGEX.matchEntire(trimmed)?.let { urduMatch ->
            val rawTarget = urduMatch.groupValues[1].trim()
            return resolveOpenTarget(rawTarget)
        }

        // English Open / Launch / Settings commands
        val openMatch = OPEN_VERB_REGEX.matchEntire(cleaned) ?: return null
        return resolveOpenTarget(openMatch.groupValues[1].trim())
    }

    private fun resolveOpenTarget(rawTarget: String): DeviceAction? {
        var target = rawTarget.trim().trimEnd('.', '۔', '!', '?', '؟')
        listOf("the ", "my ", "a ", "an ").forEach { article ->
            if (target.lowercase().startsWith(article)) {
                target = target.drop(article.length).trim()
            }
        }
        if (target.lowercase().endsWith(" app") || target.endsWith(" ایپ")) {
            target = target.dropLast(4).trim()
        }
        val targetLower = target.lowercase()
        if (targetLower.isEmpty() || targetLower in NON_APP_NOUNS) return null

        resolveSettingsAction(targetLower)?.let { (label, action) ->
            return DeviceAction.OpenSettings(settingsLabel = label, settingsAction = action)
        }

        if (targetLower.startsWith("http://") || targetLower.startsWith("https://")) {
            return DeviceAction.OpenUrl(target)
        }
        if (Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+(/.*)?$", RegexOption.IGNORE_CASE).matches(target)) {
            return DeviceAction.OpenUrl("https://$target")
        }

        return DeviceAction.OpenApp(appQuery = target)
    }

    private fun resolveSettingsAction(targetLower: String): Pair<String, String>? {
        return when {
            targetLower.contains("wi-fi") || targetLower.contains("wifi") || targetLower.contains("وائی فائی") ->
                "Wi-Fi Settings" to Settings.ACTION_WIFI_SETTINGS
            targetLower.contains("bluetooth") || targetLower.contains("بلوٹوتھ") ->
                "Bluetooth Settings" to Settings.ACTION_BLUETOOTH_SETTINGS
            targetLower.contains("accessibility") ->
                "Accessibility Settings" to Settings.ACTION_ACCESSIBILITY_SETTINGS
            targetLower.contains("display") || targetLower.contains("brightness") ->
                "Display Settings" to Settings.ACTION_DISPLAY_SETTINGS
            targetLower.contains("sound") || targetLower.contains("volume") ->
                "Sound Settings" to Settings.ACTION_SOUND_SETTINGS
            targetLower.contains("location") || targetLower.contains("gps") || targetLower.contains("لوکیشن") ->
                "Location Settings" to Settings.ACTION_LOCATION_SOURCE_SETTINGS
            targetLower.contains("battery") || targetLower.contains("بیٹری") ->
                "Battery Saver Settings" to Settings.ACTION_BATTERY_SAVER_SETTINGS
            targetLower.contains("notification") -> {
                val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Settings.ACTION_APP_NOTIFICATION_SETTINGS
                } else {
                    Settings.ACTION_SETTINGS
                }
                "Notification Settings" to action
            }
            targetLower.contains("date") || targetLower.contains("time") ->
                "Date & Time Settings" to Settings.ACTION_DATE_SETTINGS
            targetLower.contains("language") ->
                "Language Settings" to Settings.ACTION_LOCALE_SETTINGS
            targetLower in setOf("settings", "system settings", "android settings", "سیٹنگز", "سیٹنگ") ->
                "Android Settings" to Settings.ACTION_SETTINGS
            targetLower in setOf("apps", "app settings", "installed apps", "ایپس") ->
                "Apps Settings" to Settings.ACTION_APPLICATION_SETTINGS
            else -> null
        }
    }

    fun resolveLaunchableApp(context: Context, appQuery: String): Pair<String, String>? {
        val resolved = AppCatalogResolver.resolveApp(context, appQuery)
        val pkg = resolved.packageName
        return if (resolved.installState == AppInstallState.INSTALLED && pkg != null) {
            resolved.displayName to pkg
        } else {
            null
        }
    }

    fun buildProposal(context: Context, parsed: DeviceAction): DeviceActionProposal {
        return when (parsed) {
            is DeviceAction.OpenApp -> {
                val resolved = AppCatalogResolver.resolveApp(context, parsed.appQuery)
                when (resolved.installState) {
                    AppInstallState.INSTALLED -> {
                        val pkg = resolved.packageName!!
                        DeviceActionProposal(
                            action = parsed.copy(resolvedLabel = resolved.displayName, packageName = pkg),
                            title = "Open ${resolved.displayName}",
                            description = "Launch the installed Android app \"${resolved.displayName}\" ($pkg). Tap Confirm to proceed.",
                            isAvailable = true,
                            installState = AppInstallState.INSTALLED
                        )
                    }
                    AppInstallState.DISABLED -> {
                        DeviceActionProposal(
                            action = parsed.copy(resolvedLabel = resolved.displayName, packageName = resolved.packageName),
                            title = "App Disabled: \"${resolved.displayName}\"",
                            description = "${resolved.displayName} (${resolved.packageName}) is installed on this phone but currently disabled in Android App Settings.",
                            isAvailable = false,
                            installState = AppInstallState.DISABLED
                        )
                    }
                    AppInstallState.NOT_INSTALLED -> {
                        DeviceActionProposal(
                            action = parsed,
                            title = "App Not Installed: \"${resolved.displayName}\"",
                            description = "\"${resolved.displayName}\" is not installed on this Android device.",
                            isAvailable = false,
                            installState = AppInstallState.NOT_INSTALLED
                        )
                    }
                }
            }
            is DeviceAction.OpenSettings -> DeviceActionProposal(
                action = parsed,
                title = "Open ${parsed.settingsLabel}",
                description = "Open Android ${parsed.settingsLabel} manually so you can adjust your device preferences.",
                isAvailable = true
            )
            is DeviceAction.OpenUrl -> DeviceActionProposal(
                action = parsed,
                title = "Open Web Link",
                description = "Open ${parsed.url} in your browser.",
                isAvailable = true
            )
            is DeviceAction.DialNumber -> DeviceActionProposal(
                action = parsed,
                title = "Open Dialer",
                description = "Prefill phone dialer with ${parsed.phoneNumber}. No call is placed automatically.",
                isAvailable = true
            )
            is DeviceAction.ShareText -> DeviceActionProposal(
                action = parsed,
                title = "Share Text",
                description = "Open Android Share sheet for: \"${parsed.text.take(80)}\"",
                isAvailable = true
            )
            is DeviceAction.AccessibilityNavigation -> {
                val enabled = isAccessibilityServiceEnabled(context)
                DeviceActionProposal(
                    action = parsed,
                    title = parsed.commandLabel,
                    description = if (enabled) {
                        "Perform confirmed Accessibility action: ${parsed.commandLabel}."
                    } else {
                        "Requires MY AI Accessibility Service to be enabled manually in Android Accessibility Settings."
                    },
                    requiresAccessibility = true,
                    isAvailable = enabled
                )
            }
            is DeviceAction.ReadScreenContent -> {
                val enabled = isAccessibilityServiceEnabled(context)
                DeviceActionProposal(
                    action = parsed,
                    title = "Read Active Screen Content",
                    description = if (enabled) {
                        "Read visible text and clickable labels on the current Android screen and display them in chat."
                    } else {
                        "Requires MY AI Accessibility Service to be enabled manually in Android Accessibility Settings."
                    },
                    requiresAccessibility = true,
                    isAvailable = enabled
                )
            }
            is DeviceAction.ClickUiElement -> {
                val enabled = isAccessibilityServiceEnabled(context)
                DeviceActionProposal(
                    action = parsed,
                    title = "Tap \"${parsed.targetLabel}\"",
                    description = if (enabled) {
                        "Locate and tap the visible UI button or label \"${parsed.targetLabel}\" on the active screen."
                    } else {
                        "Requires MY AI Accessibility Service to be enabled manually in Android Accessibility Settings."
                    },
                    requiresAccessibility = true,
                    isAvailable = enabled
                )
            }
            is DeviceAction.ScrollScreen -> {
                val enabled = isAccessibilityServiceEnabled(context)
                DeviceActionProposal(
                    action = parsed,
                    title = "Scroll ${parsed.direction.displayLabel}",
                    description = if (enabled) {
                        "Scroll the active Android screen ${parsed.direction.displayLabel.lowercase()}."
                    } else {
                        "Requires MY AI Accessibility Service to be enabled manually in Android Accessibility Settings."
                    },
                    permissionScope = "Optional MY AI Accessibility Service",
                    requiresAccessibility = true,
                    isAvailable = enabled
                )
            }
            is DeviceAction.MediaControl -> DeviceActionProposal(
                action = parsed,
                title = parsed.command.displayLabel,
                description = "Send a standard Android media/volume command (${parsed.command.displayLabel}) using AudioManager.",
                permissionScope = "Android AudioManager (No Accessibility required)",
                isAvailable = true
            )
            is DeviceAction.OpenCamera -> DeviceActionProposal(
                action = parsed,
                title = "Launch Camera App",
                description = "Open your device's default Android Camera app cleanly via system Intent.",
                permissionScope = "Android Camera Intent (No background access)",
                isAvailable = true
            )
            is DeviceAction.ToggleFlashlight -> {
                val targetLabel = when (parsed.turnOn) {
                    true -> "Turn On Flashlight"
                    false -> "Turn Off Flashlight"
                    null -> if (lastKnownTorchOn) "Turn Off Flashlight" else "Turn On Flashlight"
                }
                DeviceActionProposal(
                    action = parsed,
                    title = targetLabel,
                    description = "Use Android CameraManager torch API on your rear camera flash with your confirmation.",
                    permissionScope = "Android Camera Flash Hardware",
                    isAvailable = true
                )
            }
            is DeviceAction.ManageFiles -> DeviceActionProposal(
                action = parsed,
                title = if (parsed.cleanTempCache) "Clean App Temp Cache" else "Open Files & Downloads",
                description = if (parsed.cleanTempCache) {
                    "Clear temporary cache files stored in MY AI's app-private cache directory."
                } else {
                    "Open Android Downloads / Files browser safely without broad storage permissions."
                },
                permissionScope = "Scoped Android Storage (Zero extra permission)",
                isAvailable = true
            )
            is DeviceAction.DownloadUrl -> DeviceActionProposal(
                action = parsed,
                title = "Download File via DownloadManager",
                description = "Enqueue ${parsed.url} in Android DownloadManager.",
                permissionScope = "Android DownloadManager",
                isAvailable = true
            )
        }
    }

    fun formatProposalReply(proposal: DeviceActionProposal, languageCode: String): String {
        val isUrdu = languageCode.equals("ur", ignoreCase = true)
        if (isUrdu) {
            return when {
                proposal.requiresAccessibility && !proposal.isAvailable ->
                    "**${proposal.title}** کے لیے MY AI Accessibility Service کا فعال ہونا ضروری ہے۔\n\nMY AI پسِ پردہ کوئی کام خودکار طور پر نہیں کرتا۔ براہ کرم نیچے **Accessibility Settings** کھول کر اسے دستی طور پر آن کریں۔"
                proposal.isAvailable -> {
                    val actionSubject = when (val a = proposal.action) {
                        is DeviceAction.OpenApp -> "${a.resolvedLabel ?: a.appQuery} کھولنے"
                        is DeviceAction.OpenSettings -> "${a.settingsLabel} کھولنے"
                        else -> proposal.title
                    }
                    "جی، میں نے $actionSubject کا عمل تیار کر دیا ہے۔ جاری رکھنے کے لیے نیچے **Confirm & Run** دبائیں۔"
                }
                proposal.installState == AppInstallState.DISABLED ->
                    "یہ ایپ آپ کے فون میں موجود ہے لیکن اس وقت Disabled ہے۔ براہ کرم Android App Settings میں جا کر اسے فعال کریں۔"
                else ->
                    "**${proposal.title}**\n\nیہ ایپ اس فون پر انسٹال نہیں ہے۔"
            }
        }

        return when {
            proposal.requiresAccessibility && !proposal.isAvailable ->
                "**${proposal.title}** requires MY AI's optional Accessibility Service.\n\n${proposal.description}\n\nMY AI never runs device actions silently and does not control PCs directly. Tap **Open Accessibility Settings** below to enable it manually."
            proposal.isAvailable ->
                "I prepared the Android action **${proposal.title}**.\n\n${proposal.description}\n\nMY AI never executes device actions silently and does not control PCs directly. Tap **Confirm & Run** below to proceed."
            else ->
                "**${proposal.title}**\n\n${proposal.description}"
        }
    }

    fun executeDeviceAction(context: Context, action: DeviceAction): Result<String> = runCatching {
        when (action) {
            is DeviceAction.OpenApp -> {
                val resolved = if (action.packageName != null) {
                    ResolvedAppResult(
                        query = action.appQuery,
                        displayName = action.resolvedLabel ?: action.appQuery,
                        packageName = action.packageName,
                        installState = AppCatalogResolver.getPackageInstallState(context.packageManager, action.packageName),
                        canLaunch = context.packageManager.getLaunchIntentForPackage(action.packageName) != null
                    )
                } else {
                    AppCatalogResolver.resolveApp(context, action.appQuery)
                }
                when (resolved.installState) {
                    AppInstallState.NOT_INSTALLED ->
                        throw IllegalStateException("\"${resolved.displayName}\" is not installed on this device.")
                    AppInstallState.DISABLED ->
                        throw IllegalStateException("\"${resolved.displayName}\" is installed but disabled in Android Settings.")
                    AppInstallState.INSTALLED -> {
                        val pkg = resolved.packageName
                            ?: throw IllegalStateException("Package name unavailable for \"${resolved.displayName}\".")
                        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
                            ?: throw IllegalStateException("App \"${resolved.displayName}\" has no launchable activity.")
                        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(launchIntent)
                        "Opened ${resolved.displayName}"
                    }
                }
            }
            is DeviceAction.OpenSettings -> {
                val intent = Intent(action.settingsAction).apply {
                    if (action.settingsAction == Settings.ACTION_APP_NOTIFICATION_SETTINGS &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ) {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val launched = runCatching { context.startActivity(intent) }
                if (launched.isFailure && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    action.settingsAction == Settings.Panel.ACTION_INTERNET_CONNECTIVITY
                ) {
                    val fallback = Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(fallback)
                } else {
                    launched.getOrThrow()
                }
                "Opened ${action.settingsLabel}"
            }
            is DeviceAction.OpenUrl -> {
                val intent = Intent(Intent.ACTION_VIEW, action.url.toUri()).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "Opened ${action.url}"
            }
            is DeviceAction.DialNumber -> {
                val intent = Intent(Intent.ACTION_DIAL, "tel:${Uri.encode(action.phoneNumber)}".toUri()).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "Opened dialer for ${action.phoneNumber}"
            }
            is DeviceAction.ShareText -> {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, action.text)
                }
                val chooser = Intent.createChooser(sendIntent, "Share via").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
                "Opened share sheet"
            }
            is DeviceAction.AccessibilityNavigation -> {
                if (!isAccessibilityServiceEnabled(context)) {
                    throw IllegalStateException("Enable MY AI Accessibility Service in Android Settings first.")
                }
                val ok = MyAiAccessibilityService.performConfirmedGlobalAction(action.globalActionId)
                if (!ok) {
                    throw IllegalStateException("Accessibility Service is not currently active.")
                }
                "Executed: ${action.commandLabel}"
            }
            is DeviceAction.ReadScreenContent -> {
                if (!isAccessibilityServiceEnabled(context)) {
                    throw IllegalStateException("Enable MY AI Accessibility Service in Android Settings first.")
                }
                MyAiAccessibilityService.readActiveScreenSummary().getOrThrow()
            }
            is DeviceAction.ClickUiElement -> {
                if (!isAccessibilityServiceEnabled(context)) {
                    throw IllegalStateException("Enable MY AI Accessibility Service in Android Settings first.")
                }
                MyAiAccessibilityService.performConfirmedClickByLabel(action.targetLabel).getOrThrow()
            }
            is DeviceAction.ScrollScreen -> {
                if (!isAccessibilityServiceEnabled(context)) {
                    throw IllegalStateException("Enable MY AI Accessibility Service in Android Settings first.")
                }
                MyAiAccessibilityService.performConfirmedScroll(action.direction).getOrThrow()
            }
            is DeviceAction.MediaControl -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    ?: throw IllegalStateException("AudioManager is unavailable on this device.")
                when (action.command) {
                    MediaCommand.VOLUME_UP -> {
                        am.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_RAISE,
                            AudioManager.FLAG_SHOW_UI
                        )
                        "Increased media volume"
                    }
                    MediaCommand.VOLUME_DOWN -> {
                        am.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_LOWER,
                            AudioManager.FLAG_SHOW_UI
                        )
                        "Decreased media volume"
                    }
                    MediaCommand.PLAY_PAUSE,
                    MediaCommand.NEXT,
                    MediaCommand.PREVIOUS -> {
                        val downEvent = KeyEvent(KeyEvent.ACTION_DOWN, action.command.keyCode)
                        val upEvent = KeyEvent(KeyEvent.ACTION_UP, action.command.keyCode)
                        am.dispatchMediaKeyEvent(downEvent)
                        am.dispatchMediaKeyEvent(upEvent)
                        "Sent media command: ${action.command.displayLabel}"
                    }
                }
            }
            is DeviceAction.OpenCamera -> {
                val camIntent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(camIntent)
                "Launched Camera app"
            }
            is DeviceAction.ToggleFlashlight -> {
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                    ?: throw IllegalStateException("CameraManager is unavailable on this device.")
                val flashCameraId = cm.cameraIdList.firstOrNull { id ->
                    val chars = cm.getCameraCharacteristics(id)
                    chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: throw IllegalStateException("No camera flashlight hardware detected on this device.")
                val nextState = action.turnOn ?: !lastKnownTorchOn
                cm.setTorchMode(flashCameraId, nextState)
                lastKnownTorchOn = nextState
                if (nextState) "Flashlight turned ON" else "Flashlight turned OFF"
            }
            is DeviceAction.ManageFiles -> {
                if (action.cleanTempCache) {
                    val freed = cleanDirectoryRecursively(context.cacheDir)
                    val kb = freed / 1024L
                    "Cleaned app temporary cache (${kb} KB freed)."
                } else {
                    val dlIntent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val launched = runCatching { context.startActivity(dlIntent) }.isSuccess
                    if (!launched) {
                        val fallback = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(fallback)
                    }
                    "Opened Android Downloads / Files"
                }
            }
            is DeviceAction.DownloadUrl -> {
                val cleanUrl = action.url.trim()
                if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
                    !cleanUrl.startsWith("https://", ignoreCase = true)
                ) {
                    throw IllegalArgumentException("Provide an HTTP/HTTPS download link to download.")
                }
                val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                    ?: throw IllegalStateException("Android DownloadManager is unavailable on this device.")
                val inferredName = action.fileName.ifBlank {
                    cleanUrl.substringAfterLast('/').substringBefore('?').ifBlank { "myai_download" }
                }
                val request = DownloadManager.Request(cleanUrl.toUri()).apply {
                    setTitle(inferredName)
                    setDescription("Downloading via MY AI")
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                }
                val downloadId = dm.enqueue(request)
                "Started system download ($inferredName • ID $downloadId)"
            }
        }
    }

    private fun cleanDirectoryRecursively(dir: java.io.File?): Long {
        if (dir == null || !dir.exists()) return 0L
        var freed = 0L
        dir.listFiles()?.forEach { child ->
            freed += if (child.isDirectory) {
                val sub = cleanDirectoryRecursively(child)
                child.delete()
                sub
            } else {
                val len = child.length()
                if (child.delete()) len else 0L
            }
        }
        return freed
    }

    fun getPermissionStatus(context: Context): DevicePermissionStatus {
        val mic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val cam = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val contacts = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        return DevicePermissionStatus(
            microphoneGranted = mic,
            cameraGranted = cam,
            accessibilityEnabled = isAccessibilityServiceEnabled(context),
            contactsGranted = contacts
        )
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        if (MyAiAccessibilityService.isConnected.value) return true
        val expectedComponent = ComponentName(context, MyAiAccessibilityService::class.java)
        val enabledServices = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        }.getOrNull().orEmpty()
        return enabledServices.split(':')
            .mapNotNull { ComponentName.unflattenFromString(it) }
            .any { it == expectedComponent }
    }

    fun openAccessibilitySettings(context: Context): Result<Unit> = runCatching {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun openAppPermissionsSettings(context: Context): Result<Unit> = runCatching {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
