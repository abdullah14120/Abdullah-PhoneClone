package com.abdullah.phoneclone.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.abdullah.phoneclone.core.ble.BleQuickSetupManager
import com.abdullah.phoneclone.core.ble.NearbyBlePeer
import com.abdullah.phoneclone.core.data.DefaultSmsRoleHelper
import com.abdullah.phoneclone.core.data.LocalDataSourceProvider
import com.abdullah.phoneclone.core.engine.CloneFinalReport
import com.abdullah.phoneclone.core.engine.CloneOrchestrator
import com.abdullah.phoneclone.core.installer.AppInstaller
import com.abdullah.phoneclone.core.installer.InstallOutcome
import com.abdullah.phoneclone.core.network.HotspotManager
import com.abdullah.phoneclone.core.network.HotspotState
import com.abdullah.phoneclone.core.network.NetworkUtils
import com.abdullah.phoneclone.core.network.TransferForegroundService
import com.abdullah.phoneclone.core.network.WifiConnectState
import com.abdullah.phoneclone.core.network.WifiConnector
import com.abdullah.phoneclone.core.prefs.AppPreferences
import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.DeviceSummary
import com.abdullah.phoneclone.core.protocol.TransferProgressState
import com.abdullah.phoneclone.core.qr.QrCodeGenerator
import com.abdullah.phoneclone.core.qr.QrPayload
import com.abdullah.phoneclone.core.resume.TransferCheckpoint
import com.abdullah.phoneclone.core.resume.TransferCheckpointStore
import com.abdullah.phoneclone.core.resume.TransferHistoryRecord
import com.abdullah.phoneclone.core.server.CloneHttpServer
import com.abdullah.phoneclone.core.server.CloneTransferClient
import com.abdullah.phoneclone.core.usb.UsbAoaManager
import com.abdullah.phoneclone.core.usb.UsbBridgeState
import com.abdullah.phoneclone.core.usb.UsbLinkState
import com.abdullah.phoneclone.core.usb.UsbTcpBridge
import com.abdullah.phoneclone.core.storage.ExternalBackupEngine
import com.abdullah.phoneclone.core.storage.ExternalBackupInfo
import com.abdullah.phoneclone.core.storage.ExternalOperationMode
import com.abdullah.phoneclone.core.storage.ExternalStorageBus
import com.abdullah.phoneclone.core.storage.ExternalStorageManager
import com.abdullah.phoneclone.core.storage.ExternalVolumeInfo
import com.abdullah.phoneclone.core.usb.UsbTransport
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppRole { NONE, SENDER, RECEIVER }

enum class ConnectionMode { WIFI, USB }

enum class ScreenRoute {
    HOME,
    HISTORY,
    EXTERNAL_STORAGE,
    SENDER_WAIT,
    RECEIVER_SCAN,
    USB_CONNECT,
    RECEIVER_PICKER,
    TRANSFER_PROGRESS,
    COMPLETION_REPORT
}

enum class AppInstallStatus { PENDING, INSTALLING, INSTALLED, FAILED }

data class AppInstallUiItem(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val sizeBytes: Long,
    val isSplitApk: Boolean,
    val status: AppInstallStatus = AppInstallStatus.PENDING,
    val errorReason: String? = null
)

data class PhoneCloneUiState(
    val currentScreen: ScreenRoute = ScreenRoute.HOME,
    val role: AppRole = AppRole.NONE,
    val connectionMode: ConnectionMode = ConnectionMode.WIFI,
    val isDarkTheme: Boolean = true,
    val isVpnWarningVisible: Boolean = false,

    // Wi-Fi Sender
    val hotspotState: HotspotState = HotspotState.Idle,
    val qrPayload: QrPayload? = null,
    val qrBitmap: Bitmap? = null,
    val isPasswordVisible: Boolean = false,
    val isBleAdvertising: Boolean = false,
    val nearbyBlePeers: List<NearbyBlePeer> = emptyList(),
    val isBleConnecting: Boolean = false,

    // USB-C
    val usbLinkState: UsbLinkState = UsbLinkState.WaitingForCable,
    val usbBridgeState: UsbBridgeState = UsbBridgeState.Idle,

    // Receiver
    val wifiConnectState: WifiConnectState = WifiConnectState.Idle,
    val activeConnectionHostIp: String = "",
    val activeConnectionPort: Int = CloneHttpServer.DEFAULT_PORT,
    val activeConnectionToken: String = "",
    val isLoadingCatalog: Boolean = false,
    val connectionError: String? = null,
    val remoteSummary: DeviceSummary? = null,
    val remoteApps: List<AppCatalogItem> = emptyList(),
    val selectedCategories: Set<DataCategory> = setOf(
        DataCategory.CONTACTS,
        DataCategory.SMS,
        DataCategory.CALL_LOGS,
        DataCategory.IMAGES,
        DataCategory.VIDEOS,
        DataCategory.AUDIO,
        DataCategory.DOCUMENTS,
        DataCategory.APPS
    ),
    val selectedAppPackages: Set<String> = emptySet(),
    val receiverFreeBytes: Long = 0L,

    // Smart Resume, Incremental Sync & History (Room)
    val resumableCheckpoint: TransferCheckpoint? = null,
    val skipExistingDuplicates: Boolean = true,
    val historyRecords: List<TransferHistoryRecord> = emptyList(),

    // External Storage (SD Card / USB OTG)
    val externalVolumes: List<ExternalVolumeInfo> = emptyList(),
    val selectedExternalVolume: ExternalVolumeInfo? = null,
    val externalBackups: List<ExternalBackupInfo> = emptyList(),
    val isScanningExternalStorage: Boolean = false,
    val externalOperationMode: ExternalOperationMode = ExternalOperationMode.NONE,
    val activeExternalRestoreBackup: ExternalBackupInfo? = null,

    // Default SMS Role (persisted in DataStore)
    val previousDefaultSmsPackage: String? = null,
    val shouldPromptRestoreSmsApp: Boolean = false,
    val isCurrentlyDefaultSmsApp: Boolean = false,

    // Transfer Progress
    val transferProgress: TransferProgressState = TransferProgressState(),

    // Report & App Install
    val finalReport: CloneFinalReport? = null,
    val appInstallQueue: List<AppInstallUiItem> = emptyList(),
    val isBatchInstalling: Boolean = false
)

class PhoneCloneViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val hotspotManager = HotspotManager(appContext)
    private val wifiConnector = WifiConnector(appContext)
    private val usbAoaManager = UsbAoaManager(appContext)
    private val bleQuickSetup = BleQuickSetupManager(appContext)
    private val checkpointStore = TransferCheckpointStore(appContext)
    private val preferences = AppPreferences(appContext)
    private val externalStorageManager = ExternalStorageManager(appContext)
    private val externalBackupEngine = ExternalBackupEngine(appContext)
    private val standaloneAppInstaller = AppInstaller(appContext)
    private val externalCancelFlag = AtomicBoolean(false)

    private var httpServer: CloneHttpServer? = null
    private var transferClient: CloneTransferClient? = null
    private var orchestrator: CloneOrchestrator? = null
    private var usbBridge: UsbTcpBridge? = null

    private var hotspotObserverJob: Job? = null
    private var serverProgressJob: Job? = null
    private var wifiObserverJob: Job? = null
    private var clientProgressJob: Job? = null
    private var activeTransferJob: Job? = null
    private var usbObserverJob: Job? = null
    private var usbBridgeObserverJob: Job? = null

    private var senderTransferStartedAtMs: Long = 0L
    private var senderHistoryLogged: Boolean = false

    private val _uiState = MutableStateFlow(
        PhoneCloneUiState(
            isVpnWarningVisible = NetworkUtils.isVpnActive(appContext),
            isCurrentlyDefaultSmsApp = DefaultSmsRoleHelper.isDefaultSmsApp(appContext),
            receiverFreeBytes = queryFreeStorageBytes()
        )
    )
    val uiState: StateFlow<PhoneCloneUiState> = _uiState.asStateFlow()

    init {
        // استرجاع تفضيلات DataStore بشكل مستمر
        viewModelScope.launch {
            preferences.prefsFlow.collect { prefs ->
                val mode = runCatching { ConnectionMode.valueOf(prefs.connectionModeName) }
                    .getOrDefault(ConnectionMode.WIFI)
                _uiState.update { state ->
                    state.copy(
                        isDarkTheme = prefs.isDarkTheme,
                        connectionMode = if (state.currentScreen == ScreenRoute.HOME) mode else state.connectionMode,
                        skipExistingDuplicates = prefs.skipExistingDuplicates,
                        previousDefaultSmsPackage = prefs.previousDefaultSmsPackage,
                        shouldPromptRestoreSmsApp = prefs.pendingRestoreSmsApp &&
                            DefaultSmsRoleHelper.isDefaultSmsApp(appContext)
                    )
                }
            }
        }

        // مراقبة سجل النقل من Room SQLite
        viewModelScope.launch {
            checkpointStore.observeHistory().collect { records ->
                _uiState.update { it.copy(historyRecords = records) }
            }
        }

        // مراقبة بث واكتشاف BLE القريب
        viewModelScope.launch {
            bleQuickSetup.isAdvertising.collect { adv ->
                _uiState.update { it.copy(isBleAdvertising = adv) }
            }
        }
        viewModelScope.launch {
            bleQuickSetup.nearbyPeers.collect { peers ->
                _uiState.update { it.copy(nearbyBlePeers = peers) }
            }
        }

        // الاستماع لتركيب أو إزالة بطاقة SD / فلاشة OTG أثناء فتح شاشة التخزين الخارجي
        viewModelScope.launch {
            ExternalStorageBus.changes.collect {
                if (_uiState.value.currentScreen == ScreenRoute.EXTERNAL_STORAGE) {
                    delay(500L)
                    refreshExternalStorage()
                }
            }
        }

        // تنظيف العناصر المنتهية الصلاحية في الخلفية
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { checkpointStore.pruneExpired() }
        }
    }

    fun toggleTheme() {
        val next = !_uiState.value.isDarkTheme
        _uiState.update { it.copy(isDarkTheme = next) }
        viewModelScope.launch { preferences.setDarkTheme(next) }
    }

    fun selectConnectionMode(mode: ConnectionMode) {
        _uiState.update { it.copy(connectionMode = mode) }
        viewModelScope.launch { preferences.setConnectionMode(mode.name) }
    }

    fun toggleSkipDuplicates() {
        val next = !_uiState.value.skipExistingDuplicates
        _uiState.update { it.copy(skipExistingDuplicates = next) }
        viewModelScope.launch { preferences.setSkipDuplicates(next) }
    }

    fun openHistory() {
        _uiState.update { it.copy(currentScreen = ScreenRoute.HISTORY) }
    }

    // ==================== External Storage (SD Card / USB OTG) ====================

    fun openExternalStorage() {
        cleanupSession()
        _uiState.update {
            it.copy(
                currentScreen = ScreenRoute.EXTERNAL_STORAGE,
                role = AppRole.NONE,
                externalOperationMode = ExternalOperationMode.NONE,
                activeExternalRestoreBackup = null,
                remoteSummary = null,
                remoteApps = emptyList(),
                finalReport = null,
                appInstallQueue = emptyList(),
                transferProgress = TransferProgressState()
            )
        }
        externalStorageManager.registerVolumeMonitor {
            if (_uiState.value.currentScreen == ScreenRoute.EXTERNAL_STORAGE) {
                viewModelScope.launch {
                    delay(500L)
                    refreshExternalStorage()
                }
            }
        }
        refreshExternalStorage()
    }

    fun refreshExternalStorage() {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isScanningExternalStorage = true) }
            val volumes = externalStorageManager.listRemovableVolumes()
            val prevSelectedId = _uiState.value.selectedExternalVolume?.id
            val selected = volumes.firstOrNull { it.id == prevSelectedId } ?: volumes.firstOrNull()
            val backups = selected?.let { externalStorageManager.scanBackups(it) }.orEmpty()
            _uiState.update {
                it.copy(
                    externalVolumes = volumes,
                    selectedExternalVolume = selected,
                    externalBackups = backups,
                    isScanningExternalStorage = false
                )
            }
        }
    }

    fun selectExternalVolume(volume: ExternalVolumeInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update {
                it.copy(
                    selectedExternalVolume = volume,
                    isScanningExternalStorage = true
                )
            }
            val backups = externalStorageManager.scanBackups(volume)
            _uiState.update {
                it.copy(
                    externalBackups = backups,
                    isScanningExternalStorage = false
                )
            }
        }
    }

    fun prepareExternalBackupPicker() {
        val volume = _uiState.value.selectedExternalVolume ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isScanningExternalStorage = true) }
            val localSource = LocalDataSourceProvider(appContext)
            val summary = localSource.getDeviceSummary()
            val apps = localSource.getAppCatalog()
            val nonEmpty = summary.categories.filter { it.itemCount > 0 }.map { it.category }.toSet()

            _uiState.update {
                it.copy(
                    isScanningExternalStorage = false,
                    role = AppRole.SENDER,
                    externalOperationMode = ExternalOperationMode.BACKUP,
                    activeExternalRestoreBackup = null,
                    activeConnectionHostIp = "",
                    activeConnectionToken = "",
                    remoteSummary = summary,
                    remoteApps = apps,
                    resumableCheckpoint = null,
                    selectedCategories = nonEmpty,
                    selectedAppPackages = apps.map { app -> app.packageName }.toSet(),
                    receiverFreeBytes = volume.freeBytes,
                    currentScreen = ScreenRoute.RECEIVER_PICKER
                )
            }
        }
    }

    fun prepareExternalRestorePicker(backup: ExternalBackupInfo) {
        val summary = backup.manifest.toDeviceSummary(
            volumeTotalBytes = backup.volume.totalBytes,
            volumeFreeBytes = backup.volume.freeBytes
        )
        val apps = backup.manifest.apps
        val nonEmpty = summary.categories.filter { it.itemCount > 0 }.map { it.category }.toSet()

        _uiState.update {
            it.copy(
                role = AppRole.RECEIVER,
                externalOperationMode = ExternalOperationMode.RESTORE,
                activeExternalRestoreBackup = backup,
                activeConnectionHostIp = "",
                activeConnectionToken = "",
                remoteSummary = summary,
                remoteApps = apps,
                resumableCheckpoint = null,
                selectedCategories = nonEmpty,
                selectedAppPackages = apps.map { app -> app.packageName }.toSet(),
                receiverFreeBytes = queryFreeStorageBytes(),
                currentScreen = ScreenRoute.RECEIVER_PICKER
            )
        }
    }

    fun deleteExternalBackup(backup: ExternalBackupInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            externalStorageManager.deleteBackup(backup)
            refreshExternalStorage()
        }
    }

    fun deleteHistoryRecord(sessionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            checkpointStore.deleteHistoryItem(sessionId)
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            checkpointStore.clearAllHistory()
        }
    }

    fun refreshEnvironmentChecks() {
        val isDefaultSms = DefaultSmsRoleHelper.isDefaultSmsApp(appContext)
        if (!isDefaultSms && _uiState.value.shouldPromptRestoreSmsApp) {
            viewModelScope.launch { preferences.setPendingRestoreSmsApp(false) }
        }
        _uiState.update {
            it.copy(
                isVpnWarningVisible = NetworkUtils.isVpnActive(appContext),
                isCurrentlyDefaultSmsApp = isDefaultSms,
                shouldPromptRestoreSmsApp = it.shouldPromptRestoreSmsApp && isDefaultSms,
                receiverFreeBytes = queryFreeStorageBytes()
            )
        }
    }

    fun togglePasswordVisibility() {
        _uiState.update { it.copy(isPasswordVisible = !it.isPasswordVisible) }
    }

    // ==================== Wi-Fi Sender ====================

    fun startSenderFlow() {
        cleanupSession()
        senderTransferStartedAtMs = 0L
        senderHistoryLogged = false

        _uiState.update {
            it.copy(
                role = AppRole.SENDER,
                connectionMode = ConnectionMode.WIFI,
                currentScreen = ScreenRoute.SENDER_WAIT,
                hotspotState = HotspotState.Starting,
                qrPayload = null,
                qrBitmap = null,
                transferProgress = TransferProgressState()
            )
        }

        hotspotObserverJob?.cancel()
        hotspotObserverJob = viewModelScope.launch {
            hotspotManager.state.collect { hsState ->
                _uiState.update { it.copy(hotspotState = hsState) }
                if (hsState is HotspotState.Running && httpServer == null) {
                    launchServerAndGenerateQr(hsState)
                }
            }
        }
        hotspotManager.startHotspot()
    }

    private suspend fun launchServerAndGenerateQr(hsState: HotspotState.Running) {
        withContext(Dispatchers.IO) {
            try {
                val token = QrPayload.generateToken()
                val dataSource = LocalDataSourceProvider(appContext)
                val server = CloneHttpServer(dataSource = dataSource, sessionToken = token)
                val boundPort = server.start()
                httpServer = server

                val payload = QrPayload(
                    ssid = hsState.ssid,
                    password = hsState.password,
                    port = boundPort,
                    hostIp = hsState.hostIp,
                    token = token,
                    frequency = hsState.frequency,
                    lanIp = hsState.lanIp,
                    isWifiDirect = hsState.isWifiDirect
                )
                val qrBitmap = QrCodeGenerator.generate(payload.encode(), sizePx = 760)
                    ?: error("QR generation failed")

                _uiState.update {
                    it.copy(
                        qrPayload = payload,
                        qrBitmap = qrBitmap
                    )
                }
                bleQuickSetup.startSenderBeacon(payload)
                observeServerProgress(server)
            } catch (e: Exception) {
                Log.e(TAG, "Failed starting HTTP server or generating QR", e)
                runCatching { httpServer?.stop() }
                httpServer = null
                _uiState.update {
                    it.copy(
                        hotspotState = HotspotState.Error(
                            reasonCode = HotspotManager.REASON_UNKNOWN,
                            message = "تعذّر تشغيل خادم النقل"
                        )
                    )
                }
            }
        }
    }

    private fun observeServerProgress(server: CloneHttpServer) {
        serverProgressJob?.cancel()
        serverProgressJob = viewModelScope.launch {
            server.progressState.collect { progress ->
                if (progress.isRunning && senderTransferStartedAtMs == 0L) {
                    senderTransferStartedAtMs = SystemClock.elapsedRealtime()
                    senderHistoryLogged = false
                    bleQuickSetup.stopSenderBeacon()
                }

                _uiState.update { state ->
                    val nextScreen = when {
                        progress.isCompleted -> ScreenRoute.COMPLETION_REPORT
                        progress.isRunning -> ScreenRoute.TRANSFER_PROGRESS
                        else -> state.currentScreen
                    }
                    state.copy(
                        transferProgress = progress,
                        currentScreen = nextScreen
                    )
                }

                if (progress.isRunning) {
                    TransferForegroundService.updateProgress(
                        context = appContext,
                        title = "إرسال البيانات (${progress.percent}%)",
                        subtitle = progress.currentItemName.ifBlank { progress.peerDeviceName },
                        progress = progress.percent
                    )
                } else if (progress.isCompleted || progress.isCancelled) {
                    TransferForegroundService.stop(appContext)
                    if (!senderHistoryLogged && senderTransferStartedAtMs > 0L) {
                        senderHistoryLogged = true
                        val elapsed = (SystemClock.elapsedRealtime() - senderTransferStartedAtMs).coerceAtLeast(1000L)
                        val mode = _uiState.value.connectionMode.name
                        viewModelScope.launch(Dispatchers.IO) {
                            checkpointStore.recordSenderHistory(
                                peerDeviceName = progress.peerDeviceName,
                                connectionMode = mode,
                                totalBytesTransferred = progress.transferredBytes,
                                succeededItems = progress.completedItems.coerceAtLeast(progress.totalItems),
                                durationMillis = elapsed,
                                isCancelled = progress.isCancelled
                            )
                        }
                    }
                }
            }
        }
    }

    // ==================== Wi-Fi Receiver ====================

    fun startReceiverFlow() {
        cleanupSession()
        _uiState.update {
            it.copy(
                role = AppRole.RECEIVER,
                connectionMode = ConnectionMode.WIFI,
                currentScreen = ScreenRoute.RECEIVER_SCAN,
                wifiConnectState = WifiConnectState.Idle,
                connectionError = null,
                isLoadingCatalog = false,
                remoteSummary = null,
                remoteApps = emptyList(),
                resumableCheckpoint = null,
                finalReport = null,
                appInstallQueue = emptyList(),
                isBleConnecting = false,
                receiverFreeBytes = queryFreeStorageBytes()
            )
        }
        bleQuickSetup.startReceiverScan()
    }

    fun connectViaBlePeer(peer: NearbyBlePeer) {
        if (_uiState.value.isBleConnecting || _uiState.value.isLoadingCatalog) return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isBleConnecting = true, connectionError = null) }
            bleQuickSetup.stopReceiverScan()
            val payload = bleQuickSetup.fetchPayloadFromPeer(peer)
            if (payload != null) {
                _uiState.update { it.copy(isBleConnecting = false) }
                connectToSender(payload)
            } else {
                _uiState.update {
                    it.copy(
                        isBleConnecting = false,
                        connectionError = "تعذّر الربط السريع — امسح الرمز"
                    )
                }
                bleQuickSetup.startReceiverScan()
            }
        }
    }

    fun onQrScanned(rawContent: String): Boolean {
        val payload = QrPayload.decode(rawContent) ?: return false
        connectToSender(payload)
        return true
    }

    fun connectManually(
        ssid: String,
        password: String,
        hostIp: String,
        port: Int,
        token: String
    ) {
        val cleanSsid = ssid.trim()
        val payload = QrPayload(
            ssid = cleanSsid,
            password = password.trim(),
            port = port,
            hostIp = hostIp.trim().ifEmpty { if (cleanSsid.startsWith("DIRECT-")) "192.168.49.1" else "192.168.43.1" },
            token = token.trim(),
            deviceName = cleanSsid,
            isWifiDirect = cleanSsid.startsWith("DIRECT-")
        )
        connectToSender(payload)
    }

    private fun connectToSender(payload: QrPayload) {
        if (_uiState.value.wifiConnectState is WifiConnectState.Connecting || _uiState.value.isLoadingCatalog) {
            return
        }

        bleQuickSetup.stopReceiverScan()
        _uiState.update {
            it.copy(
                qrPayload = payload,
                connectionError = null,
                isLoadingCatalog = false
            )
        }

        wifiObserverJob?.cancel()
        wifiObserverJob = viewModelScope.launch {
            wifiConnector.state.collect { wifiState ->
                _uiState.update { it.copy(wifiConnectState = wifiState) }
                when (wifiState) {
                    is WifiConnectState.Connected -> {
                        val resolvedIp = wifiState.serverIp.ifBlank { payload.hostIp }
                        authenticateAndLoadCatalog(
                            hostIp = resolvedIp,
                            fallbackIp = payload.hostIp,
                            port = payload.port,
                            token = payload.token,
                            peerName = payload.deviceName
                        )
                    }
                    is WifiConnectState.Failed -> {
                        _uiState.update {
                            it.copy(
                                isLoadingCatalog = false,
                                connectionError = wifiState.message
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }

        wifiConnector.connect(payload)
    }

    // ==================== USB-C Flow ====================

    fun startUsbFlow(role: AppRole) {
        cleanupSession()
        senderTransferStartedAtMs = 0L
        senderHistoryLogged = false

        _uiState.update {
            it.copy(
                role = role,
                connectionMode = ConnectionMode.USB,
                currentScreen = ScreenRoute.USB_CONNECT,
                usbLinkState = UsbLinkState.WaitingForCable,
                usbBridgeState = UsbBridgeState.Idle,
                connectionError = null,
                isLoadingCatalog = false,
                remoteSummary = null,
                remoteApps = emptyList(),
                resumableCheckpoint = null,
                finalReport = null,
                appInstallQueue = emptyList(),
                transferProgress = TransferProgressState(),
                receiverFreeBytes = queryFreeStorageBytes()
            )
        }

        usbObserverJob = viewModelScope.launch {
            usbAoaManager.state.collect { linkState ->
                _uiState.update { it.copy(usbLinkState = linkState) }
                if (linkState is UsbLinkState.Connected && usbBridge == null) {
                    startUsbTcpBridge(linkState.transport, role)
                }
            }
        }
        usbAoaManager.startMonitoring()
    }

    private suspend fun startUsbTcpBridge(transport: UsbTransport, role: AppRole) {
        withContext(Dispatchers.IO) {
            val isSender = role == AppRole.SENDER
            var serverPort = 0
            var token = ""

            if (isSender) {
                token = QrPayload.generateToken()
                val dataSource = LocalDataSourceProvider(appContext)
                val server = CloneHttpServer(dataSource = dataSource, sessionToken = token)
                serverPort = server.start()
                httpServer = server
                observeServerProgress(server)
            }

            val bridge = UsbTcpBridge(
                transport = transport,
                isSenderRole = isSender,
                senderServerPort = serverPort,
                sessionToken = token
            )
            usbBridge = bridge

            usbBridgeObserverJob?.cancel()
            usbBridgeObserverJob = viewModelScope.launch {
                bridge.state.collect { bState ->
                    _uiState.update { it.copy(usbBridgeState = bState) }
                    if (bState is UsbBridgeState.ReceiverProxyReady) {
                        authenticateAndLoadCatalog(
                            hostIp = "127.0.0.1",
                            fallbackIp = "127.0.0.1",
                            port = bState.localProxyPort,
                            token = bState.token,
                            peerName = bState.peerDeviceName,
                            isUsb = true
                        )
                    }
                }
            }
            bridge.start()
        }
    }

    // ==================== Handshake & Catalog ====================

    private fun authenticateAndLoadCatalog(
        hostIp: String,
        fallbackIp: String,
        port: Int,
        token: String,
        peerName: String,
        isUsb: Boolean = false
    ) {
        if (_uiState.value.isLoadingCatalog || _uiState.value.remoteSummary != null) return

        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoadingCatalog = true, connectionError = null) }

            var connectedClient: CloneTransferClient? = null
            var connectedIp = hostIp

            // مهلة أولية قصيرة لتثبيت التوجيه بعد bindProcessToNetwork أو فتح بروكسي USB
            delay(if (isUsb) 250L else 450L)

            outer@ for (attempt in 0 until 6) {
                if (attempt > 0) delay(if (isUsb) 450L else 750L)

                val candidates = if (isUsb) {
                    listOf("127.0.0.1")
                } else {
                    val liveGateway = (wifiConnector.state.value as? WifiConnectState.Connected)?.serverIp
                    listOfNotNull(liveGateway, fallbackIp, hostIp, "192.168.49.1", "192.168.43.1")
                        .distinct()
                        .filter { it.isNotBlank() }
                }

                for (ip in candidates) {
                    val candidate = CloneTransferClient(appContext, ip, port, token)
                    val ok = candidate.connectAndAuthenticate(peerName)
                    if (ok) {
                        connectedClient = candidate
                        connectedIp = ip
                        break@outer
                    } else {
                        candidate.close()
                    }
                }
            }

            if (connectedClient == null) {
                _uiState.update {
                    it.copy(
                        isLoadingCatalog = false,
                        connectionError = "تعذّر الوصول للجهاز الآخر"
                    )
                }
                return@launch
            }

            transferClient = connectedClient
            orchestrator = CloneOrchestrator(appContext, connectedClient)

            clientProgressJob?.cancel()
            clientProgressJob = viewModelScope.launch {
                connectedClient.progressState.collect { progress ->
                    _uiState.update { it.copy(transferProgress = progress) }
                }
            }

            try {
                val summary = connectedClient.fetchDeviceSummary()
                val apps = connectedClient.fetchAppCatalog()
                val deviceKey = TransferCheckpointStore.deviceKey(summary)
                val savedCheckpoint = checkpointStore.load(deviceKey)

                val nonEmptyCategories = summary.categories
                    .filter { it.itemCount > 0 }
                    .map { it.category }
                    .toSet()

                _uiState.update {
                    it.copy(
                        isLoadingCatalog = false,
                        activeConnectionHostIp = connectedIp,
                        activeConnectionPort = port,
                        activeConnectionToken = token,
                        remoteSummary = summary,
                        remoteApps = apps,
                        resumableCheckpoint = savedCheckpoint,
                        selectedCategories = savedCheckpoint?.selectedCategories?.intersect(nonEmptyCategories)
                            ?.ifEmpty { nonEmptyCategories } ?: nonEmptyCategories,
                        selectedAppPackages = savedCheckpoint?.selectedAppPackages
                            ?.ifEmpty { apps.map { app -> app.packageName }.toSet() }
                            ?: apps.map { app -> app.packageName }.toSet(),
                        receiverFreeBytes = queryFreeStorageBytes(),
                        currentScreen = ScreenRoute.RECEIVER_PICKER
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed fetching catalog", e)
                _uiState.update {
                    it.copy(
                        isLoadingCatalog = false,
                        connectionError = "تعذّر قراءة البيانات"
                    )
                }
            }
        }
    }

    // ==================== Selection & Checkpoint Control ====================

    fun dismissCheckpointAndStartFresh() {
        val summary = _uiState.value.remoteSummary ?: return
        viewModelScope.launch(Dispatchers.IO) {
            checkpointStore.clearResumableForDevice(TransferCheckpointStore.deviceKey(summary))
        }
        _uiState.update { it.copy(resumableCheckpoint = null) }
    }

    fun toggleCategory(category: DataCategory) {
        _uiState.update { state ->
            val updated = state.selectedCategories.toMutableSet()
            if (category in updated) updated.remove(category) else updated.add(category)
            state.copy(selectedCategories = updated)
        }
    }

    fun toggleAppSelection(packageName: String) {
        _uiState.update { state ->
            val updated = state.selectedAppPackages.toMutableSet()
            if (packageName in updated) updated.remove(packageName) else updated.add(packageName)
            val updatedCats = state.selectedCategories.toMutableSet()
            if (updated.isEmpty()) updatedCats.remove(DataCategory.APPS) else updatedCats.add(DataCategory.APPS)
            state.copy(selectedAppPackages = updated, selectedCategories = updatedCats)
        }
    }

    fun setAllAppsSelected(selectAll: Boolean) {
        _uiState.update { state ->
            val pkgs = if (selectAll) state.remoteApps.map { it.packageName }.toSet() else emptySet()
            val cats = state.selectedCategories.toMutableSet()
            if (pkgs.isEmpty()) cats.remove(DataCategory.APPS) else cats.add(DataCategory.APPS)
            state.copy(selectedAppPackages = pkgs, selectedCategories = cats)
        }
    }

    fun rememberPreviousDefaultSmsPackage() {
        val currentDefault = DefaultSmsRoleHelper.getCurrentDefaultSmsPackage(appContext)
        if (!currentDefault.isNullOrBlank() && currentDefault != appContext.packageName) {
            _uiState.update { it.copy(previousDefaultSmsPackage = currentDefault) }
            viewModelScope.launch {
                preferences.savePreviousDefaultSmsPackage(currentDefault)
            }
        }
    }

    fun calculateSelectedBytes(): Long {
        val state = _uiState.value
        val summary = state.remoteSummary ?: return 0L
        var sum = 0L
        for (cat in state.selectedCategories) {
            sum += if (cat == DataCategory.APPS) {
                state.remoteApps.filter { it.packageName in state.selectedAppPackages }.sumOf { it.totalSizeBytes }
            } else {
                summary.categories.firstOrNull { it.category == cat }?.totalBytes ?: 0L
            }
        }
        return sum
    }

    // ==================== Transfer Execution & Retry ====================

    fun startCloningExecution(useSavedCheckpoint: Boolean = false) {
        val state = _uiState.value
        if (state.externalOperationMode != ExternalOperationMode.NONE) {
            executeExternalStorageTransfer()
            return
        }
        val currentOrchestrator = orchestrator ?: return
        val checkpoint = if (useSavedCheckpoint) state.resumableCheckpoint else null

        val chosenCategories = checkpoint?.selectedCategories?.ifEmpty { state.selectedCategories }
            ?: state.selectedCategories
        if (chosenCategories.isEmpty()) return

        val chosenAppPkgs = checkpoint?.selectedAppPackages?.ifEmpty { state.selectedAppPackages }
            ?: state.selectedAppPackages

        val chosenApps = if (DataCategory.APPS in chosenCategories) {
            state.remoteApps.filter { it.packageName in chosenAppPkgs }
        } else {
            emptyList()
        }

        val usedSmsRole = DataCategory.SMS in chosenCategories && DefaultSmsRoleHelper.isDefaultSmsApp(appContext)
        if (usedSmsRole) {
            viewModelScope.launch { preferences.setPendingRestoreSmsApp(true) }
        }

        _uiState.update {
            it.copy(
                currentScreen = ScreenRoute.TRANSFER_PROGRESS,
                shouldPromptRestoreSmsApp = usedSmsRole,
                resumableCheckpoint = null
            )
        }

        activeTransferJob?.cancel()
        activeTransferJob = viewModelScope.launch {
            try {
                if (!useSavedCheckpoint) {
                    state.remoteSummary?.let {
                        withContext(Dispatchers.IO) {
                            checkpointStore.clearResumableForDevice(TransferCheckpointStore.deviceKey(it))
                        }
                    }
                }
                val report = currentOrchestrator.executeClonePlan(
                    selectedCategories = chosenCategories,
                    selectedApps = chosenApps,
                    resumeCheckpoint = checkpoint,
                    skipExistingDuplicates = state.skipExistingDuplicates,
                    connectionModeName = state.connectionMode.name
                )
                applyCompletedReport(report)
            } catch (e: Exception) {
                Log.e(TAG, "Cloning failed", e)
                _uiState.update {
                    it.copy(
                        transferProgress = it.transferProgress.copy(
                            isRunning = false,
                            errorMessage = e.localizedMessage ?: "توقف النقل"
                        )
                    )
                }
            }
        }
    }

    private fun executeExternalStorageTransfer() {
        val state = _uiState.value
        val chosenCategories = state.selectedCategories
        if (chosenCategories.isEmpty()) return

        val chosenApps = if (DataCategory.APPS in chosenCategories) {
            state.remoteApps.filter { it.packageName in state.selectedAppPackages }
        } else {
            emptyList()
        }

        val isRestore = state.externalOperationMode == ExternalOperationMode.RESTORE
        val usedSmsRole = isRestore && DataCategory.SMS in chosenCategories &&
            DefaultSmsRoleHelper.isDefaultSmsApp(appContext)
        if (usedSmsRole) {
            viewModelScope.launch { preferences.setPendingRestoreSmsApp(true) }
        }

        externalCancelFlag.set(false)
        _uiState.update {
            it.copy(
                currentScreen = ScreenRoute.TRANSFER_PROGRESS,
                shouldPromptRestoreSmsApp = usedSmsRole,
                transferProgress = TransferProgressState(isRunning = true)
            )
        }

        activeTransferJob?.cancel()
        activeTransferJob = viewModelScope.launch {
            try {
                val report = if (isRestore) {
                    val backup = state.activeExternalRestoreBackup ?: return@launch
                    externalBackupEngine.restoreFromBackup(
                        backup = backup,
                        selectedCategories = chosenCategories,
                        selectedApps = chosenApps,
                        skipExistingDuplicates = state.skipExistingDuplicates,
                        isCancelled = { externalCancelFlag.get() },
                        onProgress = { progress ->
                            _uiState.update { it.copy(transferProgress = progress) }
                        }
                    )
                } else {
                    val volume = state.selectedExternalVolume ?: return@launch
                    externalBackupEngine.backupToVolume(
                        volume = volume,
                        selectedCategories = chosenCategories,
                        selectedApps = chosenApps,
                        isCancelled = { externalCancelFlag.get() },
                        onProgress = { progress ->
                            _uiState.update { it.copy(transferProgress = progress) }
                        }
                    )
                }

                if (!externalCancelFlag.get()) {
                    applyCompletedReport(report)
                }
            } catch (e: Exception) {
                Log.e(TAG, "External storage operation failed", e)
                _uiState.update {
                    it.copy(
                        transferProgress = it.transferProgress.copy(
                            isRunning = false,
                            errorMessage = e.localizedMessage ?: "تعذّر إتمام العملية"
                        )
                    )
                }
            }
        }
    }

    fun retryFailedItemsOnly() {
        val currentOrchestrator = orchestrator ?: return
        val prevReport = _uiState.value.finalReport ?: return
        if (prevReport.totalFailedCount == 0) return

        val modeName = _uiState.value.connectionMode.name
        _uiState.update { it.copy(currentScreen = ScreenRoute.TRANSFER_PROGRESS) }

        activeTransferJob?.cancel()
        activeTransferJob = viewModelScope.launch {
            try {
                val updatedReport = currentOrchestrator.retryFailedOnly(prevReport, modeName)
                applyCompletedReport(updatedReport)
            } catch (e: Exception) {
                Log.e(TAG, "Retry failed", e)
                _uiState.update {
                    it.copy(
                        currentScreen = ScreenRoute.COMPLETION_REPORT,
                        transferProgress = it.transferProgress.copy(
                            isRunning = false,
                            errorMessage = e.localizedMessage ?: "تعذّر إعادة المحاولة"
                        )
                    )
                }
            }
        }
    }

    private fun applyCompletedReport(report: CloneFinalReport) {
        val existingStatuses = _uiState.value.appInstallQueue.associateBy { it.packageName }
        val installItems = report.pendingInstallApps.map { bundle ->
            val old = existingStatuses[bundle.item.packageName]
            AppInstallUiItem(
                packageName = bundle.item.packageName,
                appName = bundle.item.appName,
                versionName = bundle.item.versionName,
                sizeBytes = bundle.item.totalSizeBytes,
                isSplitApk = bundle.item.isSplitApk,
                status = old?.status ?: AppInstallStatus.PENDING,
                errorReason = old?.errorReason
            )
        }
        _uiState.update {
            it.copy(
                finalReport = report,
                appInstallQueue = installItems,
                currentScreen = ScreenRoute.COMPLETION_REPORT
            )
        }
    }

    fun cancelOngoingTransfer() {
        viewModelScope.launch {
            externalCancelFlag.set(true)
            activeTransferJob?.cancel()
            when (_uiState.value.role) {
                AppRole.SENDER -> httpServer?.broadcastCancel()
                AppRole.RECEIVER -> transferClient?.cancelTransfer()
                AppRole.NONE -> Unit
            }
            returnToHome()
        }
    }

    // ==================== App Installation ====================

    fun installSingleApp(packageName: String, onConfirmIntent: (Intent) -> Unit) {
        val bundle = _uiState.value.finalReport?.pendingInstallApps
            ?.firstOrNull { it.item.packageName == packageName } ?: return

        viewModelScope.launch {
            updateAppStatus(packageName, AppInstallStatus.INSTALLING, null)
            val outcome = installBundleInternal(bundle, onConfirmIntent)
            when (outcome) {
                is InstallOutcome.Installed -> updateAppStatus(packageName, AppInstallStatus.INSTALLED, null)
                is InstallOutcome.Failed -> updateAppStatus(packageName, AppInstallStatus.FAILED, outcome.reason)
            }
        }
    }

    fun installAllPendingAppsSequentially(onConfirmIntent: (Intent) -> Unit) {
        val bundles = _uiState.value.finalReport?.pendingInstallApps.orEmpty()
        if (bundles.isEmpty() || _uiState.value.isBatchInstalling) return

        viewModelScope.launch {
            _uiState.update { it.copy(isBatchInstalling = true) }
            try {
                for (bundle in bundles) {
                    val pkg = bundle.item.packageName
                    val currentStatus = _uiState.value.appInstallQueue
                        .firstOrNull { it.packageName == pkg }?.status
                    if (currentStatus == AppInstallStatus.INSTALLED) continue

                    updateAppStatus(pkg, AppInstallStatus.INSTALLING, null)
                    val outcome = installBundleInternal(bundle, onConfirmIntent)
                    when (outcome) {
                        is InstallOutcome.Installed -> updateAppStatus(pkg, AppInstallStatus.INSTALLED, null)
                        is InstallOutcome.Failed -> updateAppStatus(pkg, AppInstallStatus.FAILED, outcome.reason)
                    }
                    delay(350L)
                }
            } finally {
                _uiState.update { it.copy(isBatchInstalling = false) }
            }
        }
    }

    private suspend fun installBundleInternal(
        bundle: com.abdullah.phoneclone.core.server.DownloadedApkResult,
        onConfirmIntent: (Intent) -> Unit
    ): InstallOutcome {
        val currentOrchestrator = orchestrator
        if (currentOrchestrator != null) {
            return currentOrchestrator.installDownloadedApp(bundle, onConfirmIntent)
        }
        val outcome = standaloneAppInstaller.installApp(
            apkOrSplitZip = bundle.fileOrDir,
            isSplitZip = bundle.isSplitZip,
            onUserConfirmationRequired = onConfirmIntent
        )
        if (outcome is InstallOutcome.Installed) {
            runCatching { bundle.fileOrDir.delete() }
        }
        return outcome
    }

    private fun updateAppStatus(pkg: String, status: AppInstallStatus, reason: String?) {
        _uiState.update { state ->
            state.copy(
                appInstallQueue = state.appInstallQueue.map { item ->
                    if (item.packageName == pkg) item.copy(status = status, errorReason = reason) else item
                }
            )
        }
    }

    // ==================== Cleanup ====================

    fun returnToHome() {
        val snapshot = _uiState.value
        cleanupSession()
        _uiState.update {
            PhoneCloneUiState(
                currentScreen = ScreenRoute.HOME,
                role = AppRole.NONE,
                connectionMode = snapshot.connectionMode,
                isDarkTheme = snapshot.isDarkTheme,
                skipExistingDuplicates = snapshot.skipExistingDuplicates,
                historyRecords = snapshot.historyRecords,
                previousDefaultSmsPackage = snapshot.previousDefaultSmsPackage,
                shouldPromptRestoreSmsApp = snapshot.shouldPromptRestoreSmsApp &&
                    DefaultSmsRoleHelper.isDefaultSmsApp(appContext),
                isCurrentlyDefaultSmsApp = DefaultSmsRoleHelper.isDefaultSmsApp(appContext),
                isVpnWarningVisible = NetworkUtils.isVpnActive(appContext),
                receiverFreeBytes = queryFreeStorageBytes()
            )
        }
    }

    private fun cleanupSession() {
        activeTransferJob?.cancel()
        hotspotObserverJob?.cancel()
        serverProgressJob?.cancel()
        wifiObserverJob?.cancel()
        clientProgressJob?.cancel()
        usbObserverJob?.cancel()
        usbBridgeObserverJob?.cancel()

        runCatching { httpServer?.stop() }
        httpServer = null

        runCatching { transferClient?.close() }
        transferClient = null

        runCatching { orchestrator?.cleanupTempFiles() }
        orchestrator = null

        runCatching { usbBridge?.close() }
        usbBridge = null

        runCatching { bleQuickSetup.stopAll() }
        runCatching { hotspotManager.stopHotspot() }
        runCatching { wifiConnector.disconnect() }
        externalCancelFlag.set(true)
        runCatching { externalStorageManager.unregisterVolumeMonitor() }
        runCatching { usbAoaManager.stopMonitoring() }
        runCatching { TransferForegroundService.stop(appContext) }
    }

    private fun queryFreeStorageBytes(): Long {
        return runCatching {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            stat.availableBlocksLong * stat.blockSizeLong
        }.getOrDefault(0L)
    }

    override fun onCleared() {
        cleanupSession()
        super.onCleared()
    }

    companion object {
        private const val TAG = "PhoneCloneViewModel"
    }
}
