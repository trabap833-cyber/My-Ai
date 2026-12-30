package com.example.ai.local

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.example.ai.safeLogW
import com.example.connectivity.ConnectivityObserver
import com.example.connectivity.ConnectivityStatus
import com.example.connectivity.NetworkMonitor
import com.example.connectivity.NetworkTransport
import com.example.data.local.DownloadTaskEntity
import com.example.data.local.MyAiDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

data class InstalledLocalModelInfo(
    val spec: LocalLlmModelSpec,
    val file: File,
    val sizeBytes: Long,
    val verificationStatus: ModelVerificationStatus = ModelVerificationStatus.DOWNLOADED_UNTESTED,
    val verificationDetail: String? = null,
    val isHardwareCompatible: Boolean = true,
    val incompatibilityReason: String? = null
) {
    val isVerifiedAndSelectable: Boolean
        get() = verificationStatus == ModelVerificationStatus.VERIFIED_READY && isHardwareCompatible
}

data class InstalledVoicePackInfo(
    val spec: OfflineVoiceModelSpec,
    val directory: File,
    val sizeBytes: Long
)

/**
 * Shared singleton coordinator so Foreground Service notifications, WorkManager recovery workers,
 * and Compose UI view models operate on the exact same download state & coroutine jobs.
 */
object ModelDownloadManagerRegistry {
    @Volatile
    private var instance: ModelDownloadManager? = null

    fun register(manager: ModelDownloadManager) {
        instance = manager
    }

    fun getOrCreate(
        context: Context,
        database: MyAiDatabase? = null,
        connectivityObserver: ConnectivityObserver? = null,
        onLlmReadyHook: (suspend (LocalLlmModelSpec, File) -> Unit)? = null
    ): ModelDownloadManager {
        val existing = instance ?: synchronized(this) {
            instance ?: ModelDownloadManager(
                context = context.applicationContext,
                database = database ?: MyAiDatabase.getInstance(context.applicationContext),
                connectivityObserver = connectivityObserver ?: NetworkMonitor(context.applicationContext),
                onLlmReadyHook = onLlmReadyHook
            ).also { instance = it }
        }
        if (onLlmReadyHook != null) {
            existing.attachLlmReadyHook(onLlmReadyHook)
        }
        return existing
    }
}

class ModelDownloadManager(
    context: Context,
    private val database: MyAiDatabase? = null,
    private val connectivityObserver: ConnectivityObserver? = null,
    private val engine: ResumableDownloadEngine = ResumableDownloadEngine(),
    private val autoStartForegroundService: Boolean = true,
    onLlmReadyHook: (suspend (LocalLlmModelSpec, File) -> Unit)? = null,
    private val storageChecker: ((File, Long) -> String?)? = null,
    private val hardwareEvaluator: (() -> DeviceHardwareProfile)? = null
) {
    private val appContext = context.applicationContext
    private val db: MyAiDatabase? = database ?: runCatching { MyAiDatabase.getInstance(appContext) }.getOrNull()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistMutex = Mutex()

    @Volatile
    private var llmReadyHook: (suspend (LocalLlmModelSpec, File) -> Unit)? = onLlmReadyHook

    fun attachLlmReadyHook(hook: suspend (LocalLlmModelSpec, File) -> Unit) {
        llmReadyHook = hook
    }

    private val llmDir: File
        get() = File(appContext.filesDir, "local_models").apply { mkdirs() }

    private val importedDir: File
        get() = File(llmDir, "imported").apply { mkdirs() }

    private val voskDir: File
        get() = File(appContext.filesDir, "vosk_models").apply { mkdirs() }

    private val importedIndexFile: File
        get() = File(llmDir, "imported_models.json")

    private val verificationIndexFile: File
        get() = File(llmDir, "verified_models.json")

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val controlSignals = ConcurrentHashMap<String, DownloadControlSignal>()
    private val taskEntities = ConcurrentHashMap<String, DownloadTaskEntity>()
    private val registeredSpecs = ConcurrentHashMap<String, LocalLlmModelSpec>()

    private val _wifiOnly = MutableStateFlow(true)
    val wifiOnly: StateFlow<Boolean> = _wifiOnly.asStateFlow()

    private val _downloads = MutableStateFlow<Map<String, DownloadTaskState>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadTaskState>> = _downloads.asStateFlow()

    private val _installedLlms = MutableStateFlow<List<InstalledLocalModelInfo>>(emptyList())
    val installedLlms: StateFlow<List<InstalledLocalModelInfo>> = _installedLlms.asStateFlow()

    private val _installedVoicePacks = MutableStateFlow<List<InstalledVoicePackInfo>>(emptyList())
    val installedVoicePacks: StateFlow<List<InstalledVoicePackInfo>> = _installedVoicePacks.asStateFlow()

    private val _customModels = MutableStateFlow<List<LocalLlmModelSpec>>(emptyList())
    val customModels: StateFlow<List<LocalLlmModelSpec>> = _customModels.asStateFlow()

    private val _verificationRecords = MutableStateFlow<Map<String, ModelVerificationRecord>>(emptyMap())
    val verificationRecords: StateFlow<Map<String, ModelVerificationRecord>> = _verificationRecords.asStateFlow()

    private val initJob: Job

    init {
        ModelDownloadManagerRegistry.register(this)
        initJob = scope.launch {
            refreshInstalledInventory()
            restorePersistedTasks()
        }
        observeNetworkChanges()
    }

    private fun currentConnectivity(): ConnectivityStatus {
        return connectivityObserver?.status?.value ?: ConnectivityStatus(
            isOnline = true,
            transport = NetworkTransport.WIFI,
            label = "Online"
        )
    }

    private fun observeNetworkChanges() {
        val observer = connectivityObserver ?: return
        scope.launch {
            var lastPermitted = ResumableDownloadEngine.isNetworkPermitted(observer.status.value, _wifiOnly.value)
            observer.status.collect { status ->
                val permitted = ResumableDownloadEngine.isNetworkPermitted(status, _wifiOnly.value)
                if (!permitted && lastPermitted) {
                    // Network dropped or cellular disallowed under Wi-Fi Only -> move active downloads to WAITING_FOR_INTERNET
                    activeJobs.keys.toList().forEach { id ->
                        controlSignals[id] = DownloadControlSignal.WaitForInternet
                    }
                    ModelDownloadRecoveryWorker.scheduleWhenNetworkAvailable(appContext, _wifiOnly.value)
                } else if (permitted && !lastPermitted) {
                    // Network recovered -> auto-resume WAITING_FOR_INTERNET tasks from exact previous byte offset!
                    recoverPendingDownloads(autoResumeWaiting = true)
                }
                lastPermitted = permitted
            }
        }
    }

    private suspend fun restorePersistedTasks() {
        val dao = db?.downloadTaskDao() ?: return
        val saved = runCatching { dao.getAll() }.getOrDefault(emptyList())
        if (saved.isEmpty()) return

        val verificationMap = readVerificationRecords()
        val restoredMap = mutableMapOf<String, DownloadTaskState>()
        for (entity in saved) {
            val partFile = File(entity.partPath)
            val actualPartBytes = if (partFile.exists()) partFile.length() else 0L
            val currentSpec = LocalModelCatalog.findLlmById(entity.id, _customModels.value)
            val trustedSha = currentSpec?.sha256
                ?: LocalModelCatalog.offlineVoiceModels.firstOrNull { it.id == entity.id }?.sha256
                ?: entity.sha256
            val normalizedStatus = when (runCatching { DownloadStatus.valueOf(entity.status) }.getOrNull()) {
                DownloadStatus.DOWNLOADING, DownloadStatus.RESUMING,
                DownloadStatus.VERIFYING, DownloadStatus.INSTALLING_LOADING -> DownloadStatus.WAITING_FOR_INTERNET
                DownloadStatus.COMPLETED -> {
                    val destFile = File(entity.destinationPath)
                    if (!destFile.exists()) {
                        DownloadStatus.NOT_STARTED
                    } else if (entity.kind == "LLM") {
                        val rec = verificationMap[entity.id]
                        if (rec?.status == ModelVerificationStatus.FAILED || rec?.status == ModelVerificationStatus.CORRUPTED) {
                            DownloadStatus.FAILED
                        } else {
                            DownloadStatus.COMPLETED
                        }
                    } else {
                        DownloadStatus.COMPLETED
                    }
                }
                null -> DownloadStatus.NOT_STARTED
                else -> DownloadStatus.valueOf(entity.status)
            }
            val syncedEntity = entity.copy(
                sha256 = trustedSha,
                downloadUrl = currentSpec?.downloadUrl?.takeIf { it.isNotBlank() } ?: entity.downloadUrl,
                status = normalizedStatus.name,
                downloadedBytes = if (normalizedStatus == DownloadStatus.COMPLETED) entity.downloadedBytes else actualPartBytes,
                speedBytesPerSec = 0L,
                etaSeconds = -1L,
                errorMessage = if (normalizedStatus == DownloadStatus.WAITING_FOR_INTERNET) {
                    "Interrupted earlier — ready to resume from byte $actualPartBytes"
                } else {
                    entity.errorMessage
                }
            )
            taskEntities[entity.id] = syncedEntity
            if (syncedEntity != entity) {
                runCatching { dao.upsert(syncedEntity) }
            }
            restoredMap[entity.id] = syncedEntity.toUiState()
        }
        _downloads.value = restoredMap

        if (ResumableDownloadEngine.isNetworkPermitted(currentConnectivity(), _wifiOnly.value)) {
            recoverPendingDownloadsInternal(autoResumeWaiting = true)
        }
    }

    fun refreshInstalledInventory() {
        val loadedCustom = readImportedMetadata()
        _customModels.value = loadedCustom

        val records = readVerificationRecords().toMutableMap()
        val hwProfile = runCatching { hardwareEvaluator?.invoke() ?: DeviceHardwareEvaluator.evaluate(appContext) }.getOrNull()

        val allSpecs = (LocalModelCatalog.curatedLlmModels + loadedCustom + registeredSpecs.values)
            .distinctBy { it.id }
        val validCustom = mutableListOf<LocalLlmModelSpec>()
        val installed = mutableListOf<InstalledLocalModelInfo>()

        for (spec in allSpecs) {
            val file = resolveLlmFile(spec)
            if (file.exists() && file.isFile) {
                if (spec.isCustomImport) validCustom.add(spec)

                val compat = DeviceHardwareEvaluator.evaluateModelCompatibility(spec, hwProfile)
                val sizeOk = file.length() >= spec.minAcceptableBytes
                val headerOk = LocalModelFormatValidator.hasValidLiteRtLmHeader(file)
                val persistedRecord = records[spec.id]

                val (status, detail) = when {
                    !sizeOk || !headerOk -> {
                        val reason = if (!headerOk) {
                            "Corrupted file: invalid .litertlm header. Delete and re-download."
                        } else {
                            "Incomplete file (${file.length()} B < ${spec.minAcceptableBytes} B). Delete and re-download."
                        }
                        records[spec.id] = ModelVerificationRecord(
                            modelId = spec.id,
                            status = ModelVerificationStatus.CORRUPTED,
                            fileSizeBytes = file.length(),
                            errorMessage = reason
                        )
                        ModelVerificationStatus.CORRUPTED to reason
                    }
                    !compat.isCompatible -> {
                        ModelVerificationStatus.INCOMPATIBLE to compat.blockingReason
                    }
                    persistedRecord?.status == ModelVerificationStatus.VERIFIED_READY &&
                        persistedRecord.fileSizeBytes == file.length() -> {
                        ModelVerificationStatus.VERIFIED_READY to (
                            persistedRecord.backendTested?.let { "Verified on $it" } ?: "Verified & inference-tested"
                            )
                    }
                    persistedRecord?.status == ModelVerificationStatus.FAILED &&
                        persistedRecord.fileSizeBytes == file.length() -> {
                        ModelVerificationStatus.FAILED to persistedRecord.errorMessage
                    }
                    else -> {
                        ModelVerificationStatus.DOWNLOADED_UNTESTED to "Downloaded file present — tap Test Model to verify inference"
                    }
                }

                installed.add(
                    InstalledLocalModelInfo(
                        spec = spec,
                        file = file,
                        sizeBytes = file.length(),
                        verificationStatus = status,
                        verificationDetail = detail,
                        isHardwareCompatible = compat.isCompatible,
                        incompatibilityReason = compat.blockingReason
                    )
                )
            }
        }
        writeVerificationRecords(records)
        _verificationRecords.value = records

        if (validCustom.size != loadedCustom.size) {
            writeImportedMetadata(validCustom)
            _customModels.value = validCustom
        }
        _installedLlms.value = installed

        val voices = LocalModelCatalog.offlineVoiceModels.mapNotNull { spec ->
            val dir = File(voskDir, spec.folderName)
            if (isValidVoskDirectory(dir)) {
                InstalledVoicePackInfo(spec = spec, directory = dir, sizeBytes = folderSize(dir))
            } else null
        }
        _installedVoicePacks.value = voices
    }

    fun getInstalledLlmPath(modelId: String): String? {
        return _installedLlms.value.firstOrNull {
            it.spec.id == modelId && it.isVerifiedAndSelectable
        }?.file?.absolutePath
    }

    fun getInstalledLlmInfo(modelId: String): InstalledLocalModelInfo? {
        return _installedLlms.value.firstOrNull { it.spec.id == modelId }
    }

    fun getBestInstalledVoicePackDir(languageCode: String): File? {
        val packs = _installedVoicePacks.value
        val exact = packs.firstOrNull { it.spec.languageCode.equals(languageCode, ignoreCase = true) }
        if (exact != null) return exact.directory
        return packs.firstOrNull { it.spec.languageCode == "en" }?.directory ?: packs.firstOrNull()?.directory
    }

    fun totalModelStorageBytes(): Long {
        val llmBytes = _installedLlms.value.sumOf { it.sizeBytes }
        val voiceBytes = _installedVoicePacks.value.sumOf { it.sizeBytes }
        return llmBytes + voiceBytes
    }

    fun setWifiOnly(enabled: Boolean) {
        _wifiOnly.value = enabled
        val net = currentConnectivity()
        if (enabled && net.transport == NetworkTransport.CELLULAR) {
            activeJobs.keys.toList().forEach { id ->
                controlSignals[id] = DownloadControlSignal.WaitForInternet
            }
            ModelDownloadRecoveryWorker.scheduleWhenNetworkAvailable(appContext, wifiOnly = true)
        } else if (!enabled && net.isOnline) {
            recoverPendingDownloads(autoResumeWaiting = true)
        }
    }

    fun downloadLlmModel(spec: LocalLlmModelSpec, priority: Int = 1) {
        if (LocalModelCatalog.findLlmById(spec.id, _customModels.value) == null) {
            registeredSpecs[spec.id] = spec
        }
        if (activeJobs[spec.id]?.isActive == true) return
        if (!LocalModelFormatValidator.isValidDownloadUrl(spec.downloadUrl)) {
            publishImmediateFailure(spec.id, "LLM", spec.name, "Invalid or unsupported model download URL.")
            return
        }

        val destFile = resolveLlmFile(spec)
        if (destFile.exists() && destFile.length() >= spec.minAcceptableBytes &&
            LocalModelFormatValidator.hasValidLiteRtLmHeader(destFile)
        ) {
            refreshInstalledInventory()
            return
        } else if (destFile.exists()) {
            // Remove corrupted leftover file before fresh download
            destFile.delete()
        }

        val partFile = File(llmDir, "${spec.fileName}.part")
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val neededBytes = (spec.expectedSizeBytes - existingBytes).coerceAtLeast(0L)
        val storageErr = storageChecker?.invoke(llmDir, neededBytes)
            ?: DeviceHardwareEvaluator.checkFreeStorageForDownload(llmDir, neededBytes)
        if (storageErr != null) {
            publishImmediateFailure(spec.id, "LLM", spec.name, storageErr)
            return
        }

        val existingEntity = taskEntities[spec.id]
        val now = System.currentTimeMillis()
        val entity = DownloadTaskEntity(
            id = spec.id,
            kind = "LLM",
            modelName = spec.name,
            downloadUrl = spec.downloadUrl,
            destinationPath = destFile.absolutePath,
            partPath = partFile.absolutePath,
            status = DownloadStatus.NOT_STARTED.name,
            totalBytes = (existingEntity?.totalBytes ?: 0L).coerceAtLeast(spec.expectedSizeBytes),
            downloadedBytes = existingBytes,
            eTag = if (existingBytes > 0L) existingEntity?.eTag else null,
            lastModified = if (existingBytes > 0L) existingEntity?.lastModified else null,
            sha256 = spec.sha256,
            supportsRange = existingEntity?.supportsRange ?: true,
            priority = priority,
            speedBytesPerSec = 0L,
            etaSeconds = -1L,
            retryCount = 0,
            errorMessage = null,
            wifiOnly = _wifiOnly.value,
            createdAtMillis = existingEntity?.createdAtMillis ?: now,
            updatedAtMillis = now
        )
        launchResumableTask(entity, minAcceptableBytes = spec.minAcceptableBytes, llmSpec = spec, voiceSpec = null)
    }

    fun downloadVoiceModel(spec: OfflineVoiceModelSpec, priority: Int = 0) {
        if (activeJobs[spec.id]?.isActive == true) return
        val extractTarget = File(voskDir, spec.folderName)
        if (isValidVoskDirectory(extractTarget)) {
            refreshInstalledInventory()
            return
        }

        val zipTemp = File(voskDir, "${spec.zipFileName}.part")
        val existingBytes = if (zipTemp.exists()) zipTemp.length() else 0L
        val neededBytes = (spec.expectedSizeBytes - existingBytes).coerceAtLeast(0L)
        val storageErr = storageChecker?.invoke(voskDir, neededBytes)
            ?: DeviceHardwareEvaluator.checkFreeStorageForDownload(voskDir, neededBytes)
        if (storageErr != null) {
            publishImmediateFailure(spec.id, "VOICE", "${spec.languageName} Voice Pack", storageErr)
            return
        }

        val existingEntity = taskEntities[spec.id]
        val now = System.currentTimeMillis()
        val entity = DownloadTaskEntity(
            id = spec.id,
            kind = "VOICE",
            modelName = "${spec.languageName} Voice Pack",
            downloadUrl = spec.downloadUrl,
            destinationPath = extractTarget.absolutePath,
            partPath = zipTemp.absolutePath,
            status = DownloadStatus.NOT_STARTED.name,
            totalBytes = (existingEntity?.totalBytes ?: 0L).coerceAtLeast(spec.expectedSizeBytes),
            downloadedBytes = existingBytes,
            eTag = if (existingBytes > 0L) existingEntity?.eTag else null,
            lastModified = if (existingBytes > 0L) existingEntity?.lastModified else null,
            sha256 = spec.sha256,
            supportsRange = existingEntity?.supportsRange ?: true,
            priority = priority,
            speedBytesPerSec = 0L,
            etaSeconds = -1L,
            retryCount = 0,
            errorMessage = null,
            wifiOnly = _wifiOnly.value,
            createdAtMillis = existingEntity?.createdAtMillis ?: now,
            updatedAtMillis = now
        )
        launchResumableTask(
            entity = entity,
            minAcceptableBytes = (spec.expectedSizeBytes * 0.75).toLong().coerceAtLeast(1_024L),
            llmSpec = null,
            voiceSpec = spec
        )
    }

    private fun publishImmediateFailure(id: String, kind: String, title: String, message: String) {
        val now = System.currentTimeMillis()
        val failedEntity = DownloadTaskEntity(
            id = id,
            kind = kind,
            modelName = title,
            downloadUrl = "",
            destinationPath = "",
            partPath = "",
            status = DownloadStatus.FAILED.name,
            totalBytes = 0L,
            downloadedBytes = 0L,
            eTag = null,
            lastModified = null,
            sha256 = null,
            supportsRange = true,
            priority = 0,
            speedBytesPerSec = 0L,
            etaSeconds = -1L,
            retryCount = 0,
            errorMessage = message,
            wifiOnly = _wifiOnly.value,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        persistAndPublish(failedEntity)
    }

    fun pauseDownload(id: String) {
        controlSignals[id] = DownloadControlSignal.Pause
        val current = taskEntities[id]
        if (current != null && activeJobs[id]?.isActive != true) {
            val partLen = File(current.partPath).let { if (it.exists()) it.length() else current.downloadedBytes }
            persistAndPublish(
                current.copy(
                    status = DownloadStatus.PAUSED.name,
                    downloadedBytes = partLen,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    errorMessage = "Paused by user ($partLen B preserved)",
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
        }
    }

    fun pauseAllActiveForSystemSuspend() {
        activeJobs.keys.toList().forEach { id ->
            controlSignals[id] = DownloadControlSignal.WaitForInternet
        }
        ModelDownloadRecoveryWorker.scheduleWhenNetworkAvailable(appContext, _wifiOnly.value)
    }

    fun resumeDownload(id: String) {
        if (activeJobs[id]?.isActive == true) return
        val existing = taskEntities[id]
        if (existing == null && initJob.isActive) {
            scope.launch {
                initJob.join()
                resumeDownload(id)
            }
            return
        }
        val entity = existing ?: return
        controlSignals.remove(id)
        val llmSpec = LocalModelCatalog.findLlmById(id, _customModels.value) ?: registeredSpecs[id]
        val voiceSpec = LocalModelCatalog.offlineVoiceModels.firstOrNull { it.id == id }
        val minBytes = llmSpec?.minAcceptableBytes
            ?: voiceSpec?.let { (it.expectedSizeBytes * 0.75).toLong().coerceAtLeast(1_024L) }
            ?: 1_024L
        launchResumableTask(entity, minBytes, llmSpec, voiceSpec)
    }

    fun retryDownload(id: String) {
        resumeDownload(id)
    }

    fun setPriority(id: String, priority: Int) {
        val current = taskEntities[id] ?: return
        persistAndPublish(current.copy(priority = priority, updatedAtMillis = System.currentTimeMillis()))
    }

    fun cancelDownload(id: String) {
        controlSignals[id] = DownloadControlSignal.Cancel
        activeJobs[id]?.cancel()
        val entity = taskEntities[id]
        if (entity != null) {
            if (entity.partPath.isNotBlank()) runCatching { File(entity.partPath).delete() }
            persistAndPublish(
                entity.copy(
                    status = DownloadStatus.CANCELLED.name,
                    downloadedBytes = 0L,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    errorMessage = "Download cancelled",
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
        } else {
            updateDownloadState(
                id,
                DownloadTaskState(
                    id = id,
                    title = id,
                    status = DownloadStatus.CANCELLED,
                    message = "Download cancelled"
                )
            )
        }
    }

    fun recoverPendingDownloads(autoResumeWaiting: Boolean) {
        scope.launch {
            initJob.join()
            recoverPendingDownloadsInternal(autoResumeWaiting)
        }
    }

    private fun recoverPendingDownloadsInternal(autoResumeWaiting: Boolean) {
        val net = currentConnectivity()
        val permitted = ResumableDownloadEngine.isNetworkPermitted(net, _wifiOnly.value)
        val candidates = taskEntities.values
            .sortedWith(compareByDescending<DownloadTaskEntity> { it.priority }.thenBy { it.createdAtMillis })
            .filter {
                val status = runCatching { DownloadStatus.valueOf(it.status) }.getOrNull()
                status == DownloadStatus.WAITING_FOR_INTERNET ||
                    (autoResumeWaiting && (status == DownloadStatus.DOWNLOADING || status == DownloadStatus.RESUMING))
            }

        if (candidates.isEmpty()) return
        if (!permitted) {
            ModelDownloadRecoveryWorker.scheduleWhenNetworkAvailable(appContext, _wifiOnly.value)
            return
        }
        candidates.forEach { entity ->
            resumeDownload(entity.id)
        }
    }

    private fun launchResumableTask(
        entity: DownloadTaskEntity,
        minAcceptableBytes: Long,
        llmSpec: LocalLlmModelSpec?,
        voiceSpec: OfflineVoiceModelSpec?
    ) {
        if (activeJobs[entity.id]?.isActive == true) return
        controlSignals.remove(entity.id)
        persistAndPublish(entity)

        if (!ResumableDownloadEngine.isNetworkPermitted(currentConnectivity(), _wifiOnly.value)) {
            val partFile = File(entity.partPath)
            val savedBytes = if (partFile.exists()) partFile.length() else 0L
            persistAndPublish(
                entity.copy(
                    status = DownloadStatus.WAITING_FOR_INTERNET.name,
                    downloadedBytes = savedBytes,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    errorMessage = if (_wifiOnly.value && currentConnectivity().transport == NetworkTransport.CELLULAR) {
                        "Waiting for Wi-Fi (Wi-Fi Only mode enabled)"
                    } else {
                        "Waiting for internet connection"
                    },
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
            ModelDownloadRecoveryWorker.scheduleWhenNetworkAvailable(appContext, _wifiOnly.value)
            return
        }

        if (autoStartForegroundService) {
            ModelDownloadForegroundService.startMonitoring(appContext)
        }

        val job = scope.launch {
            val selfJob = currentCoroutineContext()[Job]
            val partFile = File(entity.partPath)
            val destFile = File(entity.destinationPath)
            var currentEntity = entity
            var lastDbSaveMs = 0L

            try {
                val transfer = engine.downloadWithResume(
                    url = currentEntity.downloadUrl,
                    partFile = partFile,
                    expectedBytes = currentEntity.totalBytes,
                    savedETag = currentEntity.eTag,
                    savedLastModified = currentEntity.lastModified,
                    wifiOnly = _wifiOnly.value,
                    networkProvider = { connectivityObserver?.refresh() ?: currentConnectivity() },
                    controlSignalProvider = { controlSignals[entity.id] },
                    onProgress = { status, bytesDownloaded, totalBytes, speed, eta, eTag, lastMod, supportsRange, msg ->
                        currentEntity = currentEntity.copy(
                            status = status.name,
                            downloadedBytes = bytesDownloaded,
                            totalBytes = totalBytes,
                            speedBytesPerSec = speed,
                            etaSeconds = eta,
                            eTag = eTag,
                            lastModified = lastMod,
                            supportsRange = supportsRange,
                            errorMessage = msg,
                            wifiOnly = _wifiOnly.value,
                            updatedAtMillis = System.currentTimeMillis()
                        )
                        taskEntities[entity.id] = currentEntity
                        updateDownloadState(entity.id, currentEntity.toUiState())
                        val now = System.currentTimeMillis()
                        if (now - lastDbSaveMs >= 1_500L) {
                            lastDbSaveMs = now
                            persistEntitySuspended(currentEntity)
                        }
                    }
                )

                // VERIFYING stage (size + magic header + SHA-256)
                currentEntity = currentEntity.copy(
                    status = DownloadStatus.VERIFYING.name,
                    downloadedBytes = transfer.bytesDownloaded,
                    totalBytes = transfer.totalBytes,
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    eTag = transfer.eTag,
                    lastModified = transfer.lastModified,
                    supportsRange = transfer.supportsRange,
                    errorMessage = "Verifying binary format & SHA-256 checksum…",
                    updatedAtMillis = System.currentTimeMillis()
                )
                persistAndPublishSuspended(currentEntity)

                val actualLen = if (partFile.exists()) partFile.length() else 0L
                val expectedExactBytes = (
                    llmSpec?.expectedSizeBytes?.takeIf { it > 0L }
                        ?: voiceSpec?.expectedSizeBytes?.takeIf { it > 0L }
                        ?: transfer.serverContentLength?.takeIf { it > 0L }
                        ?: currentEntity.totalBytes.takeIf { it > 0L }
                    )

                if (!partFile.exists() || actualLen < minAcceptableBytes) {
                    val isHtml = partFile.exists() && runCatching {
                        partFile.inputStream().use { ins ->
                            val buf = ByteArray(256)
                            val read = ins.read(buf)
                            LocalModelFormatValidator.looksLikeHtmlOrErrorPayload(buf, read)
                        }
                    }.getOrDefault(false)
                    if (isHtml || actualLen == 0L) {
                        partFile.delete()
                    }
                    throw IllegalStateException(
                        if (isHtml) {
                            "Download failed: server returned HTML/error payload instead of model binary (actual=$actualLen B, expected=${expectedExactBytes ?: minAcceptableBytes} B). Tap Retry for a fresh download."
                        } else {
                            "Incomplete download ($actualLen B < minimum $minAcceptableBytes B). Tap Retry to resume from byte $actualLen."
                        }
                    )
                }

                if (llmSpec != null && !llmSpec.isCustomImport && expectedExactBytes != null && actualLen != expectedExactBytes) {
                    val cause = if (actualLen < expectedExactBytes) {
                        "Truncated transfer ($actualLen B of $expectedExactBytes B)"
                    } else {
                        "Oversized/duplicate append ($actualLen B > $expectedExactBytes B)"
                    }
                    safeLogW(
                        "ModelDownloadManager",
                        "Size verification failed for ${llmSpec.id}: actual=$actualLen B, expected=$expectedExactBytes B, url=${currentEntity.downloadUrl}, eTag=${transfer.eTag}"
                    )
                    if (actualLen > expectedExactBytes) {
                        partFile.delete()
                        currentEntity = currentEntity.copy(eTag = null, lastModified = null)
                    }
                    throw IllegalStateException(
                        "$cause for ${llmSpec.name}. Tap Retry to ${if (actualLen > expectedExactBytes) "restart cleanly" else "resume remaining bytes"}."
                    )
                }

                if (llmSpec != null && !LocalModelFormatValidator.hasValidLiteRtLmHeader(partFile)) {
                    safeLogW(
                        "ModelDownloadManager",
                        "Invalid .litertlm header for ${llmSpec.id}: size=$actualLen B, url=${currentEntity.downloadUrl}, eTag=${transfer.eTag}"
                    )
                    partFile.delete()
                    currentEntity = currentEntity.copy(eTag = null, lastModified = null)
                    throw IllegalStateException(
                        "Corrupted response: file ($actualLen B) failed .litertlm binary header check (HTML error page or bad URL). Tap Retry to re-download."
                    )
                }
                if (voiceSpec != null && !LocalModelFormatValidator.hasValidZipHeader(partFile)) {
                    partFile.delete()
                    currentEntity = currentEntity.copy(eTag = null, lastModified = null)
                    throw IllegalStateException("Downloaded voice archive failed ZIP header validation.")
                }

                // Strictly trust verified catalog manifest SHA-256 — never trust CDN Xet hashes or downloaded bytes.
                val trustedExpectedSha = (llmSpec?.sha256 ?: voiceSpec?.sha256 ?: currentEntity.sha256)
                    ?.let { LocalModelFormatValidator.extractSha256IfHex(it) }
                val computedSha = if (!trustedExpectedSha.isNullOrBlank()) {
                    val actualSha = ResumableDownloadEngine.computeSha256(partFile)
                    if (!actualSha.equals(trustedExpectedSha, ignoreCase = true)) {
                        val sizeNote = if (expectedExactBytes != null && actualLen == expectedExactBytes) {
                            "Exact size matched ($actualLen B), pointing to manifest hash mismatch, mirror content change, or corrupt byte transfer."
                        } else {
                            "Size discrepancy: actual=$actualLen B, expected=${expectedExactBytes ?: "unknown"} B."
                        }
                        val diagnosis = "SHA-256 verification failed for ${currentEntity.modelName}. " +
                            "$sizeNote Expected=${trustedExpectedSha.take(12)}…, Actual=${actualSha.take(12)}…. " +
                            "Untrusted file rejected and never marked installed; tap Retry to re-download from byte 0."
                        safeLogW(
                            "ModelDownloadManager",
                            "$diagnosis Full expected=$trustedExpectedSha, actual=$actualSha, url=${currentEntity.downloadUrl}, eTag=${transfer.eTag}, lastMod=${transfer.lastModified}"
                        )
                        recordVerificationStatus(
                            modelId = currentEntity.id,
                            status = ModelVerificationStatus.CORRUPTED,
                            fileSize = actualLen,
                            sha256 = actualSha,
                            errorMessage = diagnosis
                        )
                        partFile.delete()
                        currentEntity = currentEntity.copy(
                            eTag = null,
                            lastModified = null,
                            downloadedBytes = 0L
                        )
                        throw IllegalStateException(diagnosis)
                    }
                    actualSha
                } else {
                    null
                }

                // INSTALLING_LOADING stage (hardware check + atomic move + real engine initialize/test)
                currentEntity = currentEntity.copy(
                    status = DownloadStatus.INSTALLING_LOADING.name,
                    errorMessage = if (voiceSpec != null) "Extracting offline voice pack…" else "Testing local LLM engine load & inference…",
                    updatedAtMillis = System.currentTimeMillis()
                )
                persistAndPublishSuspended(currentEntity)

                val finalSize: Long
                val readyMessage: String
                if (voiceSpec != null) {
                    if (destFile.exists()) destFile.deleteRecursively()
                    unzipSafely(partFile, voskDir)
                    partFile.delete()
                    if (!isValidVoskDirectory(destFile)) {
                        throw IllegalStateException("Voice pack extraction did not produce expected model directory.")
                    }
                    finalSize = folderSize(destFile)
                    readyMessage = "Offline speech pack ready"
                } else {
                    val backupFile = File(destFile.parentFile, "${destFile.name}.bak")
                    if (backupFile.exists()) backupFile.delete()
                    if (destFile.exists()) {
                        if (!destFile.renameTo(backupFile)) {
                            destFile.delete()
                        }
                    }
                    val promoted = partFile.renameTo(destFile) || run {
                        partFile.copyTo(destFile, overwrite = true)
                        partFile.delete()
                        true
                    }
                    if (!promoted || !destFile.exists()) {
                        if (backupFile.exists()) backupFile.renameTo(destFile)
                        throw IllegalStateException("Atomic model file installation failed.")
                    }
                    if (backupFile.exists()) backupFile.delete()
                    finalSize = destFile.length()
                    if (llmSpec != null) {
                        val hwProfile = runCatching { hardwareEvaluator?.invoke() ?: DeviceHardwareEvaluator.evaluate(appContext) }.getOrNull()
                        val compat = DeviceHardwareEvaluator.evaluateModelCompatibility(llmSpec, hwProfile)
                        if (!compat.isCompatible) {
                            recordVerificationStatus(
                                modelId = llmSpec.id,
                                status = ModelVerificationStatus.INCOMPATIBLE,
                                fileSize = finalSize,
                                sha256 = computedSha,
                                errorMessage = compat.blockingReason
                            )
                            throw IllegalStateException(
                                compat.blockingReason ?: "Model is incompatible with this device hardware."
                            )
                        }

                        val currentReadyHook = llmReadyHook
                        if (currentReadyHook != null) {
                            try {
                                currentReadyHook.invoke(llmSpec, destFile)
                                recordVerificationStatus(
                                    modelId = llmSpec.id,
                                    status = ModelVerificationStatus.VERIFIED_READY,
                                    fileSize = finalSize,
                                    sha256 = computedSha,
                                    backendTested = "LiteRT-LM",
                                    errorMessage = null
                                )
                                readyMessage = "Verified & ready for offline inference"
                            } catch (hookErr: Throwable) {
                                val msg = hookErr.localizedMessage ?: "Local LLM runtime verification failed."
                                recordVerificationStatus(
                                    modelId = llmSpec.id,
                                    status = ModelVerificationStatus.FAILED,
                                    fileSize = finalSize,
                                    sha256 = computedSha,
                                    errorMessage = msg
                                )
                                throw IllegalStateException("Model failed verification test: $msg", hookErr)
                            }
                        } else {
                            recordVerificationStatus(
                                modelId = llmSpec.id,
                                status = ModelVerificationStatus.DOWNLOADED_UNTESTED,
                                fileSize = finalSize,
                                sha256 = computedSha,
                                errorMessage = "Downloaded & checksum verified; tap Test Model to run inference verification"
                            )
                            readyMessage = "Downloaded & checksum verified (tap Test Model to verify runtime)"
                        }
                    } else {
                        readyMessage = "Ready"
                    }
                }

                refreshInstalledInventory()
                if (selfJob != null) {
                    activeJobs.remove(entity.id, selfJob)
                } else {
                    activeJobs.remove(entity.id)
                }
                controlSignals.remove(entity.id)
                currentEntity = currentEntity.copy(
                    status = DownloadStatus.COMPLETED.name,
                    downloadedBytes = finalSize,
                    totalBytes = finalSize,
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    errorMessage = readyMessage,
                    updatedAtMillis = System.currentTimeMillis()
                )
                persistAndPublishSuspended(currentEntity)
            } catch (e: ResumableDownloadEngine.PausedByControlException) {
                // Release job slot BEFORE publishing WAITING_FOR_INTERNET / PAUSED so rapid resume never gets dropped
                if (selfJob != null) {
                    activeJobs.remove(entity.id, selfJob)
                } else {
                    activeJobs.remove(entity.id)
                }
                controlSignals.remove(entity.id)
                // Preserve `.part` file unconditionally for Pause & Waiting for Internet!
                val preservedBytes = if (partFile.exists()) partFile.length() else currentEntity.downloadedBytes
                when (e.signal) {
                    DownloadControlSignal.Pause -> {
                        currentEntity = currentEntity.copy(
                            status = DownloadStatus.PAUSED.name,
                            downloadedBytes = preservedBytes,
                            speedBytesPerSec = 0L,
                            etaSeconds = -1L,
                            errorMessage = "Paused • $preservedBytes bytes saved",
                            updatedAtMillis = System.currentTimeMillis()
                        )
                        persistAndPublishSuspended(currentEntity)
                    }
                    DownloadControlSignal.WaitForInternet -> {
                        currentEntity = currentEntity.copy(
                            status = DownloadStatus.WAITING_FOR_INTERNET.name,
                            downloadedBytes = preservedBytes,
                            speedBytesPerSec = 0L,
                            etaSeconds = -1L,
                            errorMessage = if (_wifiOnly.value && currentConnectivity().transport == NetworkTransport.CELLULAR) {
                                "Waiting for Wi-Fi • $preservedBytes bytes preserved"
                            } else {
                                "Waiting for Internet • $preservedBytes bytes preserved"
                            },
                            updatedAtMillis = System.currentTimeMillis()
                        )
                        persistAndPublishSuspended(currentEntity)
                        if (ResumableDownloadEngine.isNetworkPermitted(currentConnectivity(), _wifiOnly.value)) {
                            resumeDownload(entity.id)
                        } else {
                            ModelDownloadRecoveryWorker.scheduleWhenNetworkAvailable(appContext, _wifiOnly.value)
                        }
                    }
                    DownloadControlSignal.Cancel -> {
                        partFile.delete()
                        currentEntity = currentEntity.copy(
                            status = DownloadStatus.CANCELLED.name,
                            downloadedBytes = 0L,
                            speedBytesPerSec = 0L,
                            etaSeconds = -1L,
                            errorMessage = "Download cancelled",
                            updatedAtMillis = System.currentTimeMillis()
                        )
                        persistAndPublishSuspended(currentEntity)
                    }
                }
            } catch (e: CancellationException) {
                val explicitCancel = controlSignals[entity.id] == DownloadControlSignal.Cancel
                if (selfJob != null) {
                    activeJobs.remove(entity.id, selfJob)
                } else {
                    activeJobs.remove(entity.id)
                }
                controlSignals.remove(entity.id)
                if (explicitCancel) {
                    partFile.delete()
                    currentEntity = currentEntity.copy(
                        status = DownloadStatus.CANCELLED.name,
                        downloadedBytes = 0L,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        errorMessage = "Download cancelled",
                        updatedAtMillis = System.currentTimeMillis()
                    )
                } else {
                    // Process/scope shutdown — NEVER delete partial bytes!
                    val preserved = if (partFile.exists()) partFile.length() else currentEntity.downloadedBytes
                    currentEntity = currentEntity.copy(
                        status = DownloadStatus.PAUSED.name,
                        downloadedBytes = preserved,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        errorMessage = "Paused • $preserved bytes preserved",
                        updatedAtMillis = System.currentTimeMillis()
                    )
                }
                persistAndPublishSuspended(currentEntity)
            } catch (e: Exception) {
                if (selfJob != null) {
                    activeJobs.remove(entity.id, selfJob)
                } else {
                    activeJobs.remove(entity.id)
                }
                controlSignals.remove(entity.id)
                // Keep `.part` bytes intact on network/transient errors so Retry resumes seamlessly!
                val preserved = if (partFile.exists()) partFile.length() else currentEntity.downloadedBytes
                currentEntity = currentEntity.copy(
                    status = DownloadStatus.FAILED.name,
                    downloadedBytes = preserved,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    retryCount = currentEntity.retryCount + 1,
                    errorMessage = e.localizedMessage ?: "Download failed (partial bytes preserved)",
                    updatedAtMillis = System.currentTimeMillis()
                )
                persistAndPublishSuspended(currentEntity)
                refreshInstalledInventory()
            } finally {
                if (selfJob != null) {
                    activeJobs.remove(entity.id, selfJob)
                }
                if (activeJobs[entity.id] == null) {
                    controlSignals.remove(entity.id)
                }
            }
        }
        activeJobs[entity.id] = job
    }

    suspend fun verifyAndTestModel(
        modelId: String,
        inferenceTestRunner: (suspend (LocalLlmModelSpec, File) -> Result<String>)? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val spec = LocalModelCatalog.findLlmById(modelId, _customModels.value)
            ?: registeredSpecs[modelId]
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown offline model ID: $modelId"))
        val file = resolveLlmFile(spec)
        if (!file.exists() || !file.isFile) {
            recordVerificationStatus(modelId, ModelVerificationStatus.FAILED, 0L, errorMessage = "Model file missing.")
            refreshInstalledInventory()
            return@withContext Result.failure(IllegalStateException("Model file not found on disk. Download or import it first."))
        }
        if (file.length() < spec.minAcceptableBytes || !LocalModelFormatValidator.hasValidLiteRtLmHeader(file)) {
            val msg = "Corrupted or truncated .litertlm file (${file.length()} B). Delete and re-download."
            recordVerificationStatus(modelId, ModelVerificationStatus.CORRUPTED, file.length(), errorMessage = msg)
            refreshInstalledInventory()
            return@withContext Result.failure(IllegalStateException(msg))
        }
        val expectedSha = spec.sha256
        val actualSha = if (!expectedSha.isNullOrBlank()) {
            val hash = ResumableDownloadEngine.computeSha256(file)
            if (!hash.equals(expectedSha, ignoreCase = true)) {
                val msg = "SHA-256 checksum mismatch. File is corrupted; delete and re-download."
                recordVerificationStatus(modelId, ModelVerificationStatus.CORRUPTED, file.length(), hash, errorMessage = msg)
                refreshInstalledInventory()
                return@withContext Result.failure(IllegalStateException(msg))
            }
            hash
        } else {
            null
        }

        val hwProfile = runCatching { hardwareEvaluator?.invoke() ?: DeviceHardwareEvaluator.evaluate(appContext) }.getOrNull()
        val compat = DeviceHardwareEvaluator.evaluateModelCompatibility(spec, hwProfile)
        if (!compat.isCompatible) {
            val msg = compat.blockingReason ?: "Incompatible device hardware."
            recordVerificationStatus(modelId, ModelVerificationStatus.INCOMPATIBLE, file.length(), actualSha, errorMessage = msg)
            refreshInstalledInventory()
            return@withContext Result.failure(IllegalStateException(msg))
        }

        val currentReadyHook = llmReadyHook
        val testResult = when {
            inferenceTestRunner != null -> inferenceTestRunner.invoke(spec, file)
            currentReadyHook != null -> runCatching {
                currentReadyHook.invoke(spec, file)
                "Verified inference on LiteRT-LM"
            }
            else -> Result.failure(IllegalStateException("Offline inference engine unavailable in this context."))
        }

        return@withContext testResult.fold(
            onSuccess = { summary ->
                val cleanSummary = summary.trim()
                if (cleanSummary.isEmpty()) {
                    val emptyMsg = "Model initialized but returned empty inference output — not marked verified."
                    recordVerificationStatus(
                        modelId = modelId,
                        status = ModelVerificationStatus.FAILED,
                        fileSize = file.length(),
                        sha256 = actualSha,
                        errorMessage = emptyMsg
                    )
                    refreshInstalledInventory()
                    Result.failure(IllegalStateException(emptyMsg))
                } else {
                    recordVerificationStatus(
                        modelId = modelId,
                        status = ModelVerificationStatus.VERIFIED_READY,
                        fileSize = file.length(),
                        sha256 = actualSha,
                        backendTested = "LiteRT-LM",
                        errorMessage = cleanSummary
                    )
                    refreshInstalledInventory()
                    Result.success(cleanSummary)
                }
            },
            onFailure = { err ->
                val msg = err.localizedMessage ?: "Model failed runtime inference test."
                recordVerificationStatus(
                    modelId = modelId,
                    status = ModelVerificationStatus.FAILED,
                    fileSize = file.length(),
                    sha256 = actualSha,
                    errorMessage = msg
                )
                refreshInstalledInventory()
                Result.failure(IllegalStateException(msg, err))
            }
        )
    }

    fun prepareExportModelUri(context: Context, modelId: String): Result<Pair<File, Uri>> = runCatching {
        val spec = LocalModelCatalog.findLlmById(modelId, _customModels.value)
            ?: registeredSpecs[modelId]
            ?: throw IllegalArgumentException("Model $modelId not found.")
        val file = resolveLlmFile(spec).canonicalFile
        val rootCanonical = llmDir.canonicalFile
        if (!file.path.startsWith(rootCanonical.path + File.separator)) {
            throw SecurityException("Model file path outside protected app storage.")
        }
        if (!file.exists() || !file.isFile || !LocalModelFormatValidator.hasValidLiteRtLmHeader(file)) {
            throw IllegalStateException("Cannot export missing or corrupted .litertlm model file.")
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        file to uri
    }

    suspend fun importLocalLlmUri(uri: Uri): Result<LocalLlmModelSpec> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = appContext.contentResolver
            var displayName = "custom_model.litertlm"
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                }
            }
            if (!displayName.lowercase().endsWith(".litertlm")) {
                throw IllegalArgumentException("Please select a valid .litertlm model file.")
            }

            val id = "custom-${UUID.randomUUID().toString().take(8)}"
            val safeFileName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val destFile = File(importedDir, "${id}_$safeFileName")
            val tempFile = File(importedDir, "${id}_$safeFileName.tmp")
            val canonicalRoot = importedDir.canonicalFile
            if (!destFile.canonicalFile.path.startsWith(canonicalRoot.path + File.separator)) {
                throw SecurityException("Unsafe target filename for imported model.")
            }

            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var read = input.read(buffer)
                    while (read != -1) {
                        output.write(buffer, 0, read)
                        read = input.read(buffer)
                    }
                    output.flush()
                }
            } ?: throw IllegalStateException("Unable to read selected model file.")

            if (tempFile.length() < 1_024L || !LocalModelFormatValidator.hasValidLiteRtLmHeader(tempFile)) {
                tempFile.delete()
                throw IllegalArgumentException("Selected file is corrupted or not a valid binary .litertlm container.")
            }
            if (!tempFile.renameTo(destFile)) {
                tempFile.copyTo(destFile, overwrite = true)
                tempFile.delete()
            }

            val spec = LocalLlmModelSpec(
                id = id,
                name = displayName.removeSuffix(".litertlm"),
                fileName = destFile.name,
                downloadUrl = "",
                expectedSizeBytes = destFile.length(),
                minRamGb = 4.0,
                quantization = "User Imported (.litertlm)",
                description = "Locally imported LiteRT-LM model stored securely in app-private storage.",
                strongLanguages = listOf("Depends on model card"),
                bestEffortLanguages = listOf("Check model card"),
                isCustomImport = true,
                customAbsolutePath = destFile.absolutePath
            )
            val updated = _customModels.value + spec
            writeImportedMetadata(updated)

            val currentReadyHook = llmReadyHook
            if (currentReadyHook != null) {
                try {
                    currentReadyHook.invoke(spec, destFile)
                    recordVerificationStatus(
                        modelId = id,
                        status = ModelVerificationStatus.VERIFIED_READY,
                        fileSize = destFile.length(),
                        backendTested = "LiteRT-LM"
                    )
                } catch (e: Throwable) {
                    recordVerificationStatus(
                        modelId = id,
                        status = ModelVerificationStatus.FAILED,
                        fileSize = destFile.length(),
                        errorMessage = e.localizedMessage ?: "Imported model failed LiteRT-LM inference check."
                    )
                }
            }

            refreshInstalledInventory()
            spec
        }
    }

    fun deleteLlmModel(modelId: String) {
        cancelDownload(modelId)
        val spec = LocalModelCatalog.findLlmById(modelId, _customModels.value)
            ?: registeredSpecs.remove(modelId)
            ?: return
        registeredSpecs.remove(modelId)
        val file = resolveLlmFile(spec)
        if (file.exists()) file.delete()
        File(llmDir, "${spec.fileName}.part").delete()
        if (spec.isCustomImport) {
            writeImportedMetadata(_customModels.value.filterNot { it.id == modelId })
        }
        val records = readVerificationRecords().toMutableMap()
        if (records.remove(modelId) != null) {
            writeVerificationRecords(records)
            _verificationRecords.value = records
        }
        taskEntities.remove(modelId)
        scope.launch { db?.downloadTaskDao()?.deleteById(modelId) }
        _downloads.value = _downloads.value - modelId
        refreshInstalledInventory()
    }

    fun deleteVoiceModel(voiceId: String) {
        cancelDownload(voiceId)
        val spec = LocalModelCatalog.offlineVoiceModels.firstOrNull { it.id == voiceId } ?: return
        val dir = File(voskDir, spec.folderName)
        if (dir.exists()) dir.deleteRecursively()
        File(voskDir, "${spec.zipFileName}.part").delete()
        taskEntities.remove(voiceId)
        scope.launch { db?.downloadTaskDao()?.deleteById(voiceId) }
        _downloads.value = _downloads.value - voiceId
        refreshInstalledInventory()
    }

    private fun resolveLlmFile(spec: LocalLlmModelSpec): File {
        val customPath = spec.customAbsolutePath
        return if (spec.isCustomImport && !customPath.isNullOrBlank()) {
            File(customPath)
        } else {
            File(llmDir, spec.fileName)
        }
    }

    private fun recordVerificationStatus(
        modelId: String,
        status: ModelVerificationStatus,
        fileSize: Long,
        sha256: String? = null,
        backendTested: String? = null,
        errorMessage: String? = null
    ) {
        val updated = readVerificationRecords().toMutableMap()
        updated[modelId] = ModelVerificationRecord(
            modelId = modelId,
            status = status,
            fileSizeBytes = fileSize,
            sha256 = sha256,
            backendTested = backendTested,
            verifiedAtMillis = System.currentTimeMillis(),
            errorMessage = errorMessage
        )
        writeVerificationRecords(updated)
        _verificationRecords.value = updated
    }

    private fun readVerificationRecords(): Map<String, ModelVerificationRecord> {
        if (!verificationIndexFile.exists()) return emptyMap()
        return runCatching {
            val root = JSONObject(verificationIndexFile.readText())
            val out = mutableMapOf<String, ModelVerificationRecord>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val obj = root.optJSONObject(id) ?: continue
                val status = runCatching {
                    ModelVerificationStatus.valueOf(obj.getString("status"))
                }.getOrDefault(ModelVerificationStatus.DOWNLOADED_UNTESTED)
                out[id] = ModelVerificationRecord(
                    modelId = id,
                    status = status,
                    fileSizeBytes = obj.optLong("fileSizeBytes", 0L),
                    sha256 = obj.optString("sha256").takeIf { it.isNotBlank() },
                    backendTested = obj.optString("backendTested").takeIf { it.isNotBlank() },
                    verifiedAtMillis = obj.optLong("verifiedAtMillis", 0L),
                    errorMessage = obj.optString("errorMessage").takeIf { it.isNotBlank() }
                )
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun writeVerificationRecords(records: Map<String, ModelVerificationRecord>) {
        runCatching {
            val root = JSONObject()
            records.forEach { (id, rec) ->
                root.put(
                    id,
                    JSONObject().apply {
                        put("status", rec.status.name)
                        put("fileSizeBytes", rec.fileSizeBytes)
                        put("sha256", rec.sha256.orEmpty())
                        put("backendTested", rec.backendTested.orEmpty())
                        put("verifiedAtMillis", rec.verifiedAtMillis)
                        put("errorMessage", rec.errorMessage.orEmpty())
                    }
                )
            }
            val tmp = File(llmDir, "verified_models.json.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(verificationIndexFile)) {
                tmp.copyTo(verificationIndexFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun persistAndPublish(entity: DownloadTaskEntity) {
        taskEntities[entity.id] = entity
        updateDownloadState(entity.id, entity.toUiState())
        scope.launch {
            persistEntitySuspended(entity)
        }
    }

    private suspend fun persistAndPublishSuspended(entity: DownloadTaskEntity) {
        taskEntities[entity.id] = entity
        updateDownloadState(entity.id, entity.toUiState())
        persistEntitySuspended(entity)
    }

    private suspend fun persistEntitySuspended(entity: DownloadTaskEntity) {
        val dao = db?.downloadTaskDao() ?: return
        persistMutex.withLock {
            runCatching { dao.upsert(entity) }
                .onFailure { safeLogW("ModelDownloadManager", "Failed to persist download state", it) }
        }
    }

    private fun DownloadTaskEntity.toUiState(): DownloadTaskState {
        val parsedStatus = runCatching { DownloadStatus.valueOf(status) }
            .getOrDefault(DownloadStatus.NOT_STARTED)
        return DownloadTaskState(
            id = id,
            kind = kind,
            title = modelName,
            status = parsedStatus,
            bytesDownloaded = downloadedBytes,
            totalBytes = totalBytes,
            speedBytesPerSec = speedBytesPerSec,
            etaSeconds = etaSeconds,
            priority = priority,
            wifiOnly = wifiOnly,
            supportsRange = supportsRange,
            eTag = eTag,
            message = errorMessage
        )
    }

    private fun unzipSafely(zipFile: File, destinationRoot: File) {
        val canonicalRoot = destinationRoot.canonicalFile
        ZipInputStream(zipFile.inputStream()).use { zis ->
            var entry = zis.nextEntry
            val buffer = ByteArray(16 * 1024)
            while (entry != null) {
                val outFile = File(canonicalRoot, entry.name)
                val canonicalOut = outFile.canonicalFile
                if (!canonicalOut.path.startsWith(canonicalRoot.path + File.separator)) {
                    throw SecurityException("Blocked unsafe zip entry path: ${entry.name}")
                }
                if (entry.isDirectory) {
                    canonicalOut.mkdirs()
                } else {
                    canonicalOut.parentFile?.mkdirs()
                    FileOutputStream(canonicalOut).use { fos ->
                        var count = zis.read(buffer)
                        while (count != -1) {
                            fos.write(buffer, 0, count)
                            count = zis.read(buffer)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun isValidVoskDirectory(dir: File): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        val files = dir.listFiles() ?: return false
        return files.isNotEmpty()
    }

    private fun folderSize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun updateDownloadState(id: String, state: DownloadTaskState) {
        _downloads.value = _downloads.value + (id to state)
    }

    private fun readImportedMetadata(): List<LocalLlmModelSpec> {
        if (!importedIndexFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(importedIndexFile.readText())
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val path = obj.optString("customAbsolutePath")
                if (path.isBlank() || !File(path).exists()) return@mapNotNull null
                LocalLlmModelSpec(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    fileName = obj.getString("fileName"),
                    downloadUrl = "",
                    expectedSizeBytes = obj.optLong("expectedSizeBytes", File(path).length()),
                    minRamGb = 4.0,
                    quantization = obj.optString("quantization", "User Imported (.litertlm)"),
                    description = obj.optString("description", "User imported local model"),
                    strongLanguages = listOf("Model dependent"),
                    bestEffortLanguages = listOf("Check model card"),
                    isCustomImport = true,
                    customAbsolutePath = path
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writeImportedMetadata(models: List<LocalLlmModelSpec>) {
        runCatching {
            val arr = JSONArray()
            models.forEach { m ->
                arr.put(
                    JSONObject().apply {
                        put("id", m.id)
                        put("name", m.name)
                        put("fileName", m.fileName)
                        put("expectedSizeBytes", m.expectedSizeBytes)
                        put("quantization", m.quantization)
                        put("description", m.description)
                        put("customAbsolutePath", m.customAbsolutePath.orEmpty())
                    }
                )
            }
            val tmp = File(llmDir, "imported_models.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(importedIndexFile)) {
                tmp.copyTo(importedIndexFile, overwrite = true)
                tmp.delete()
            }
        }
    }
}
