package com.example

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.actions.WhatsAppAutomationResult
import com.example.ai.AiTaskBrain
import com.example.ai.GeminiAiService
import com.example.ai.local.LiteRtLmEngine
import com.example.automation.AutonomousExecutionStatus
import com.example.automation.AutonomousTaskActionType
import com.example.automation.AutonomousTaskExecutor
import com.example.automation.AutonomousTaskParser
import com.example.automation.ContactLookupResult
import com.example.automation.ContactMatch
import com.example.automation.ContactResolver
import com.example.automation.ScheduledActionType
import com.example.automation.SocialMediaAutomationManager
import com.example.automation.SocialPlatform
import com.example.automation.TaskScheduleParser
import com.example.automation.TaskSchedulerEngine
import com.example.connectivity.ConnectivityObserver
import com.example.connectivity.ConnectivityStatus
import com.example.connectivity.NetworkTransport
import com.example.data.LanguageDetector
import com.example.data.local.MyAiDatabase
import com.google.firebase.ai.type.TextPart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutonomousTaskAndPersonalityRobolectricTest {

    private lateinit var context: Context
    private lateinit var db: MyAiDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MyAiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Suppress("DEPRECATION")
    private fun installFakeWhatsApp() {
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val waPkg = PackageInfo().apply {
            packageName = "com.whatsapp"
            applicationInfo = ApplicationInfo().apply {
                packageName = "com.whatsapp"
                name = "WhatsApp"
                enabled = true
            }
        }
        shadowPm.installPackage(waPkg)
        shadowPm.addActivityIfNotPresent(android.content.ComponentName("com.whatsapp", "com.whatsapp.Main"))
        val waLaunch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage("com.whatsapp")
        shadowPm.addResolveInfoForIntent(
            waLaunch,
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = "com.whatsapp"
                    name = "com.whatsapp.Main"
                }
            }
        )
        val waView = Intent(Intent.ACTION_VIEW).setPackage("com.whatsapp")
        shadowPm.addResolveInfoForIntent(
            waView,
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = "com.whatsapp"
                    name = "com.whatsapp.Main"
                }
            }
        )
    }

    @Test
    fun `parses compound WhatsApp SMS Call and File commands without misclassifying body as reminder`() {
        val romanUrduPrompt = "WhatsApp kholo aur Ali ko message bhejo: Main 10 minute mein aa raha hoon."
        // Must NOT parse as a reminder or 10-minute scheduled delay!
        assertNull(TaskScheduleParser.parse(romanUrduPrompt))

        val parsedWa = AutonomousTaskParser.parse(romanUrduPrompt)
        assertNotNull(parsedWa)
        assertEquals(AutonomousTaskActionType.WHATSAPP_MESSAGE, parsedWa!!.actionType)
        assertEquals("Ali", parsedWa.targetQuery)
        assertEquals("Main 10 minute mein aa raha hoon.", parsedWa.messageText)

        // English compound command
        val enWa = AutonomousTaskParser.parse("Open WhatsApp and send message to Sara: Meeting starts in 5 minutes")
        assertNotNull(enWa)
        assertEquals(AutonomousTaskActionType.WHATSAPP_MESSAGE, enWa!!.actionType)
        assertEquals("Sara", enWa.targetQuery)
        assertEquals("Meeting starts in 5 minutes", enWa.messageText)

        // Scheduled WhatsApp command explicitly asking for a delay schedules WHATSAPP_MESSAGE instead of REMINDER
        val schedWa = TaskScheduleParser.parse("10 منٹ بعد Ali کو WhatsApp میسج بھیجو: میں آ رہا ہوں")
        assertNotNull(schedWa)
        assertEquals(ScheduledActionType.WHATSAPP_MESSAGE, schedWa!!.actionType)

        // SMS and Call
        val sms = AutonomousTaskParser.parse("Send SMS to Bilal: Call me back")
        assertEquals(AutonomousTaskActionType.SEND_SMS, sms?.actionType)
        assertEquals("Bilal", sms?.targetQuery)
        assertEquals("Call me back", sms?.messageText)

        val call = AutonomousTaskParser.parse("Ali ko call karo")
        assertEquals(AutonomousTaskActionType.CALL_CONTACT, call?.actionType)
        assertEquals("Ali", call?.targetQuery)

        // File management
        val cacheClean = AutonomousTaskParser.parse("Clean app cache")
        assertEquals(AutonomousTaskActionType.MANAGE_FILES, cacheClean?.actionType)
        assertTrue(cacheClean?.cleanTempCache == true)

        // Reminder stays a reminder
        assertNull(AutonomousTaskParser.parse("Remind me tomorrow at 9 AM to take medicine"))

        // ContactResolver WhatsApp digit formatting
        assertEquals("923054337813", ContactResolver.toWhatsAppDigits("03054337813"))
        assertEquals("923054337813", ContactResolver.toWhatsAppDigits("+92 305-4337813"))
    }

    @Test
    fun `autonomous executor enforces real status transitions offline retry and lifecycle notifications`() = runBlocking {
        installFakeWhatsApp()
        val connectivity = FakeAutoConnectivityObserver(
            ConnectivityStatus(isOnline = false, transport = NetworkTransport.NONE, label = "Offline")
        )
        var workEnqueuedId: String? = null
        var waSendMode = "SUCCESS"
        var accReady = true

        val aliMatch = ContactMatch(
            displayName = "Ali",
            phoneNumber = "03001234567",
            normalizedDigits = "03001234567",
            whatsappDigits = "923001234567"
        )

        val executor = AutonomousTaskExecutor(
            context = context,
            scheduledTaskDao = db.scheduledTaskDao(),
            logDao = db.taskExecutionLogDao(),
            connectivityObserver = connectivity,
            contactLookup = { _, q ->
                if (q.equals("Ali", ignoreCase = true)) ContactLookupResult.Found(aliMatch)
                else ContactLookupResult.NotFound(q)
            },
            accessibilityReadyProvider = { accReady },
            whatsappAutomator = { name, msg, _ ->
                when (waSendMode) {
                    "SUCCESS" -> WhatsAppAutomationResult.Sent("Sent to $name: $msg")
                    "LOCKED" -> WhatsAppAutomationResult.LockedOrBlocked("WhatsApp requires fingerprint unlock.")
                    else -> WhatsAppAutomationResult.Failed("Send button failed.")
                }
            },
            foregroundServiceStarter = { _, _, _ -> },
            foregroundServiceStopper = { _ -> },
            enqueueWorkRequest = { _, taskId -> workEnqueuedId = taskId }
        )

        val parsed = AutonomousTaskParser.parse("WhatsApp kholo aur Ali ko message bhejo: Main 10 minute mein aa raha hoon.")!!

        // 1. Offline -> must queue PENDING, enqueue WorkManager retry, and NOT mark COMPLETED
        val offlineRes = executor.executeParsedTask(parsed)
        assertEquals(AutonomousExecutionStatus.PENDING, offlineRes.status)
        assertEquals(offlineRes.taskId, workEnqueuedId)
        val storedPending = db.scheduledTaskDao().getById(offlineRes.taskId)!!
        assertEquals("PENDING", storedPending.status)
        assertEquals(AutonomousTaskExecutor.WAITING_FOR_INTERNET_MARKER, storedPending.errorMessage)

        // 2. Restore connectivity -> retry executes -> RUNNING -> COMPLETED + notifications posted
        connectivity.setOnline(true)
        executor.retryWaitingInternetTasks()
        val storedCompleted = db.scheduledTaskDao().getById(offlineRes.taskId)!!
        assertEquals("COMPLETED", storedCompleted.status)

        val logs = db.taskExecutionLogDao().observeRecent().first()
        assertTrue(logs.any { it.taskId == offlineRes.taskId && it.status == "PENDING" })
        assertTrue(logs.any { it.taskId == offlineRes.taskId && it.status == "RUNNING" })
        assertTrue(logs.any { it.taskId == offlineRes.taskId && it.status == "COMPLETED" })

        val nm = Shadows.shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
        assertTrue(nm.allNotifications.isNotEmpty())

        // 3. When Accessibility is OFF -> never falsely marks COMPLETED; marks NEEDS_USER_TAP
        accReady = false
        val manualRes = executor.executeParsedTask(parsed)
        assertEquals(AutonomousExecutionStatus.NEEDS_USER_TAP, manualRes.status)
        assertEquals("NEEDS_USER_TAP", db.scheduledTaskDao().getById(manualRes.taskId)?.status)

        // 4. When send fails -> marks FAILED cleanly
        accReady = true
        waSendMode = "FAIL"
        val failRes = executor.executeParsedTask(parsed)
        assertEquals(AutonomousExecutionStatus.FAILED, failRes.status)
        assertEquals("FAILED", db.scheduledTaskDao().getById(failRes.taskId)?.status)

        // 5. Real file cache cleanup
        val tempFile = File(context.cacheDir, "dummy_temp_cache.tmp").apply { writeBytes(ByteArray(2048)) }
        assertTrue(tempFile.exists())
        val cleanRes = executor.executeParsedTask(AutonomousTaskParser.parse("Clean app cache")!!)
        assertEquals(AutonomousExecutionStatus.COMPLETED, cleanRes.status)
        assertFalse(tempFile.exists())
    }

    @Test
    fun `online and offline personality prompts enforce anti-echo engaging tone and multilingual rules`() {
        val detectedUrdu = LanguageDetector.detectLanguage("آپ کیسے ہیں؟")
        val onlineSys = GeminiAiService().buildSystemInstruction("auto", detectedUrdu)
        val onlineText = onlineSys.parts.filterIsInstance<TextPart>().joinToString("\n") { it.text }
        assertTrue(onlineText.contains("ANTI-ECHO RULE"))
        assertTrue(onlineText.contains("ADAPTIVE LENGTH"))
        assertTrue(onlineText.contains("INTENT FIRST"))
        assertTrue(onlineText.contains("اردو"))
        assertTrue(onlineText.contains("Devanagari"))

        val offlineSys = LiteRtLmEngine.buildOfflineSystemInstruction("auto", detectedUrdu, "", emptyList(), isVoiceMode = false)
        assertTrue(offlineSys.contains("ANTI-ECHO RULE"))
        assertTrue(offlineSys.contains("practical"))
        assertTrue(offlineSys.contains("اردو"))
        assertTrue(offlineSys.contains("Devanagari"))
    }

    @Test
    fun `parses universal YouTube Chrome download WiFi weekly custom-date and social scheduled commands`() {
        // Immediate universal commands
        val ytPlaylist = AutonomousTaskParser.parse("YouTube kholo aur meri playlist chalao")
        assertNotNull(ytPlaylist)
        assertEquals(AutonomousTaskActionType.OPEN_URL, ytPlaylist!!.actionType)
        assertTrue(ytPlaylist.url.contains("youtube.com"))

        val chromeSearch = AutonomousTaskParser.parse("Chrome kholo aur Kotlin coroutines search karo")
        assertNotNull(chromeSearch)
        assertEquals(AutonomousTaskActionType.OPEN_URL, chromeSearch!!.actionType)
        assertTrue(chromeSearch.url.contains("Kotlin%20coroutines"))

        val directDownload = AutonomousTaskParser.parse("Download https://example.com/manual.pdf")
        assertNotNull(directDownload)
        assertEquals(AutonomousTaskActionType.DOWNLOAD_FILE, directDownload!!.actionType)
        assertEquals("https://example.com/manual.pdf", directDownload.url)

        val immediateSocial = AutonomousTaskParser.parse("Instagram par photo publish karo: Sunset view")
        assertNotNull(immediateSocial)
        assertEquals(AutonomousTaskActionType.SOCIAL_POST, immediateSocial!!.actionType)
        assertEquals(SocialPlatform.INSTAGRAM, immediateSocial.socialPlatform)
        assertEquals("image/*", immediateSocial.mediaMimeType)

        // Multi-step compound decomposition
        val steps = AiTaskBrain.decomposeCompoundCommand("Clean app cache then open Downloads")
        assertEquals(2, steps.size)
        assertEquals(AutonomousTaskActionType.MANAGE_FILES, steps[0].actionType)
        assertTrue(steps[0].cleanTempCache)
        assertEquals(AutonomousTaskActionType.MANAGE_FILES, steps[1].actionType)
        assertFalse(steps[1].cleanTempCache)

        // Actionable scheduled vs Reminder separation
        val callAt5 = TaskScheduleParser.parse("Call Ali at 5 PM")
        assertNotNull(callAt5)
        assertEquals(ScheduledActionType.CALL_CONTACT, callAt5!!.actionType)

        val remindCall = TaskScheduleParser.parse("Remind me to call Ali at 5 PM")
        assertNotNull(remindCall)
        assertEquals(ScheduledActionType.REMINDER, remindCall!!.actionType)

        // Weekly schedule
        val weeklyClean = TaskScheduleParser.parse("Every Monday at 9 AM clean app cache")
        assertNotNull(weeklyClean)
        assertEquals(ScheduledActionType.MANAGE_FILES, weeklyClean!!.actionType)
        assertEquals(TaskScheduleParser.INTERVAL_WEEK, weeklyClean.repeatIntervalMillis)

        // Custom date schedule
        val customDate = TaskScheduleParser.parse("2026-12-20 at 6 PM open WhatsApp")
        assertNotNull(customDate)
        assertEquals(ScheduledActionType.OPEN_APP, customDate!!.actionType)

        // Scheduled Urdu Wi-Fi & Download & Social commands
        val wifiNight = TaskScheduleParser.parse("Raat 10 baje Wi-Fi band kar dena")
        assertNotNull(wifiNight)
        assertEquals(ScheduledActionType.OPEN_SETTINGS, wifiNight!!.actionType)

        val dlTomorrow = TaskScheduleParser.parse("Kal subah mujhe ye file download karke dena")
        assertNotNull(dlTomorrow)
        assertEquals(ScheduledActionType.DOWNLOAD_FILE, dlTomorrow!!.actionType)

        val tiktokSched = TaskScheduleParser.parse("TikTok par meri video shaam 7 baje upload karna")
        assertNotNull(tiktokSched)
        assertEquals(ScheduledActionType.SOCIAL_POST, tiktokSched!!.actionType)

        val instaSched = TaskScheduleParser.parse("Instagram par kal subah post publish karna")
        assertNotNull(instaSched)
        assertEquals(ScheduledActionType.SOCIAL_POST, instaSched!!.actionType)

        val fbSched = TaskScheduleParser.parse("Facebook par 8 baje ye post share karna")
        assertNotNull(fbSched)
        assertEquals(ScheduledActionType.SOCIAL_POST, fbSched!!.actionType)
    }

    @Test
    fun `social media manager supports AWAITING_MEDIA chat workflows plus photo and video composer handoff`() = runBlocking {
        val scheduler = TaskSchedulerEngine(context, db)
        val manager = SocialMediaAutomationManager(context, db, scheduler)

        // 1. Create AWAITING_MEDIA task (simulating chat command without URI picked yet)
        val created = manager.createSocialTask(
            platform = SocialPlatform.INSTAGRAM,
            videoUriString = "",
            videoDisplayName = "",
            title = "Weekend Sunset",
            caption = "Golden hour!",
            description = "",
            scheduledAtMillis = null,
            mediaMimeType = "image/*"
        )
        assertEquals("AWAITING_MEDIA", created.status)

        // 2. Trying to launch before picking media fails safely
        val beforeMedia = manager.launchConfirmedComposer(created.id)
        assertTrue(beforeMedia.isFailure)

        // 3. Attach a photo URI -> becomes AWAITING_CONFIRMATION -> launches ACTION_SEND with image/*
        val photoUri = "content://media/external/images/media/42"
        val attached = manager.attachMediaToTask(created.id, photoUri, "sunset.jpg", "image/jpeg")
        assertEquals("AWAITING_CONFIRMATION", attached?.status)

        val launched = manager.launchConfirmedComposer(created.id)
        assertTrue(launched.isSuccess)
        val updated = db.socialPostTaskDao().getById(created.id)!!
        assertEquals("LAUNCHED", updated.status)
        assertTrue(launched.getOrNull()?.contains("photo", ignoreCase = true) == true)
    }
}

private class FakeAutoConnectivityObserver(
    initial: ConnectivityStatus
) : ConnectivityObserver {
    private val mutable = MutableStateFlow(initial)
    override val status: StateFlow<ConnectivityStatus> = mutable.asStateFlow()
    override fun refresh(): ConnectivityStatus = mutable.value
    fun setOnline(online: Boolean) {
        mutable.value = ConnectivityStatus(
            isOnline = online,
            transport = if (online) NetworkTransport.WIFI else NetworkTransport.NONE,
            label = if (online) "Online • Wi-Fi" else "Offline"
        )
    }
}
