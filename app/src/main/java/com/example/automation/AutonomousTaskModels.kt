package com.example.automation

import com.example.actions.DeviceAction

enum class AutonomousTaskActionType(val displayLabel: String, val requiresInternet: Boolean) {
    WHATSAPP_MESSAGE("WhatsApp Message", requiresInternet = true),
    SEND_SMS("Send SMS", requiresInternet = false),
    CALL_CONTACT("Call Contact", requiresInternet = false),
    OPEN_APP("Open App", requiresInternet = false),
    OPEN_SETTINGS("Open Settings", requiresInternet = false),
    OPEN_URL("Open Web Link", requiresInternet = true),
    DOWNLOAD_FILE("Download File", requiresInternet = true),
    SOCIAL_POST("Prepare Social Post", requiresInternet = true),
    MANAGE_FILES("Manage Files", requiresInternet = false),
    TOGGLE_FLASHLIGHT("Flashlight", requiresInternet = false),
    OPEN_CAMERA("Open Camera", requiresInternet = false),
    MEDIA_CONTROL("Media Control", requiresInternet = false),
    READ_SCREEN("Read Screen", requiresInternet = false),
    CLICK_UI("Tap UI Element", requiresInternet = false),
    SCROLL_SCREEN("Scroll Screen", requiresInternet = false),
    GLOBAL_NAV("Device Navigation", requiresInternet = false)
}

data class ParsedAutonomousTask(
    val title: String,
    val actionType: AutonomousTaskActionType,
    val targetQuery: String,
    val messageText: String = "",
    val settingsAction: String = "",
    val url: String = "",
    val cleanTempCache: Boolean = false,
    val deviceAction: DeviceAction? = null,
    val isUrdu: Boolean = false,
    val mediaMimeType: String = "video/*",
    val socialPlatform: SocialPlatform? = null
)

enum class AutonomousExecutionStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    FAILED,
    NEEDS_USER_TAP,
    NEEDS_PERMISSION,
    NEEDS_CONTACT_CHOICE
}

data class AutonomousExecutionResult(
    val taskId: String,
    val status: AutonomousExecutionStatus,
    val userMessage: String,
    val detail: String,
    val requiresContactsPermission: Boolean = false,
    val requiresAccessibility: Boolean = false,
    val contactChoices: List<ContactMatch> = emptyList(),
    val fallbackDeviceAction: DeviceAction? = null
)

data class PendingPermissionRequest(
    val permission: String,
    val originalPrompt: String,
    val reason: String
)
