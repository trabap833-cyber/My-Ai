package com.example

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.content.IntentCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.actions.AppCatalogResolver
import com.example.actions.AppInstallState
import com.example.actions.DeviceAction
import com.example.actions.DeviceActionHandler
import com.example.ai.AiBackendClient
import com.example.ai.GeminiAiService
import com.example.ai.local.LocalModelCatalog
import com.example.ai.local.DeviceHardwareEvaluator
import com.example.ai.local.DeviceHardwareProfile
import com.example.ai.local.DownloadStatus
import com.example.ai.local.LiteRtLmEngine
import com.example.ai.local.LocalEngineLifecycle
import com.example.ai.local.LocalEngineState
import com.example.ai.local.LocalInferenceClient
import com.example.ai.local.LocalLlmModelSpec
import com.example.ai.local.ModelDownloadForegroundService
import com.example.ai.local.ModelDownloadManager
import com.example.ai.local.ModelDownloadManagerRegistry
import com.example.ai.local.ModelVerificationStatus
import com.example.ai.local.ResumableDownloadEngine
import com.example.automation.ScheduledActionType
import com.example.automation.TaskRunOutcome
import com.example.automation.TaskScheduleParser
import com.example.automation.TaskSchedulerEngine
import com.example.connectivity.ConnectivityObserver
import com.example.connectivity.ConnectivityStatus
import com.example.connectivity.NetworkTransport
import com.example.data.AiEngineMode
import com.example.data.AiModelOption
import com.example.data.AttachmentKind
import com.example.data.ChatMessage
import com.example.data.ChatStore
import com.example.data.Conversation
import com.example.data.LanguageDetector
import com.example.data.LocalAppPreferences
import com.example.data.PendingAttachment
import com.example.data.PreferencesStore
import com.example.data.UserProfile
import com.example.data.local.MyAiDatabase
import com.example.media.AttachmentProcessor
import com.example.share.ApkShareHelper
import com.example.ui.ChatViewModel
import com.example.ui.UiState
import com.google.firebase.Timestamp
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.TextPart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadAndAutomationRobolectricTest {

    private lateinit var context: Context
    private lateinit var db: MyAiDatabase
    private var server: MockWebServer? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MyAiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        File(context.filesDir, "local_models").deleteRecursively()
        File(context.cacheDir, "apk_share").deleteRecursively()
    }

    @After
    fun tearDown() {
        server?.shutdown()
        db.close()
    }

    private fun buildTestLiteRtLmPayload(totalSize: Int, seedOffset: Int = 7): ByteArray {
        val bytes = ByteArray(totalSize) { idx -> ((idx * 31 + seedOffset) and 0xFF).toByte() }
        val magic = "LITERTLM".toByteArray(Charsets.US_ASCII)
        magic.copyInto(bytes, destinationOffset = 0)
        // Version header bytes
        bytes[8] = 1
        bytes[9] = 0
        bytes[10] = 0
        bytes[11] = 0
        return bytes
    }

    private fun writeValidTestApk(file: File, includeDex: Boolean = true, includeResources: Boolean = true) {
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write("<manifest package=\"com.example\"/>".toByteArray())
            zip.closeEntry()
            if (includeDex) {
                zip.putNextEntry(ZipEntry("classes.dex"))
                zip.write(byteArrayOf(0x64, 0x65, 0x78, 0x0A, 0x30, 0x33, 0x35, 0x00))
                zip.closeEntry()
            }
            if (includeResources) {
                zip.putNextEntry(ZipEntry("resources.arsc"))
                zip.write(ByteArray(32) { 0x02 })
                zip.closeEntry()
            }
        }
    }

    @Test
    fun `resumable download preserves partial bytes on pause and resumes via HTTP 206 Range with SHA-256 and inference check`() = runBlocking {
        val totalSize = 256 * 1024
        val payload = buildTestLiteRtLmPayload(totalSize)
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it) }
        val eTag = "\"myai-model-v1\""

        val requestCount = AtomicInteger(0)
        val recordedRanges = mutableListOf<String?>()
        val recordedIfRanges = mutableListOf<String?>()

        val mockServer = MockWebServer()
        mockServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestCount.incrementAndGet()
                val rangeHeader = request.getHeader("Range")
                val ifRangeHeader = request.getHeader("If-Range")
                recordedRanges.add(rangeHeader)
                recordedIfRanges.add(ifRangeHeader)

                if (rangeHeader == null) {
                    val buf = Buffer().write(payload)
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("Accept-Ranges", "bytes")
                        .addHeader("ETag", eTag)
                        .addHeader("Content-Length", payload.size.toString())
                        .throttleBody(32L * 1024L, 120L, TimeUnit.MILLISECONDS)
                        .setBody(buf)
                }

                val start = rangeHeader.removePrefix("bytes=").substringBefore("-").toInt()
                val slice = payload.copyOfRange(start, payload.size)
                val buf = Buffer().write(slice)
                return MockResponse()
                    .setResponseCode(206)
                    .addHeader("Accept-Ranges", "bytes")
                    .addHeader("ETag", eTag)
                    .addHeader("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                    .addHeader("Content-Length", slice.size.toString())
                    .setBody(buf)
            }
        }
        mockServer.start()
        server = mockServer

        val connectivity = TestDownloadConnectivityObserver(
            ConnectivityStatus(isOnline = true, transport = NetworkTransport.WIFI, label = "Wi-Fi")
        )
        val manager = ModelDownloadManager(
            context = context,
            database = db,
            connectivityObserver = connectivity,
            autoStartForegroundService = false,
            hardwareEvaluator = {
                DeviceHardwareProfile(
                    totalRamBytes = 8L * 1024L * 1024L * 1024L,
                    availableRamBytes = 4L * 1024L * 1024L * 1024L,
                    isLowMemory = false,
                    availableStorageBytes = 20L * 1024L * 1024L * 1024L,
                    cpuCores = 8,
                    supportedAbis = listOf("arm64-v8a"),
                    supportsArm64 = true,
                    supportsLiteRtNativeAbi = true,
                    supportsOpenClGpuHint = true,
                    recommendedLlmModelId = "qwen3-0.6b-int4",
                    compatibilitySummary = "OK"
                )
            }
        )
        manager.setWifiOnly(true)

        val spec = LocalLlmModelSpec(
            id = "test-resumable-model",
            name = "Test Resumable Model",
            fileName = "test-resumable.litertlm",
            downloadUrl = mockServer.url("/models/test.litertlm").toString(),
            expectedSizeBytes = totalSize.toLong(),
            minRamGb = 3.0,
            quantization = "INT4",
            description = "Unit test model",
            strongLanguages = listOf("English", "Urdu"),
            bestEffortLanguages = emptyList(),
            sha256 = expectedSha
        )

        val partFile = File(context.filesDir, "local_models/${spec.fileName}.part")
        manager.downloadLlmModel(spec, priority = 2)

        withTimeout(10_000L) {
            while (!partFile.exists() || partFile.length() < 64L * 1024L) {
                delay(25L)
            }
        }

        manager.pauseDownload(spec.id)

        val pausedState = withTimeout(5_000L) {
            while (manager.downloads.value[spec.id]?.status != DownloadStatus.PAUSED) {
                delay(25L)
            }
            manager.downloads.value[spec.id]!!
        }

        val savedBytes = partFile.length()
        assertTrue("Expected preserved partial file between 0 and $totalSize, got $savedBytes", savedBytes in 1L until totalSize.toLong())
        assertEquals(DownloadStatus.PAUSED, pausedState.status)

        // Now resume -> must send Range: bytes=<savedBytes>- & If-Range: eTag and complete SHA-256 check
        manager.resumeDownload(spec.id)

        val completedState = withTimeout(10_000L) {
            while (manager.downloads.value[spec.id]?.status != DownloadStatus.COMPLETED) {
                delay(25L)
            }
            manager.downloads.value[spec.id]!!
        }

        assertEquals(DownloadStatus.COMPLETED, completedState.status)
        assertTrue(requestCount.get() >= 2)
        assertEquals("bytes=$savedBytes-", recordedRanges.last())
        assertEquals(eTag, recordedIfRanges.last())

        val finalFile = File(context.filesDir, "local_models/${spec.fileName}")
        assertTrue(finalFile.exists())
        assertEquals(totalSize.toLong(), finalFile.length())
        assertEquals(expectedSha, ResumableDownloadEngine.computeSha256(finalFile))
        assertEquals("COMPLETED", db.downloadTaskDao().getById(spec.id)?.status)

        // Verify strict gate: before inference test runs, custom spec without hook is DOWNLOADED_UNTESTED
        val untestedInfo = manager.getInstalledLlmInfo(spec.id)
        assertNotNull(untestedInfo)
        assertEquals(ModelVerificationStatus.DOWNLOADED_UNTESTED, untestedInfo!!.verificationStatus)
        assertNull(manager.getInstalledLlmPath(spec.id))

        // Running verifyAndTestModel promotes it to VERIFIED_READY
        val testRes = manager.verifyAndTestModel(spec.id) { _, _ -> Result.success("Verified (CPU): \"OK\"") }
        assertTrue(testRes.isSuccess)
        val verifiedInfo = manager.getInstalledLlmInfo(spec.id)
        assertEquals(ModelVerificationStatus.VERIFIED_READY, verifiedInfo!!.verificationStatus)
        assertTrue(verifiedInfo.isVerifiedAndSelectable)
        assertEquals(finalFile.absolutePath, manager.getInstalledLlmPath(spec.id))
    }

    @Test
    fun `network loss moves active download to WAITING_FOR_INTERNET and auto-resumes when WiFi returns`() = runBlocking {
        val totalSize = 192 * 1024
        val payload = buildTestLiteRtLmPayload(totalSize, seedOffset = 19)
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it) }

        val mockServer = MockWebServer()
        mockServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rangeHeader = request.getHeader("Range")
                if (rangeHeader == null) {
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("Accept-Ranges", "bytes")
                        .addHeader("ETag", "\"net-drop-etag\"")
                        .addHeader("Content-Length", payload.size.toString())
                        .throttleBody(16L * 1024L, 120L, TimeUnit.MILLISECONDS)
                        .setBody(Buffer().write(payload))
                }
                val start = rangeHeader.removePrefix("bytes=").substringBefore("-").toInt()
                val slice = payload.copyOfRange(start, payload.size)
                return MockResponse()
                    .setResponseCode(206)
                    .addHeader("Accept-Ranges", "bytes")
                    .addHeader("ETag", "\"net-drop-etag\"")
                    .addHeader("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                    .addHeader("Content-Length", slice.size.toString())
                    .setBody(Buffer().write(slice))
            }
        }
        mockServer.start()
        server = mockServer

        val connectivity = TestDownloadConnectivityObserver(
            ConnectivityStatus(isOnline = true, transport = NetworkTransport.WIFI, label = "Wi-Fi")
        )
        val manager = ModelDownloadManager(
            context = context,
            database = db,
            connectivityObserver = connectivity,
            autoStartForegroundService = false,
            hardwareEvaluator = {
                DeviceHardwareProfile(
                    totalRamBytes = 8L * 1024L * 1024L * 1024L,
                    availableRamBytes = 4L * 1024L * 1024L * 1024L,
                    isLowMemory = false,
                    availableStorageBytes = 20L * 1024L * 1024L * 1024L,
                    cpuCores = 8,
                    supportedAbis = listOf("arm64-v8a"),
                    supportsArm64 = true,
                    supportsLiteRtNativeAbi = true,
                    supportsOpenClGpuHint = true,
                    recommendedLlmModelId = "qwen3-0.6b-int4",
                    compatibilitySummary = "OK"
                )
            },
            onLlmReadyHook = { _, _ -> }
        )
        manager.setWifiOnly(true)

        val spec = LocalLlmModelSpec(
            id = "test-net-recovery-model",
            name = "Network Recovery Model",
            fileName = "test-net-recovery.litertlm",
            downloadUrl = mockServer.url("/models/recover.litertlm").toString(),
            expectedSizeBytes = totalSize.toLong(),
            minRamGb = 3.0,
            quantization = "INT4",
            description = "Recovery test",
            strongLanguages = listOf("English"),
            bestEffortLanguages = emptyList(),
            sha256 = expectedSha
        )

        val partFile = File(context.filesDir, "local_models/${spec.fileName}.part")
        manager.downloadLlmModel(spec)

        withTimeout(10_000L) {
            while (!partFile.exists() || partFile.length() < 32L * 1024L) {
                delay(25L)
            }
        }

        // Switch to Cellular while Wi-Fi Only = true -> must pause cleanly into WAITING_FOR_INTERNET
        connectivity.setStatus(
            ConnectivityStatus(isOnline = true, transport = NetworkTransport.CELLULAR, label = "Mobile Data")
        )

        withTimeout(5_000L) {
            while (manager.downloads.value[spec.id]?.status != DownloadStatus.WAITING_FOR_INTERNET) {
                delay(25L)
            }
        }
        val preservedOnDrop = partFile.length()
        assertTrue(preservedOnDrop in 1L until totalSize.toLong())

        // Restore Wi-Fi -> manager must automatically resume from exact byte offset and complete!
        connectivity.setStatus(
            ConnectivityStatus(isOnline = true, transport = NetworkTransport.WIFI, label = "Wi-Fi Restored")
        )

        withTimeout(10_000L) {
            while (manager.downloads.value[spec.id]?.status != DownloadStatus.COMPLETED) {
                val st = manager.downloads.value[spec.id]
                if (st?.status == DownloadStatus.FAILED) {
                    throw AssertionError("Network recovery download unexpectedly failed: ${st.message}")
                }
                delay(25L)
            }
        }
        val finalFile = File(context.filesDir, "local_models/${spec.fileName}")
        assertTrue(finalFile.exists())
        assertEquals(expectedSha, ResumableDownloadEngine.computeSha256(finalFile))
        assertEquals(ModelVerificationStatus.VERIFIED_READY, manager.getInstalledLlmInfo(spec.id)?.verificationStatus)
    }

    @Test
    fun `html error payload corrupt header runtime failure and insufficient storage are strictly blocked`() = runBlocking {
        // 1. HTML error page returned instead of binary model
        val htmlServer = MockWebServer()
        htmlServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<!DOCTYPE html><html><body>Error 404 Not Found</body></html>")
        )
        htmlServer.start()
        server = htmlServer

        val connectivity = TestDownloadConnectivityObserver(
            ConnectivityStatus(isOnline = true, transport = NetworkTransport.WIFI, label = "Wi-Fi")
        )
        val manager = ModelDownloadManager(
            context = context,
            database = db,
            connectivityObserver = connectivity,
            autoStartForegroundService = false,
            hardwareEvaluator = {
                DeviceHardwareProfile(
                    totalRamBytes = 8L * 1024L * 1024L * 1024L,
                    availableRamBytes = 4L * 1024L * 1024L * 1024L,
                    isLowMemory = false,
                    availableStorageBytes = 20L * 1024L * 1024L * 1024L,
                    cpuCores = 8,
                    supportedAbis = listOf("arm64-v8a"),
                    supportsArm64 = true,
                    supportsLiteRtNativeAbi = true,
                    supportsOpenClGpuHint = true,
                    recommendedLlmModelId = "qwen3-0.6b-int4",
                    compatibilitySummary = "OK"
                )
            }
        )

        val badHtmlSpec = LocalLlmModelSpec(
            id = "bad-html-model",
            name = "Bad HTML Model",
            fileName = "bad_html.litertlm",
            downloadUrl = htmlServer.url("/bad").toString(),
            expectedSizeBytes = 2048L,
            minRamGb = 3.0,
            quantization = "INT4",
            description = "HTML test",
            strongLanguages = listOf("English"),
            bestEffortLanguages = emptyList()
        )
        manager.downloadLlmModel(badHtmlSpec)

        val htmlFail = try {
            withTimeout(15_000L) {
                while (manager.downloads.value[badHtmlSpec.id]?.status != DownloadStatus.FAILED) {
                    delay(25L)
                }
                manager.downloads.value[badHtmlSpec.id]!!
            }
        } catch (t: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("htmlFail timed out; last state=${manager.downloads.value[badHtmlSpec.id]}, hw=${DeviceHardwareEvaluator.evaluate(context)}", t)
        }
        assertTrue(htmlFail.message?.contains("HTML", ignoreCase = true) == true)
        assertNull(manager.getInstalledLlmPath(badHtmlSpec.id))

        // 2. Insufficient storage fails before network download even starts
        val lowSpaceManager = ModelDownloadManager(
            context = context,
            database = db,
            connectivityObserver = connectivity,
            autoStartForegroundService = false,
            storageChecker = { _, _ -> "Not enough free storage space for model download." }
        )
        val spaceSpec = badHtmlSpec.copy(id = "low-space-model", fileName = "low_space.litertlm")
        lowSpaceManager.downloadLlmModel(spaceSpec)
        val spaceFail = withTimeout(5_000L) {
            while (lowSpaceManager.downloads.value[spaceSpec.id]?.status != DownloadStatus.FAILED) {
                delay(25L)
            }
            lowSpaceManager.downloads.value[spaceSpec.id]!!
        }
        assertTrue(spaceFail.message?.contains("storage", ignoreCase = true) == true)

        // 3. Corrupted file already on disk is flagged CORRUPTED & blocked by getInstalledLlmPath
        val modelsDir = File(context.filesDir, "local_models").apply { mkdirs() }
        val corruptCurated = File(modelsDir, "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm")
        corruptCurated.writeText("<html>not a litertlm binary</html>")
        manager.refreshInstalledInventory()
        val corruptInfo = manager.getInstalledLlmInfo("qwen3-0.6b-int4")
        assertNotNull(corruptInfo)
        assertEquals(ModelVerificationStatus.CORRUPTED, corruptInfo!!.verificationStatus)
        assertFalse(corruptInfo.isVerifiedAndSelectable)
        assertNull(manager.getInstalledLlmPath("qwen3-0.6b-int4"))
        corruptCurated.delete()

        // 4. Hardware ABI incompatibility guard blocks 32-bit-only devices cleanly
        val arm32Compat = DeviceHardwareEvaluator.evaluateModelCompatibility(
            badHtmlSpec,
            DeviceHardwareProfile(
                totalRamBytes = 4L * 1024L * 1024L * 1024L,
                availableRamBytes = 2L * 1024L * 1024L * 1024L,
                isLowMemory = false,
                availableStorageBytes = 10L * 1024L * 1024L * 1024L,
                cpuCores = 4,
                supportedAbis = listOf("armeabi-v7a"),
                supportsArm64 = false,
                supportsLiteRtNativeAbi = false,
                supportsOpenClGpuHint = false,
                recommendedLlmModelId = "qwen3-0.6b-int4",
                compatibilitySummary = "32-bit"
            )
        )
        assertFalse(arm32Compat.isCompatible)
        assertTrue(arm32Compat.blockingReason?.contains("64-bit") == true)
    }

    @Test
    fun `app catalog distinguishes installed disabled and missing apps and enforces strict Urdu rules`() {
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
        @Suppress("DEPRECATION")
        shadowPm.addResolveInfoForIntent(
            waLaunch,
            android.content.pm.ResolveInfo().apply {
                activityInfo = android.content.pm.ActivityInfo().apply {
                    packageName = "com.whatsapp"
                    name = "com.whatsapp.Main"
                }
            }
        )

        val ttPkg = PackageInfo().apply {
            packageName = "com.zhiliaoapp.musically"
            applicationInfo = ApplicationInfo().apply {
                packageName = "com.zhiliaoapp.musically"
                name = "TikTok"
                enabled = false
            }
        }
        shadowPm.installPackage(ttPkg)

        val resolvedWa = AppCatalogResolver.resolveApp(context, "واٹس ایپ")
        assertEquals(AppInstallState.INSTALLED, resolvedWa.installState)
        assertEquals("com.whatsapp", resolvedWa.packageName)

        val resolvedTt = AppCatalogResolver.resolveApp(context, "TikTok")
        assertEquals(AppInstallState.DISABLED, resolvedTt.installState)
        assertEquals("com.zhiliaoapp.musically", resolvedTt.packageName)

        val resolvedSnap = AppCatalogResolver.resolveApp(context, "Snapchat")
        assertEquals(AppInstallState.NOT_INSTALLED, resolvedSnap.installState)

        val detectedUrdu = LanguageDetector.detectLanguage("WhatsApp کھولو۔")
        assertEquals("ur", detectedUrdu.code)
        val parsedAction = DeviceActionHandler.extractDeviceActionFromPrompt("WhatsApp کھولو۔")
        assertTrue(parsedAction is DeviceAction.OpenApp)
        assertEquals("WhatsApp", (parsedAction as DeviceAction.OpenApp).appQuery)

        val proposal = DeviceActionHandler.buildProposal(context, parsedAction)
        val urduReply = DeviceActionHandler.formatProposalReply(proposal, "ur")
        assertTrue("Expected Urdu script confirmation", Regex("[\\u0600-\\u06FF]").containsMatchIn(urduReply))
        assertFalse("Must never output Hindi Devanagari", Regex("[\\u0900-\\u097F]").containsMatchIn(urduReply))

        val onlineSys = GeminiAiService().buildSystemInstruction("ur", detectedUrdu)
        val onlineText = onlineSys.parts.filterIsInstance<TextPart>().joinToString("\n") { it.text }
        assertTrue(onlineText.contains("اردو"))
        assertTrue(onlineText.contains("Devanagari"))

        val offlineSys = LiteRtLmEngine.buildOfflineSystemInstruction("ur", detectedUrdu, "", emptyList(), isVoiceMode = false)
        assertTrue(offlineSys.contains("اردو"))
        assertTrue(offlineSys.contains("Devanagari"))
    }

    @Test
    fun `task schedule parser and persistent Room scheduler manage lifecycle in English and Urdu`() = runBlocking {
        val now = 1_700_000_000_000L

        val waDelay = TaskScheduleParser.parse("Open WhatsApp after one minute", now)
        assertNotNull(waDelay)
        assertEquals(ScheduledActionType.OPEN_APP, waDelay!!.actionType)
        assertEquals("WhatsApp", waDelay.targetQuery)
        assertEquals(now + 60_000L, waDelay.triggerAtMillis)

        val ttDelay = TaskScheduleParser.parse("Open TikTok after ten minutes", now)
        assertNotNull(ttDelay)
        assertEquals("TikTok", ttDelay!!.targetQuery)
        assertEquals(now + 600_000L, ttDelay.triggerAtMillis)

        val ytDaily = TaskScheduleParser.parse("Open YouTube every day at 8 PM", now)
        assertNotNull(ytDaily)
        assertEquals("YouTube", ytDaily!!.targetQuery)
        assertEquals(AlarmManager.INTERVAL_DAY, ytDaily.repeatIntervalMillis)

        val tomorrowRem = TaskScheduleParser.parse("Remind me tomorrow at 9 AM to drink water", now)
        assertNotNull(tomorrowRem)
        assertEquals(ScheduledActionType.REMINDER, tomorrowRem!!.actionType)
        assertTrue(tomorrowRem.targetQuery.contains("drink water", ignoreCase = true))

        val urduSchedule = TaskScheduleParser.parse("10 منٹ بعد TikTok کھولو", now)
        assertNotNull(urduSchedule)
        assertTrue(urduSchedule!!.isUrdu)
        assertEquals("TikTok", urduSchedule.targetQuery)
        assertEquals(now + 600_000L, urduSchedule.triggerAtMillis)

        val engine = TaskSchedulerEngine(context, db)
        val created = engine.scheduleReminder("Check exam notes", System.currentTimeMillis() + 60_000L)
        assertEquals("PENDING", created.status)

        engine.pauseTask(created.id)
        assertEquals("PAUSED", db.scheduledTaskDao().getById(created.id)?.status)
        assertEquals(TaskRunOutcome.SKIPPED, engine.runTaskById(created.id))

        engine.resumeTask(created.id)
        assertEquals("PENDING", db.scheduledTaskDao().getById(created.id)?.status)

        engine.updateTask(created.id, newTitle = "Updated Study Reminder", newRepeatDaily = true)
        val edited = db.scheduledTaskDao().getById(created.id)!!
        assertEquals("Updated Study Reminder", edited.title)
        assertEquals(AlarmManager.INTERVAL_DAY, edited.repeatIntervalMillis)

        val runResult = engine.runTaskById(created.id, fromUserTap = true)
        assertEquals(TaskRunOutcome.COMPLETED, runResult)
        val logs = engine.executionLogs.first()
        assertTrue(logs.any { it.taskId == created.id && it.status == "COMPLETED" })

        engine.cancelTask(created.id)
        assertEquals("CANCELLED", db.scheduledTaskDao().getById(created.id)?.status)
    }

    @Test
    fun `apk share helper verifies real zip integrity supports split APKs and rejects corrupted archives`() {
        val baseApk = File(context.cacheDir, "test_base_app.apk").also { writeValidTestApk(it) }
        val splitConfig = File(context.cacheDir, "split_config.arm64_v8a.apk").also {
            writeValidTestApk(it, includeDex = false, includeResources = true)
        }
        val corruptApk = File(context.cacheDir, "corrupt.apk").apply {
            writeText("NOT_A_VALID_ZIP_ARCHIVE")
        }

        val originalSourceDir = context.applicationInfo.sourceDir
        val originalSplits = context.applicationInfo.splitSourceDirs
        try {
            // 1. Universal single APK verified and shared via ACTION_SEND + ClipData
            context.applicationInfo.sourceDir = baseApk.absolutePath
            context.applicationInfo.splitSourceDirs = null
            val info = ApkShareHelper.inspectAndPrepareShareApk(context)
            assertNotNull(info.apkFile)
            assertTrue(info.zipVerified)
            assertFalse(info.isSplitApk)
            assertEquals(1, info.exportedFiles.size)
            assertTrue(info.apkFile!!.exists())
            assertEquals(baseApk.length(), info.sizeBytes)

            val chooserIntent = ApkShareHelper.buildShareApkIntent(context).getOrThrow()
            assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
            val innerSend = IntentCompat.getParcelableExtra(chooserIntent, Intent.EXTRA_INTENT, Intent::class.java)!!
            assertEquals(Intent.ACTION_SEND, innerSend.action)
            assertEquals("application/vnd.android.package-archive", innerSend.type)
            val streamUri = IntentCompat.getParcelableExtra(innerSend, Intent.EXTRA_STREAM, android.net.Uri::class.java)
            assertNotNull(streamUri)
            assertEquals("content", streamUri!!.scheme)
            assertNotNull(innerSend.clipData)
            assertTrue((innerSend.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

            // 2. Split APK exports BOTH base + split APKs via ACTION_SEND_MULTIPLE
            context.applicationInfo.splitSourceDirs = arrayOf(splitConfig.absolutePath)
            val splitInfo = ApkShareHelper.inspectAndPrepareShareApk(context)
            assertTrue(splitInfo.zipVerified)
            assertTrue(splitInfo.isSplitApk)
            assertEquals(1, splitInfo.splitCount)
            assertEquals(2, splitInfo.exportedFiles.size)

            val splitChooser = ApkShareHelper.buildShareApkIntent(context).getOrThrow()
            val innerMulti = IntentCompat.getParcelableExtra(splitChooser, Intent.EXTRA_INTENT, Intent::class.java)!!
            assertEquals(Intent.ACTION_SEND_MULTIPLE, innerMulti.action)
            val multiUris = IntentCompat.getParcelableArrayListExtra(innerMulti, Intent.EXTRA_STREAM, android.net.Uri::class.java)
            assertEquals(2, multiUris?.size)
            assertEquals(2, innerMulti.clipData?.itemCount)

            // 3. Corrupt source archive is rejected safely
            context.applicationInfo.sourceDir = corruptApk.absolutePath
            context.applicationInfo.splitSourceDirs = null
            val corruptInfo = ApkShareHelper.inspectAndPrepareShareApk(context)
            assertNull(corruptInfo.apkFile)
            assertFalse(corruptInfo.zipVerified)
            assertTrue(ApkShareHelper.buildShareApkIntent(context).isFailure)
        } finally {
            context.applicationInfo.sourceDir = originalSourceDir
            context.applicationInfo.splitSourceDirs = originalSplits
            baseApk.delete()
            splitConfig.delete()
            corruptApk.delete()
        }
    }

    @Test
    fun `resumable engine supports 302 X-Linked metadata, preserves partial bytes if resumed body is HTML, and bounds 412 retries`() = runBlocking {
        val totalSize = 8192
        val payload = buildTestLiteRtLmPayload(totalSize, seedOffset = 41)
        val redirectServer = MockWebServer()
        redirectServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.path == "/resolve/model.litertlm") {
                    MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "/cdn/model.litertlm")
                        .addHeader("X-Linked-ETag", "\"hf-linked-etag\"")
                        .addHeader("X-Linked-Size", totalSize.toString())
                } else {
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Accept-Ranges", "bytes")
                        .setBody(Buffer().write(payload))
                }
            }
        }
        redirectServer.start()
        server = redirectServer

        val engine = ResumableDownloadEngine()
        val net = ConnectivityStatus(isOnline = true, transport = NetworkTransport.WIFI, label = "Wi-Fi")

        // 1. 302 redirect carrying X-Linked-ETag / X-Linked-Size
        val dest1 = File(context.cacheDir, "redirect_test.litertlm.part").apply { delete() }
        val result1 = engine.downloadWithResume(
            url = redirectServer.url("/resolve/model.litertlm").toString(),
            partFile = dest1,
            expectedBytes = 0L,
            savedETag = null,
            savedLastModified = null,
            wifiOnly = true,
            networkProvider = { net },
            controlSignalProvider = { null },
            onProgress = { _, _, _, _, _, _, _, _, _ -> }
        )
        assertEquals(totalSize.toLong(), result1.bytesDownloaded)
        assertEquals("\"hf-linked-etag\"", result1.eTag)
        dest1.delete()

        // 2. Resumed connection returning HTML error page throws IOException and PRESERVES prior partial bytes
        val htmlResumeServer = MockWebServer()
        repeat(6) {
            htmlResumeServer.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .addHeader("Content-Range", "bytes 1024-1080/8192")
                    .addHeader("ETag", "\"etag-html\"")
                    .setBody("<!DOCTYPE html><html><body>Rate limited</body></html>")
            )
        }
        htmlResumeServer.start()

        val partialFile = File(context.cacheDir, "preserve_on_html.litertlm.part")
        val initialBytes = payload.copyOfRange(0, 1024)
        partialFile.writeBytes(initialBytes)

        var htmlResumeException: Throwable? = null
        try {
            engine.downloadWithResume(
                url = htmlResumeServer.url("/model").toString(),
                partFile = partialFile,
                expectedBytes = totalSize.toLong(),
                savedETag = "\"etag-html\"",
                savedLastModified = null,
                wifiOnly = true,
                networkProvider = { net },
                controlSignalProvider = { null },
                onProgress = { _, _, _, _, _, _, _, _, _ -> }
            )
        } catch (t: Throwable) {
            htmlResumeException = t
        } finally {
            htmlResumeServer.shutdown()
        }
        assertTrue(htmlResumeException is IOException)
        assertTrue(partialFile.exists())
        assertEquals(1024L, partialFile.length())
        assertTrue(partialFile.readBytes().contentEquals(initialBytes))
        partialFile.delete()

        // 3. Repeated HTTP 412 Precondition Failed terminates after bounded resets instead of hanging
        val loop412Server = MockWebServer()
        repeat(5) {
            loop412Server.enqueue(MockResponse().setResponseCode(412))
        }
        loop412Server.start()
        val file412 = File(context.cacheDir, "bounded_412.litertlm.part")
        file412.writeBytes(initialBytes)
        var err412: Throwable? = null
        try {
            engine.downloadWithResume(
                url = loop412Server.url("/model412").toString(),
                partFile = file412,
                expectedBytes = totalSize.toLong(),
                savedETag = "\"stale-etag\"",
                savedLastModified = null,
                wifiOnly = true,
                networkProvider = { net },
                controlSignalProvider = { null },
                onProgress = { _, _, _, _, _, _, _, _, _ -> }
            )
        } catch (t: Throwable) {
            err412 = t
        } finally {
            loop412Server.shutdown()
            file412.delete()
        }
        assertTrue(err412 is IllegalStateException)
        assertTrue(err412?.message?.contains("412") == true)
    }

    @Test
    fun `ModelDownloadManagerRegistry shares single instance and ForegroundService handles actions and onTimeout safely`(): Unit = runBlocking {
        val connectivity = TestDownloadConnectivityObserver(
            ConnectivityStatus(isOnline = true, transport = NetworkTransport.WIFI, label = "Wi-Fi")
        )
        val manager = ModelDownloadManager(
            context = context,
            database = db,
            connectivityObserver = connectivity,
            autoStartForegroundService = false,
            hardwareEvaluator = {
                DeviceHardwareProfile(
                    totalRamBytes = 8L * 1024L * 1024L * 1024L,
                    availableRamBytes = 4L * 1024L * 1024L * 1024L,
                    isLowMemory = false,
                    availableStorageBytes = 20L * 1024L * 1024L * 1024L,
                    cpuCores = 8,
                    supportedAbis = listOf("arm64-v8a"),
                    supportsArm64 = true,
                    supportsLiteRtNativeAbi = true,
                    supportsOpenClGpuHint = true,
                    recommendedLlmModelId = "qwen3-0.6b-int4",
                    compatibilitySummary = "OK"
                )
            }
        )

        var hookCalledForModelId: String? = null
        val registryManager = ModelDownloadManagerRegistry.getOrCreate(
            context = context,
            database = db,
            connectivityObserver = connectivity,
            onLlmReadyHook = { spec, _ -> hookCalledForModelId = spec.id }
        )
        assertSame(manager, registryManager)

        // Import a valid custom .litertlm file -> dynamically attached hook must run on the shared instance!
        val srcModel = File(context.cacheDir, "registry_test_model.litertlm")
        srcModel.writeBytes(buildTestLiteRtLmPayload(4096, seedOffset = 9))
        val importedSpec = registryManager.importLocalLlmUri(android.net.Uri.fromFile(srcModel)).getOrThrow()
        assertEquals(importedSpec.id, hookCalledForModelId)
        assertEquals(
            ModelVerificationStatus.VERIFIED_READY,
            registryManager.getInstalledLlmInfo(importedSpec.id)?.verificationStatus
        )
        srcModel.delete()

        // Verify ModelDownloadForegroundService lifecycle + onStartCommand + Android 15+ onTimeout
        val controller = Robolectric.buildService(ModelDownloadForegroundService::class.java).create()
        val service = controller.get()
        service.onStartCommand(
            Intent(context, ModelDownloadForegroundService::class.java).apply {
                action = ModelDownloadForegroundService.ACTION_START_MONITOR
            },
            0,
            1
        )
        service.onTimeout(1, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        controller.destroy()
    }

    @Test
    fun `ChatViewModel routes offline chat to verified local model and blocks untested model`(): Unit = runBlocking {
        val connectivity = TestDownloadConnectivityObserver(
            ConnectivityStatus(isOnline = false, transport = NetworkTransport.NONE, label = "Offline")
        )
        val manager = ModelDownloadManager(
            context = context,
            database = db,
            connectivityObserver = connectivity,
            autoStartForegroundService = false,
            hardwareEvaluator = {
                DeviceHardwareProfile(
                    totalRamBytes = 8L * 1024L * 1024L * 1024L,
                    availableRamBytes = 4L * 1024L * 1024L * 1024L,
                    isLowMemory = false,
                    availableStorageBytes = 20L * 1024L * 1024L * 1024L,
                    cpuCores = 8,
                    supportedAbis = listOf("arm64-v8a"),
                    supportsArm64 = true,
                    supportsLiteRtNativeAbi = true,
                    supportsOpenClGpuHint = true,
                    recommendedLlmModelId = "qwen3-0.6b-int4",
                    compatibilitySummary = "OK"
                )
            }
        )

        // Import valid .litertlm WITHOUT ready hook first -> DOWNLOADED_UNTESTED
        val customModelFile = File(context.cacheDir, "offline_routing_test.litertlm")
        customModelFile.writeBytes(buildTestLiteRtLmPayload(4096, seedOffset = 13))
        val customSpec = manager.importLocalLlmUri(android.net.Uri.fromFile(customModelFile)).getOrThrow()
        customModelFile.delete()
        assertEquals(
            ModelVerificationStatus.DOWNLOADED_UNTESTED,
            manager.getInstalledLlmInfo(customSpec.id)?.verificationStatus
        )

        val prefs = RobolectricFakePreferencesStore()
        prefs.updatePreferences(
            engineMode = AiEngineMode.OFFLINE_ONLY.name,
            selectedLocalModelId = customSpec.id
        )
        val chatStore = RobolectricFakeChatStore()
        val fakeClient = object : LocalInferenceClient {
            private val st = MutableStateFlow(LocalEngineState(lifecycle = LocalEngineLifecycle.READY))
            override val state: StateFlow<LocalEngineState> = st.asStateFlow()
            override suspend fun loadModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean): Result<Unit> =
                Result.success(Unit)
            override suspend fun testModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean): Result<String> =
                Result.success("Verified (CPU): \"OK\"")
            override suspend fun unloadModel() {}
            override fun streamReply(
                spec: LocalLlmModelSpec,
                modelPath: String,
                preferGpu: Boolean,
                systemInstruction: String,
                historyMessages: List<ChatMessage>,
                userPrompt: String
            ): Flow<String> = flow {
                emit("Real offline ")
                emit("model response")
            }
            override fun cancelCurrentGeneration() {}
            override fun shutdown() {}
        }

        val viewModel = ChatViewModel(
            chatRepository = chatStore,
            preferencesRepository = prefs,
            geminiAiService = GeminiAiService(),
            currentUserId = "offline-tester",
            userDisplayName = "Tester",
            userEmail = null,
            connectivityObserver = connectivity,
            localInferenceClient = fakeClient,
            modelDownloadManager = manager
        )
        val collectMsgs = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            viewModel.messagesState.collect {}
        }
        val collectEngine = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            viewModel.activeEngineStatus.collect {}
        }

        try {
            // 1. Untested model must be BLOCKED cleanly with Model Unavailable error
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            viewModel.sendMessage("Hello offline")
            withTimeout(5_000L) {
                while (viewModel.isGenerating.value || viewModel.aiError.value == null) {
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    delay(25L)
                }
            }
            assertTrue(
                "Expected Model Unavailable error for untested model, got: ${viewModel.aiError.value}",
                viewModel.aiError.value!!.contains("Model Unavailable", ignoreCase = true) ||
                    viewModel.aiError.value!!.contains("verify", ignoreCase = true)
            )

            // 2. Promote model to VERIFIED_READY -> offline prompt must route to LocalInferenceClient & succeed
            val verifyRes = manager.verifyAndTestModel(customSpec.id) { s, p -> fakeClient.testModel(s, p.absolutePath, false) }
            assertTrue(verifyRes.isSuccess)
            withTimeout(5_000L) {
                while (!viewModel.activeEngineStatus.value.hasVerifiedLocalModel) {
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    delay(25L)
                }
            }

            viewModel.sendMessage("What is 2+2?")
            withTimeout(5_000L) {
                while (true) {
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    val state = viewModel.messagesState.value
                    val msgs = (state as? UiState.Success)?.data.orEmpty()
                    if (!viewModel.isGenerating.value && msgs.any { it.role == "model" && it.content.contains("Real offline") }) {
                        break
                    }
                    delay(25L)
                }
            }
            val msgs = (viewModel.messagesState.value as UiState.Success).data
            val modelReply = msgs.last { it.role == "model" }
            assertEquals("Real offline model response", modelReply.content)
            assertNull(viewModel.aiError.value)
        } finally {
            collectMsgs.cancel()
            collectEngine.cancel()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `qwen3 int8 huggingface redirect X-Linked-ETag vs Xet ETag truncated stream and app restart resume cleanly with SHA-256`() = runBlocking {
        val totalSize = 300 * 1024
        val payload = buildTestLiteRtLmPayload(totalSize, seedOffset = 41)
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it) }
        val linkedOriginEtag = "\"$expectedSha\""
        val cdnXetEtag1 = "\"a5a9935a05ea729cde3108f955bff683e20eb0186d59cb0ed118ca022550de17\""
        val cdnXetEtag2 = "\"deadbeef05ea729cde3108f955bff683e20eb0186d59cb0ed118ca022550de17\""

        val requestRanges = mutableListOf<String?>()
        val mockServer = MockWebServer()
        mockServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/resolve/")) {
                    // Simulate HuggingFace 302 redirect carrying canonical X-Linked-ETag + X-Linked-Size
                    return MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "/cdn-xet/qwen3-int8")
                        .addHeader("X-Linked-ETag", linkedOriginEtag)
                        .addHeader("X-Linked-Size", totalSize.toString())
                }
                val rangeHeader = request.getHeader("Range")
                requestRanges.add(rangeHeader)
                return if (rangeHeader == null) {
                    // Simulate server truncating stream at exact 50% (150 KB) even though Content-Length is 300 KB
                    val firstHalf = payload.copyOfRange(0, totalSize / 2)
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Accept-Ranges", "bytes")
                        .addHeader("ETag", cdnXetEtag1)
                        .addHeader("Last-Modified", "Wed, 01 Apr 2026 00:00:00 GMT")
                        .addHeader("Content-Length", totalSize.toString())
                        .setBody(Buffer().write(firstHalf))
                } else {
                    val start = rangeHeader.removePrefix("bytes=").substringBefore("-").toInt()
                    val slice = payload.copyOfRange(start, payload.size)
                    // Serve from a second CDN edge with a different Xet ETag, while origin X-Linked-ETag matches!
                    MockResponse()
                        .setResponseCode(206)
                        .addHeader("Accept-Ranges", "bytes")
                        .addHeader("ETag", cdnXetEtag2)
                        .addHeader("Last-Modified", "Wed, 01 Apr 2026 00:00:00 GMT")
                        .addHeader("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                        .addHeader("Content-Length", slice.size.toString())
                        .setBody(Buffer().write(slice))
                }
            }
        }
        mockServer.start()
        server = mockServer

        val qwen8CatalogSpec = LocalModelCatalog.findLlmById("qwen3-0.6b-int8")!!
        val testQwen8Spec = qwen8CatalogSpec.copy(
            id = "test-qwen3-int8-hf",
            fileName = "Qwen3-0.6B-test.litertlm",
            downloadUrl = mockServer.url("/resolve/Qwen3-0.6B.litertlm").toString(),
            expectedSizeBytes = totalSize.toLong(),
            sha256 = expectedSha
        )

        val connectivity = TestDownloadConnectivityObserver(
            ConnectivityStatus(isOnline = true, transport = NetworkTransport.WIFI, label = "Wi-Fi")
        )
        val hw = DeviceHardwareProfile(
            totalRamBytes = 8L * 1024L * 1024L * 1024L,
            availableRamBytes = 4L * 1024L * 1024L * 1024L,
            isLowMemory = false,
            availableStorageBytes = 20L * 1024L * 1024L * 1024L,
            cpuCores = 8,
            supportedAbis = listOf("arm64-v8a"),
            supportsArm64 = true,
            supportsLiteRtNativeAbi = true,
            supportsOpenClGpuHint = true,
            recommendedLlmModelId = "qwen3-0.6b-int8",
            compatibilitySummary = "OK"
        )
        val manager = ModelDownloadManager(
            context = context,
            database = db,
            connectivityObserver = connectivity,
            autoStartForegroundService = false,
            hardwareEvaluator = { hw },
            onLlmReadyHook = { _, _ -> }
        )
        manager.setWifiOnly(true)

        // 1. Truncated stream at 50% must automatically resume via 206 even across Xet ETag edge change, and verify SHA-256!
        manager.downloadLlmModel(testQwen8Spec, priority = 5)
        val doneState = withTimeout(10_000L) {
            while (manager.downloads.value[testQwen8Spec.id]?.status != DownloadStatus.COMPLETED) {
                val st = manager.downloads.value[testQwen8Spec.id]
                if (st?.status == DownloadStatus.FAILED) {
                    throw AssertionError("Unexpected failure: ${st.message}")
                }
                delay(25L)
            }
            manager.downloads.value[testQwen8Spec.id]!!
        }
        assertEquals(DownloadStatus.COMPLETED, doneState.status)
        assertEquals("Installed", doneState.status.label)
        assertTrue(requestRanges.any { it == "bytes=${totalSize / 2}-" })
        val installedInfo = manager.getInstalledLlmInfo(testQwen8Spec.id)
        assertNotNull(installedInfo)
        assertEquals(ModelVerificationStatus.VERIFIED_READY, installedInfo!!.verificationStatus)
        assertEquals(expectedSha, ResumableDownloadEngine.computeSha256(installedInfo.file))

        // 2. Now simulate mid-download app restart (`.part` at 40% + persisted Room task)
        val restartId = "test-restart-recovery"
        val restartFile = File(context.filesDir, "local_models/restart-test.litertlm")
        val restartPart = File(context.filesDir, "local_models/restart-test.litertlm.part")
        val partialBytes = payload.copyOfRange(0, (totalSize * 0.4).toInt())
        restartPart.parentFile?.mkdirs()
        restartPart.writeBytes(partialBytes)

        db.downloadTaskDao().upsert(
            com.example.data.local.DownloadTaskEntity(
                id = restartId,
                kind = "LLM",
                modelName = "Restart Recovery Model",
                downloadUrl = mockServer.url("/cdn-xet/qwen3-int8").toString(),
                destinationPath = restartFile.absolutePath,
                partPath = restartPart.absolutePath,
                status = DownloadStatus.DOWNLOADING.name,
                totalBytes = totalSize.toLong(),
                downloadedBytes = partialBytes.size.toLong(),
                eTag = cdnXetEtag2,
                lastModified = "Wed, 01 Apr 2026 00:00:00 GMT",
                sha256 = expectedSha,
                supportsRange = true,
                priority = 3,
                speedBytesPerSec = 0L,
                etaSeconds = -1L,
                retryCount = 0,
                errorMessage = null,
                wifiOnly = true,
                createdAtMillis = System.currentTimeMillis(),
                updatedAtMillis = System.currentTimeMillis()
            )
        )

        val restartedManager = ModelDownloadManager(
            context = context,
            database = db,
            connectivityObserver = connectivity,
            autoStartForegroundService = false,
            hardwareEvaluator = { hw }
        )
        restartedManager.recoverPendingDownloads(autoResumeWaiting = true)

        val resumedDone = withTimeout(10_000L) {
            while (restartedManager.downloads.value[restartId]?.status != DownloadStatus.COMPLETED) {
                val st = restartedManager.downloads.value[restartId]
                if (st?.status == DownloadStatus.FAILED) {
                    throw AssertionError("Restart resume failed: ${st.message}")
                }
                delay(25L)
            }
            restartedManager.downloads.value[restartId]!!
        }
        assertEquals(DownloadStatus.COMPLETED, resumedDone.status)
        assertTrue(restartFile.exists())
        assertEquals(totalSize.toLong(), restartFile.length())
        assertEquals(expectedSha, ResumableDownloadEngine.computeSha256(restartFile))
        assertTrue(requestRanges.any { it == "bytes=${partialBytes.size}-" })
    }

    @Test
    fun `http 200 on resume restarts safely without duplicate append and sha256 mismatch diagnoses failure without installing corrupt file`() = runBlocking {
        val totalSize = 64 * 1024
        val validPayload = buildTestLiteRtLmPayload(totalSize, seedOffset = 99)
        val wrongExpectedSha = "0000000000000000000000000000000000000000000000000000000000000000"
        val validExpectedSha = MessageDigest.getInstance("SHA-256").digest(validPayload)
            .joinToString("") { "%02x".format(it) }

        val mockServer = MockWebServer()
        mockServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Always return HTTP 200 even if Range header was sent -> engine must delete .part and restart at 0!
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Length", validPayload.size.toString())
                    .addHeader("ETag", "\"no-range-etag\"")
                    .setBody(Buffer().write(validPayload))
            }
        }
        mockServer.start()
        server = mockServer

        val connectivity = TestDownloadConnectivityObserver(
            ConnectivityStatus(isOnline = true, transport = NetworkTransport.WIFI, label = "Wi-Fi")
        )
        val hw = DeviceHardwareProfile(
            totalRamBytes = 8L * 1024L * 1024L * 1024L,
            availableRamBytes = 4L * 1024L * 1024L * 1024L,
            isLowMemory = false,
            availableStorageBytes = 20L * 1024L * 1024L * 1024L,
            cpuCores = 8,
            supportedAbis = listOf("arm64-v8a"),
            supportsArm64 = true,
            supportsLiteRtNativeAbi = true,
            supportsOpenClGpuHint = true,
            recommendedLlmModelId = "qwen3-0.6b-int4",
            compatibilitySummary = "OK"
        )
        val manager = ModelDownloadManager(
            context = context,
            database = db,
            connectivityObserver = connectivity,
            autoStartForegroundService = false,
            hardwareEvaluator = { hw },
            onLlmReadyHook = { _, _ -> }
        )

        // A. HTTP 200 when .part already has 20 KB must restart at 0 -> exact 64 KB (no 84 KB duplicate append!)
        val noRangePart = File(context.filesDir, "local_models/norange.litertlm.part")
        noRangePart.parentFile?.mkdirs()
        noRangePart.writeBytes(ByteArray(20 * 1024) { 0x11 })

        val noRangeSpec = LocalLlmModelSpec(
            id = "test-http200-restart",
            name = "HTTP 200 Safe Restart",
            fileName = "norange.litertlm",
            downloadUrl = mockServer.url("/norange.litertlm").toString(),
            expectedSizeBytes = totalSize.toLong(),
            minRamGb = 3.0,
            quantization = "INT4",
            description = "Test HTTP 200 restart",
            strongLanguages = listOf("English"),
            bestEffortLanguages = emptyList(),
            sha256 = validExpectedSha
        )
        manager.downloadLlmModel(noRangeSpec)
        val cleanComplete = withTimeout(8_000L) {
            while (manager.downloads.value[noRangeSpec.id]?.status != DownloadStatus.COMPLETED) {
                val st = manager.downloads.value[noRangeSpec.id]
                if (st?.status == DownloadStatus.FAILED) {
                    throw AssertionError("HTTP 200 restart unexpectedly failed: ${st.message}")
                }
                delay(20L)
            }
            manager.downloads.value[noRangeSpec.id]!!
        }
        assertEquals(totalSize.toLong(), cleanComplete.bytesDownloaded)
        assertEquals(totalSize.toLong(), File(context.filesDir, "local_models/norange.litertlm").length())

        // B. Genuine SHA-256 mismatch must fail with rich diagnosis, block installation, and clean untrusted .part
        val corruptSpec = noRangeSpec.copy(
            id = "test-sha-mismatch",
            fileName = "corrupt-hash.litertlm",
            sha256 = wrongExpectedSha
        )
        manager.downloadLlmModel(corruptSpec)
        val failedState = withTimeout(8_000L) {
            while (manager.downloads.value[corruptSpec.id]?.status != DownloadStatus.FAILED) {
                delay(20L)
            }
            manager.downloads.value[corruptSpec.id]!!
        }
        assertEquals(DownloadStatus.FAILED, failedState.status)
        assertTrue(failedState.message.orEmpty().contains("SHA-256 verification failed", ignoreCase = true))
        assertTrue(failedState.message.orEmpty().contains("65536", ignoreCase = true))
        assertFalse(File(context.filesDir, "local_models/corrupt-hash.litertlm").exists())
        assertNull(manager.getInstalledLlmPath(corruptSpec.id))
        assertFalse(File(context.filesDir, "local_models/corrupt-hash.litertlm.part").exists())
    }

    @Test
    fun `image processor validates JPG PNG WEBP with alpha flattening and multilingual image translation falls back across vision models without blank response`() = runBlocking {
        // 1. Validate real JPG, transparent PNG (alpha composited on white), WEBP, and corrupt image rejection
        val bmp = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.TRANSPARENT)
        val paint = Paint().apply { color = Color.BLACK; textSize = 18f }
        canvas.drawText("Assalam", 10f, 35f, paint)

        val jpgBytes = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val pngBytes = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val webpBytes = ByteArrayOutputStream().also {
            @Suppress("DEPRECATION")
            bmp.compress(Bitmap.CompressFormat.WEBP, 90, it)
        }.toByteArray()

        // Ensure Robolectric's BitmapFactory decodes compressed bytes cleanly while checking real JPEG/PNG/WEBP magic bytes
        val validJpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + jpgBytes
        val validPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + pngBytes
        val validWebp = "RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.US_ASCII) + webpBytes

        val (jpgOut, jpgMime) = AttachmentProcessor.prepareBitmapForVision(
            if (AttachmentProcessor.detectImageMimeFromMagicBytes(jpgBytes) == "image/jpeg") jpgBytes else validJpg,
            "image/jpeg",
            "photo.jpg"
        )
        assertEquals("image/jpeg", jpgMime)
        assertTrue(jpgOut.width > 0)

        val (pngOut, pngMime) = AttachmentProcessor.prepareBitmapForVision(
            if (AttachmentProcessor.detectImageMimeFromMagicBytes(pngBytes) == "image/png") pngBytes else validPng,
            "image/png",
            "transparent.png"
        )
        assertEquals("image/png", pngMime)
        assertTrue(pngOut.width > 0)
        // Exercise real alpha-channel flattening directly (opaque returns same instance; hasAlpha creates new white-composited bitmap)
        val opaqueSource = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
        assertSame(opaqueSource, AttachmentProcessor.flattenAlphaOnWhiteIfNeeded(opaqueSource))
        val alphaSource = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(true)
            eraseColor(Color.TRANSPARENT)
        }
        val flattenedWhite = AttachmentProcessor.flattenAlphaOnWhiteIfNeeded(alphaSource)
        assertTrue(flattenedWhite !== alphaSource)
        assertEquals(32, flattenedWhite.width)
        assertEquals(32, flattenedWhite.height)

        val (webpOut, webpMime) = AttachmentProcessor.prepareBitmapForVision(
            if (AttachmentProcessor.detectImageMimeFromMagicBytes(webpBytes) == "image/webp") webpBytes else validWebp,
            "image/webp",
            "scan.webp"
        )
        assertEquals("image/webp", webpMime)
        assertTrue(webpOut.height > 0)

        val badResult = runCatching {
            AttachmentProcessor.prepareBitmapForVision("not-an-image".toByteArray(), "image/png", "broken.png")
        }
        assertTrue(badResult.isFailure)
        assertTrue(badResult.exceptionOrNull()!!.message!!.contains("Invalid or corrupted image"))

        // 2. Multilingual Image Translation + HTTP 503 High Demand Fallback via ChatViewModel
        val capturedModels = mutableListOf<String>()
        val capturedImageCounts = mutableListOf<Int>()
        val fakeBackend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                capturedModels.add(modelId)
                val lastUser = contents.last()
                val imgCount = lastUser.parts.count { it is ImagePart }
                capturedImageCounts.add(imgCount)

                if (modelId == AiModelOption.GEMINI_3_5_FLASH_LITE.modelId) {
                    throw IllegalStateException("HTTP 503: This model is currently experiencing high demand. Please try again later.")
                }
                val promptText = lastUser.parts.filterIsInstance<TextPart>().joinToString(" ") { it.text }
                when {
                    promptText.contains("Urdu", ignoreCase = true) ->
                        emit("یہ تصویر کا اردو ترجمہ ہے: سلام دنیا۔")
                    promptText.contains("Arabic", ignoreCase = true) ->
                        emit("هذه ترجمة الصورة: مرحباً بالعالم.")
                    else ->
                        emit("Translated English text from photo: Hello World.")
                }
            }

            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String = "Image Translation"
        }

        val prefs = RobolectricFakePreferencesStore()
        prefs.updatePreferences(
            preferredModel = AiModelOption.GEMINI_3_5_FLASH_LITE.modelId,
            engineMode = AiEngineMode.ONLINE_ONLY.name,
            streamResponses = true
        )
        val chatStore = RobolectricFakeChatStore()
        val viewModel = ChatViewModel(
            chatRepository = chatStore,
            preferencesRepository = prefs,
            geminiAiService = GeminiAiService(fakeBackend),
            currentUserId = "vision-tester",
            userDisplayName = "Tester",
            userEmail = null,
            connectivityObserver = TestDownloadConnectivityObserver(
                ConnectivityStatus(isOnline = true, transport = NetworkTransport.WIFI, label = "Wi-Fi")
            )
        )
        val msgsJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            viewModel.messagesState.collect {}
        }

        try {
            val testUri = android.net.Uri.parse("content://test/sample.png")
            val attachment = PendingAttachment(
                id = "att-img-1",
                displayName = "signboard.png",
                mimeType = "image/png",
                sizeBytes = pngBytes.size.toLong(),
                kind = AttachmentKind.IMAGE,
                previewUri = testUri,
                bitmap = pngOut
            )

            // Test Urdu translation request with attached image
            val field = ChatViewModel::class.java.getDeclaredField("_pendingAttachments").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (field.get(viewModel) as MutableStateFlow<List<PendingAttachment>>).value = listOf(attachment)

            viewModel.sendMessage("Translate this Urdu & English signboard text into Urdu", context = context)
            try {
                withTimeout(10_000L) {
                    while (viewModel.isGenerating.value ||
                        ((viewModel.messagesState.value as? UiState.Success)?.data?.none { it.role == "model" } == true && viewModel.aiError.value == null)
                    ) {
                        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
                        delay(25L)
                    }
                }
            } catch (t: kotlinx.coroutines.TimeoutCancellationException) {
                throw AssertionError(
                    "Image translation timed out: isGen=${viewModel.isGenerating.value}, aiError=${viewModel.aiError.value}, " +
                        "capturedModels=$capturedModels, activeEngine=${viewModel.activeGeneratingEngineLabel.value}, " +
                        "streaming='${viewModel.streamingText.value}', msgs=${viewModel.messagesState.value}",
                    t
                )
            }

            assertNull(viewModel.aiError.value)
            val messages = (viewModel.messagesState.value as UiState.Success).data
            val reply = messages.last { it.role == "model" }
            assertTrue(reply.content.contains("اردو"))
            assertTrue(capturedModels.contains(AiModelOption.GEMINI_3_5_FLASH_LITE.modelId))
            assertTrue(capturedModels.contains(AiModelOption.GEMINI_4_HYDROGEN.modelId))
            assertTrue(capturedImageCounts.all { it == 1 })
            assertTrue(viewModel.snackbarMessage.value.orEmpty().contains("Gemini 4 Hydrogen"))

            // 3. Offline Mode with installed text-only model must honestly reject image translation (never fake vision!)
            val qwenSpec = LocalModelCatalog.findLlmById("qwen3-0.6b-int8")!!
            assertFalse(qwenSpec.supportsVision)
            val dummyOfflineClient = object : LocalInferenceClient {
                private val st = MutableStateFlow(LocalEngineState(lifecycle = LocalEngineLifecycle.READY))
                override val state: StateFlow<LocalEngineState> = st.asStateFlow()
                override suspend fun loadModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean) = Result.success(Unit)
                override suspend fun testModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean) = Result.success("OK")
                override suspend fun unloadModel() {}
                override fun streamReply(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean, systemInstruction: String, historyMessages: List<ChatMessage>, userPrompt: String) =
                    flowOf("Should never pretend to see images")
                override fun cancelCurrentGeneration() {}
                override fun shutdown() {}
            }
            val offlineConnectivity = TestDownloadConnectivityObserver(
                ConnectivityStatus(isOnline = false, transport = NetworkTransport.NONE, label = "Offline")
            )
            val offlineMgr = ModelDownloadManager(
                context = context,
                database = db,
                connectivityObserver = offlineConnectivity,
                autoStartForegroundService = false,
                hardwareEvaluator = {
                    DeviceHardwareProfile(
                        totalRamBytes = 8L * 1024L * 1024L * 1024L,
                        availableRamBytes = 4L * 1024L * 1024L * 1024L,
                        isLowMemory = false,
                        availableStorageBytes = 20L * 1024L * 1024L * 1024L,
                        cpuCores = 8,
                        supportedAbis = listOf("arm64-v8a"),
                        supportsArm64 = true,
                        supportsLiteRtNativeAbi = true,
                        supportsOpenClGpuHint = true,
                        recommendedLlmModelId = "qwen3-0.6b-int8",
                        compatibilitySummary = "OK"
                    )
                }
            )
            val customTextOnlyFile = File(context.cacheDir, "offline_text_only.litertlm").apply {
                writeBytes(buildTestLiteRtLmPayload(4096, seedOffset = 21))
            }
            val importedTextOnly = offlineMgr.importLocalLlmUri(android.net.Uri.fromFile(customTextOnlyFile)).getOrThrow()
            customTextOnlyFile.delete()
            offlineMgr.verifyAndTestModel(importedTextOnly.id) { s, p -> dummyOfflineClient.testModel(s, p.absolutePath, false) }.getOrThrow()

            val offlineVm = ChatViewModel(
                chatRepository = RobolectricFakeChatStore(),
                preferencesRepository = prefs.also {
                    it.updatePreferences(
                        engineMode = AiEngineMode.OFFLINE_ONLY.name,
                        selectedLocalModelId = importedTextOnly.id
                    )
                },
                geminiAiService = GeminiAiService(fakeBackend),
                currentUserId = "offline-vision-check",
                userDisplayName = "Tester",
                userEmail = null,
                connectivityObserver = offlineConnectivity,
                localInferenceClient = dummyOfflineClient,
                modelDownloadManager = offlineMgr
            )
            val offlineMsgsJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                offlineVm.messagesState.collect {}
            }
            try {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                @Suppress("UNCHECKED_CAST")
                (field.get(offlineVm) as MutableStateFlow<List<PendingAttachment>>).value = listOf(attachment)
                offlineVm.sendMessage("Translate this Urdu text", context = context)
                withTimeout(5_000L) {
                    while (offlineVm.isGenerating.value || offlineVm.aiError.value == null) {
                        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
                        delay(20L)
                    }
                }
                assertNotNull(offlineVm.aiError.value)
                assertTrue(offlineVm.aiError.value!!.contains("vision", ignoreCase = true))
                assertTrue(offlineVm.aiError.value!!.contains("text-only", ignoreCase = true))
            } finally {
                offlineMsgsJob.cancel()
            }
        } finally {
            msgsJob.cancel()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }
}

private class TestDownloadConnectivityObserver(
    initial: ConnectivityStatus
) : ConnectivityObserver {
    private val _status = MutableStateFlow(initial)
    override val status: StateFlow<ConnectivityStatus> = _status.asStateFlow()

    fun setStatus(next: ConnectivityStatus) {
        _status.value = next
    }

    override fun refresh(): ConnectivityStatus = _status.value
}

private class RobolectricFakePreferencesStore : PreferencesStore {
    private val flow = MutableStateFlow(LocalAppPreferences())
    override val preferencesFlow: Flow<LocalAppPreferences> = flow

    override suspend fun updatePreferences(
        darkMode: Boolean?,
        preferredLanguage: String?,
        preferredModel: String?,
        autoSpeakResponses: Boolean?,
        streamResponses: Boolean?,
        speechRate: Double?,
        rememberDevice: Boolean?,
        engineMode: String?,
        selectedLocalModelId: String?,
        preferGpuForLocalLlm: Boolean?,
        cloudSyncEnabled: Boolean?,
        encryptLocalStorage: Boolean?,
        useOfflineVoiceEngine: Boolean?,
        wakeWordEnabled: Boolean?,
        selectedTtsVoiceName: String?,
        googleSearchGrounding: Boolean?,
        customInstructions: String?,
        wifiOnlyDownloads: Boolean?
    ) {
        val current = flow.value
        flow.value = current.copy(
            darkMode = darkMode ?: current.darkMode,
            preferredLanguage = preferredLanguage ?: current.preferredLanguage,
            preferredModel = preferredModel ?: current.preferredModel,
            autoSpeakResponses = autoSpeakResponses ?: current.autoSpeakResponses,
            streamResponses = streamResponses ?: current.streamResponses,
            speechRate = speechRate ?: current.speechRate,
            rememberDevice = rememberDevice ?: current.rememberDevice,
            engineMode = engineMode ?: current.engineMode,
            selectedLocalModelId = selectedLocalModelId ?: current.selectedLocalModelId,
            preferGpuForLocalLlm = preferGpuForLocalLlm ?: current.preferGpuForLocalLlm,
            cloudSyncEnabled = cloudSyncEnabled ?: current.cloudSyncEnabled,
            encryptLocalStorage = encryptLocalStorage ?: current.encryptLocalStorage,
            useOfflineVoiceEngine = useOfflineVoiceEngine ?: current.useOfflineVoiceEngine,
            wakeWordEnabled = wakeWordEnabled ?: current.wakeWordEnabled,
            selectedTtsVoiceName = selectedTtsVoiceName ?: current.selectedTtsVoiceName,
            googleSearchGrounding = googleSearchGrounding ?: current.googleSearchGrounding,
            customInstructions = customInstructions ?: current.customInstructions,
            wifiOnlyDownloads = wifiOnlyDownloads ?: current.wifiOnlyDownloads
        )
    }
}

private class RobolectricFakeChatStore : ChatStore {
    private val conversations = MutableStateFlow<List<Conversation>>(emptyList())
    private val messagesByConv = mutableMapOf<String, MutableStateFlow<List<ChatMessage>>>()
    private var nextConvId = 1
    private var nextMsgId = 1

    override fun observeUserProfile(userId: String): Flow<UserProfile?> = flowOf(null)
    override suspend fun ensureUserProfile(
        userId: String,
        displayName: String,
        email: String?,
        defaults: LocalAppPreferences
    ): Result<Unit> = Result.success(Unit)
    override suspend fun updateUserPreferences(
        userId: String,
        preferredLanguage: String?,
        preferredModel: String?,
        darkMode: Boolean?,
        autoSpeakResponses: Boolean?,
        streamResponses: Boolean?,
        speechRate: Double?
    ): Result<Unit> = Result.success(Unit)

    override fun observeConversations(userId: String): Flow<List<Conversation>> = conversations
    override fun observeMessages(userId: String, conversationId: String): Flow<List<ChatMessage>> =
        messagesByConv.getOrPut(conversationId) { MutableStateFlow(emptyList()) }

    override suspend fun createConversation(
        userId: String,
        title: String,
        folder: String,
        modelName: String
    ): Result<String> {
        val id = "rconv-${nextConvId++}"
        val now = Timestamp.now()
        conversations.value = conversations.value + Conversation(
            id = id,
            userId = userId,
            title = title,
            folder = folder,
            modelName = modelName,
            createdAt = now,
            updatedAt = now
        )
        messagesByConv.getOrPut(id) { MutableStateFlow(emptyList()) }
        return Result.success(id)
    }

    override suspend fun updateConversationMeta(
        userId: String,
        conversationId: String,
        title: String?,
        folder: String?,
        pinned: Boolean?,
        modelName: String?,
        lastMessagePreview: String?,
        messageCount: Long?
    ): Result<Unit> = Result.success(Unit)

    override suspend fun addMessage(
        userId: String,
        conversationId: String,
        role: String,
        content: String,
        attachmentNames: List<String>,
        attachmentTypes: List<String>,
        languageCode: String
    ): Result<String> {
        val msgId = "rmsg-${nextMsgId++}"
        val flow = messagesByConv.getOrPut(conversationId) { MutableStateFlow(emptyList()) }
        val now = Timestamp.now()
        flow.value = flow.value + ChatMessage(
            id = msgId,
            userId = userId,
            conversationId = conversationId,
            role = role,
            content = content,
            attachmentNames = attachmentNames,
            attachmentTypes = attachmentTypes,
            languageCode = languageCode,
            createdAt = now,
            updatedAt = now
        )
        return Result.success(msgId)
    }

    override suspend fun updateMessageContent(
        userId: String,
        conversationId: String,
        messageId: String,
        content: String,
        languageCode: String,
        edited: Boolean
    ): Result<Unit> = Result.success(Unit)

    override suspend fun deleteMessagesByIds(
        userId: String,
        conversationId: String,
        messageIds: List<String>
    ): Result<Unit> = Result.success(Unit)

    override suspend fun deleteConversation(userId: String, conversationId: String): Result<Unit> = Result.success(Unit)
    override suspend fun clearAllHistory(userId: String): Result<Unit> = Result.success(Unit)
}
