package com.abdullah.phoneclone

import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.abdullah.phoneclone.core.data.DefaultSmsRoleHelper
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.usb.UsbAccessoryAttachedActivity
import com.abdullah.phoneclone.ui.screens.CategoryPickerScreen
import com.abdullah.phoneclone.core.storage.ExternalOperationMode
import com.abdullah.phoneclone.ui.screens.CompletionReportScreen
import com.abdullah.phoneclone.ui.screens.ExternalStorageScreen
import com.abdullah.phoneclone.ui.screens.HistoryScreen
import com.abdullah.phoneclone.ui.screens.HomeScreen
import com.abdullah.phoneclone.ui.screens.ReceiverScanScreen
import com.abdullah.phoneclone.ui.screens.SenderScreen
import com.abdullah.phoneclone.ui.screens.TransferProgressScreen
import com.abdullah.phoneclone.ui.screens.UsbConnectScreen
import com.abdullah.phoneclone.ui.theme.PhoneCloneTheme
import com.abdullah.phoneclone.ui.util.PermissionHelper
import com.abdullah.phoneclone.ui.viewmodel.AppRole
import com.abdullah.phoneclone.ui.viewmodel.ConnectionMode
import com.abdullah.phoneclone.ui.viewmodel.PhoneCloneViewModel
import com.abdullah.phoneclone.ui.viewmodel.ScreenRoute

class MainActivity : ComponentActivity() {

    private val viewModel: PhoneCloneViewModel by viewModels()

    private var pendingRoleAfterPermissions: AppRole = AppRole.NONE
    private var pendingUseUsbAfterPermissions: Boolean = false
    private var pendingOpenExternalStorageAfterPermissions: Boolean = false
    private var pendingStartCloneAfterSmsRole: Boolean = false
    private var pendingUseSavedCheckpoint: Boolean = false
    private var pendingInstallAction: (() -> Unit)? = null

    private var showUsbRoleDialog by mutableStateOf(false)
    private var showLocationPromptDialog by mutableStateOf(false)

    private val runtimePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        continueRoleFlowAfterPermissions()
    }

    private val allFilesAccessLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        checkLocationAndLaunchPendingFlow()
    }

    private val locationSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (PermissionHelper.isLocationEnabled(this)) {
            if (pendingRoleAfterPermissions != AppRole.NONE) {
                launchPendingRoleFlow()
            } else if (viewModel.uiState.value.currentScreen == ScreenRoute.SENDER_WAIT) {
                viewModel.startSenderFlow()
            }
        } else {
            pendingRoleAfterPermissions = AppRole.NONE
            pendingUseUsbAfterPermissions = false
            Toast.makeText(this, "يلزم تفعيل الموقع", Toast.LENGTH_SHORT).show()
        }
    }

    private val smsRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (pendingStartCloneAfterSmsRole) {
            val useResume = pendingUseSavedCheckpoint
            pendingStartCloneAfterSmsRole = false
            pendingUseSavedCheckpoint = false
            viewModel.startCloningExecution(useSavedCheckpoint = useResume)
        }
    }

    private val installUnknownAppsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val action = pendingInstallAction
        pendingInstallAction = null
        if (PermissionHelper.canInstallPackages(this)) {
            action?.invoke()
        } else {
            Toast.makeText(this, "يلزم إذن تثبيت التطبيقات", Toast.LENGTH_SHORT).show()
        }
    }

    private val packageInstallerConfirmLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // النتيجة النهائية تصل عبر InstallResultReceiver
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingUsbIntent(intent)

        setContent {
            val state by viewModel.uiState.collectAsState()

            val keepAwake = state.currentScreen in setOf(
                ScreenRoute.SENDER_WAIT,
                ScreenRoute.RECEIVER_SCAN,
                ScreenRoute.USB_CONNECT,
                ScreenRoute.TRANSFER_PROGRESS
            )
            DisposableEffect(keepAwake) {
                if (keepAwake) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            PhoneCloneTheme(darkTheme = state.isDarkTheme) {
                BackHandler(enabled = state.currentScreen != ScreenRoute.HOME) {
                    if (state.currentScreen != ScreenRoute.TRANSFER_PROGRESS) {
                        viewModel.returnToHome()
                    }
                }

                AnimatedContent(
                    targetState = state.currentScreen,
                    transitionSpec = {
                        fadeIn(animationSpec = tween(240)) togetherWith fadeOut(animationSpec = tween(180))
                    },
                    label = "screenTransition"
                ) { screen ->
                    when (screen) {
                        ScreenRoute.HOME -> HomeScreen(
                            isDarkTheme = state.isDarkTheme,
                            isVpnActive = state.isVpnWarningVisible,
                            showRestoreSmsChip = state.shouldPromptRestoreSmsApp && state.isCurrentlyDefaultSmsApp,
                            connectionMode = state.connectionMode,
                            onSelectConnectionMode = viewModel::selectConnectionMode,
                            onToggleTheme = viewModel::toggleTheme,
                            onOpenExternalStorage = { requestPermissionsForExternalStorage() },
                            onOpenHistory = viewModel::openHistory,
                            onRestoreDefaultSmsApp = {
                                val restoreIntent = DefaultSmsRoleHelper.createRestoreDefaultSmsIntent(
                                    state.previousDefaultSmsPackage
                                )
                                runCatching { startActivity(restoreIntent) }
                            },
                            onSelectSender = {
                                requestPermissionsThenStart(
                                    role = AppRole.SENDER,
                                    useUsb = state.connectionMode == ConnectionMode.USB
                                )
                            },
                            onSelectReceiver = {
                                requestPermissionsThenStart(
                                    role = AppRole.RECEIVER,
                                    useUsb = state.connectionMode == ConnectionMode.USB
                                )
                            }
                        )

                        ScreenRoute.HISTORY -> HistoryScreen(
                            records = state.historyRecords,
                            onDeleteRecord = viewModel::deleteHistoryRecord,
                            onClearAll = viewModel::clearAllHistory,
                            onBack = viewModel::returnToHome
                        )

                        ScreenRoute.EXTERNAL_STORAGE -> ExternalStorageScreen(
                            volumes = state.externalVolumes,
                            selectedVolume = state.selectedExternalVolume,
                            backups = state.externalBackups,
                            isScanning = state.isScanningExternalStorage,
                            onSelectVolume = viewModel::selectExternalVolume,
                            onRefresh = viewModel::refreshExternalStorage,
                            onStartBackup = viewModel::prepareExternalBackupPicker,
                            onSelectRestoreBackup = viewModel::prepareExternalRestorePicker,
                            onDeleteBackup = viewModel::deleteExternalBackup,
                            onBack = viewModel::returnToHome
                        )

                        ScreenRoute.SENDER_WAIT -> SenderScreen(
                            hotspotState = state.hotspotState,
                            qrPayload = state.qrPayload,
                            qrBitmap = state.qrBitmap,
                            isBleAdvertising = state.isBleAdvertising,
                            isPasswordVisible = state.isPasswordVisible,
                            peerDeviceName = state.transferProgress.peerDeviceName,
                            onTogglePasswordVisibility = viewModel::togglePasswordVisibility,
                            onSwitchToUsb = { viewModel.startUsbFlow(AppRole.SENDER) },
                            onOpenLocationSettings = {
                                locationSettingsLauncher.launch(PermissionHelper.createLocationSettingsIntent())
                            },
                            onRetry = {
                                if (PermissionHelper.needsLocationBeforeWirelessStart(this@MainActivity)) {
                                    pendingRoleAfterPermissions = AppRole.SENDER
                                    pendingUseUsbAfterPermissions = false
                                    showLocationPromptDialog = true
                                } else {
                                    viewModel.startSenderFlow()
                                }
                            },
                            onBack = viewModel::returnToHome
                        )

                        ScreenRoute.RECEIVER_SCAN -> ReceiverScanScreen(
                            hasCameraPermission = PermissionHelper.hasCameraPermission(this@MainActivity),
                            wifiConnectState = state.wifiConnectState,
                            isLoadingCatalog = state.isLoadingCatalog,
                            isBleConnecting = state.isBleConnecting,
                            nearbyBlePeers = state.nearbyBlePeers,
                            connectionError = state.connectionError,
                            onRequestCameraPermission = {
                                requestPermissionsThenStart(AppRole.RECEIVER, useUsb = false)
                            },
                            onQrScanned = viewModel::onQrScanned,
                            onSelectBlePeer = viewModel::connectViaBlePeer,
                            onManualConnect = viewModel::connectManually,
                            onSwitchToUsb = { viewModel.startUsbFlow(AppRole.RECEIVER) },
                            onBack = viewModel::returnToHome
                        )

                        ScreenRoute.USB_CONNECT -> UsbConnectScreen(
                            role = state.role,
                            usbLinkState = state.usbLinkState,
                            usbBridgeState = state.usbBridgeState,
                            connectionError = state.connectionError,
                            onSwitchToWifi = {
                                if (state.role == AppRole.SENDER) {
                                    requestPermissionsThenStart(AppRole.SENDER, useUsb = false)
                                } else {
                                    requestPermissionsThenStart(AppRole.RECEIVER, useUsb = false)
                                }
                            },
                            onRetry = { viewModel.startUsbFlow(state.role) },
                            onBack = viewModel::returnToHome
                        )

                        ScreenRoute.RECEIVER_PICKER -> {
                            val summary = state.remoteSummary
                            if (summary != null) {
                                CategoryPickerScreen(
                                    remoteSummary = summary,
                                    remoteApps = state.remoteApps,
                                    selectedCategories = state.selectedCategories,
                                    selectedAppPackages = state.selectedAppPackages,
                                    selectedBytes = viewModel.calculateSelectedBytes(),
                                    receiverFreeBytes = state.receiverFreeBytes,
                                    serverHostIp = state.activeConnectionHostIp,
                                    serverPort = state.activeConnectionPort,
                                    sessionToken = state.activeConnectionToken,
                                    resumableCheckpoint = state.resumableCheckpoint,
                                    skipExistingDuplicates = state.skipExistingDuplicates,
                                    onToggleSkipDuplicates = viewModel::toggleSkipDuplicates,
                                    onResumeCheckpoint = {
                                        handleStartTransferWithSmsRoleCheck(useSavedCheckpoint = true)
                                    },
                                    onDismissCheckpoint = viewModel::dismissCheckpointAndStartFresh,
                                    onToggleCategory = viewModel::toggleCategory,
                                    onToggleApp = viewModel::toggleAppSelection,
                                    onSetAllAppsSelected = viewModel::setAllAppsSelected,
                                    primaryActionLabel = when (state.externalOperationMode) {
                                        ExternalOperationMode.BACKUP -> "بدء النسخ"
                                        ExternalOperationMode.RESTORE -> "بدء الاستعادة"
                                        ExternalOperationMode.NONE -> "بدء النقل"
                                    },
                                    showSkipDuplicatesToggle = state.externalOperationMode != ExternalOperationMode.BACKUP,
                                    onStartTransfer = {
                                        handleStartTransferWithSmsRoleCheck(useSavedCheckpoint = false)
                                    },
                                    onBack = {
                                        if (state.externalOperationMode != ExternalOperationMode.NONE) {
                                            viewModel.openExternalStorage()
                                        } else {
                                            viewModel.returnToHome()
                                        }
                                    }
                                )
                            }
                        }

                        ScreenRoute.TRANSFER_PROGRESS -> TransferProgressScreen(
                            role = state.role,
                            progress = state.transferProgress,
                            onConfirmCancel = viewModel::cancelOngoingTransfer
                        )

                        ScreenRoute.COMPLETION_REPORT -> CompletionReportScreen(
                            role = state.role,
                            progress = state.transferProgress,
                            report = state.finalReport,
                            appInstallQueue = state.appInstallQueue,
                            isBatchInstalling = state.isBatchInstalling,
                            shouldPromptRestoreSmsApp = state.shouldPromptRestoreSmsApp,
                            onRetryFailedOnly = viewModel::retryFailedItemsOnly,
                            onRestoreDefaultSmsApp = {
                                val restoreIntent = DefaultSmsRoleHelper.createRestoreDefaultSmsIntent(
                                    state.previousDefaultSmsPackage
                                )
                                runCatching { startActivity(restoreIntent) }
                            },
                            onInstallAllApps = {
                                ensureInstallPermissionThen {
                                    viewModel.installAllPendingAppsSequentially(::launchInstallConfirmation)
                                }
                            },
                            onInstallSingleApp = { pkg ->
                                ensureInstallPermissionThen {
                                    viewModel.installSingleApp(pkg, ::launchInstallConfirmation)
                                }
                            },
                            onFinish = viewModel::returnToHome
                        )
                    }
                }

                // حوار مختصر لتشغيل خدمة الموقع قبل إنشاء/مسح شبكة الواي فاي المباشر
                if (showLocationPromptDialog) {
                    AlertDialog(
                        onDismissRequest = {
                            showLocationPromptDialog = false
                            pendingRoleAfterPermissions = AppRole.NONE
                            pendingUseUsbAfterPermissions = false
                        },
                        title = { Text("تفعيل الموقع") },
                        text = { Text("يلزم تشغيل الموقع (GPS) للربط عبر الواي فاي المباشر.") },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showLocationPromptDialog = false
                                    locationSettingsLauncher.launch(PermissionHelper.createLocationSettingsIntent())
                                }
                            ) {
                                Text("تشغيل")
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    showLocationPromptDialog = false
                                    pendingRoleAfterPermissions = AppRole.NONE
                                    pendingUseUsbAfterPermissions = false
                                }
                            ) {
                                Text("إلغاء")
                            }
                        }
                    )
                }

                if (showUsbRoleDialog) {
                    AlertDialog(
                        onDismissRequest = { showUsbRoleDialog = false },
                        title = { Text("USB-C") },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showUsbRoleDialog = false
                                    requestPermissionsThenStart(AppRole.RECEIVER, useUsb = true)
                                }
                            ) {
                                Text("الهاتف الجديد")
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    showUsbRoleDialog = false
                                    requestPermissionsThenStart(AppRole.SENDER, useUsb = true)
                                }
                            ) {
                                Text("الهاتف القديم")
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingUsbIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshEnvironmentChecks()
        if (viewModel.uiState.value.currentScreen == ScreenRoute.EXTERNAL_STORAGE) {
            viewModel.refreshExternalStorage()
        }
    }

    private fun handleIncomingUsbIntent(intent: Intent?) {
        val action = intent?.action ?: return
        if (action == UsbAccessoryAttachedActivity.ACTION_OPEN_USB_MODE ||
            action == UsbManager.ACTION_USB_ACCESSORY_ATTACHED ||
            action == UsbManager.ACTION_USB_DEVICE_ATTACHED
        ) {
            when (viewModel.uiState.value.currentScreen) {
                ScreenRoute.SENDER_WAIT -> requestPermissionsThenStart(AppRole.SENDER, useUsb = true)
                ScreenRoute.RECEIVER_SCAN -> requestPermissionsThenStart(AppRole.RECEIVER, useUsb = true)
                ScreenRoute.HOME -> showUsbRoleDialog = true
                else -> Unit
            }
        }
    }

    private fun requestPermissionsForExternalStorage() {
        pendingRoleAfterPermissions = AppRole.NONE
        pendingUseUsbAfterPermissions = true
        pendingOpenExternalStorageAfterPermissions = true
        val missing = PermissionHelper.missingRuntimePermissions(this, forReceiver = false)
        if (missing.isNotEmpty()) {
            runtimePermissionsLauncher.launch(missing)
        } else {
            continueRoleFlowAfterPermissions()
        }
    }

    private fun requestPermissionsThenStart(role: AppRole, useUsb: Boolean = false) {
        pendingOpenExternalStorageAfterPermissions = false
        pendingRoleAfterPermissions = role
        pendingUseUsbAfterPermissions = useUsb
        val needCamera = role == AppRole.RECEIVER && !useUsb
        val missing = PermissionHelper.missingRuntimePermissions(this, needCamera)
        if (missing.isNotEmpty()) {
            runtimePermissionsLauncher.launch(missing)
        } else {
            continueRoleFlowAfterPermissions()
        }
    }

    private fun continueRoleFlowAfterPermissions() {
        if (!PermissionHelper.hasAllFilesAccess()) {
            allFilesAccessLauncher.launch(PermissionHelper.createAllFilesAccessIntent(this))
        } else {
            checkLocationAndLaunchPendingFlow()
        }
    }

    private fun checkLocationAndLaunchPendingFlow() {
        if (!pendingUseUsbAfterPermissions && PermissionHelper.needsLocationBeforeWirelessStart(this)) {
            showLocationPromptDialog = true
        } else {
            launchPendingRoleFlow()
        }
    }

    private fun launchPendingRoleFlow() {
        val openExternal = pendingOpenExternalStorageAfterPermissions
        val role = pendingRoleAfterPermissions
        val useUsb = pendingUseUsbAfterPermissions
        pendingOpenExternalStorageAfterPermissions = false
        pendingRoleAfterPermissions = AppRole.NONE
        pendingUseUsbAfterPermissions = false

        if (openExternal) {
            viewModel.openExternalStorage()
            return
        }

        when (role) {
            AppRole.SENDER -> if (useUsb) viewModel.startUsbFlow(AppRole.SENDER) else viewModel.startSenderFlow()
            AppRole.RECEIVER -> if (useUsb) viewModel.startUsbFlow(AppRole.RECEIVER) else viewModel.startReceiverFlow()
            AppRole.NONE -> Unit
        }
    }

    private fun handleStartTransferWithSmsRoleCheck(useSavedCheckpoint: Boolean) {
        val state = viewModel.uiState.value
        val cats = if (useSavedCheckpoint && state.resumableCheckpoint != null) {
            state.resumableCheckpoint.selectedCategories
        } else {
            state.selectedCategories
        }

        val isBackupOnly = state.externalOperationMode == ExternalOperationMode.BACKUP
        val needsSmsRole = !isBackupOnly && DataCategory.SMS in cats && !DefaultSmsRoleHelper.isDefaultSmsApp(this)
        if (needsSmsRole) {
            viewModel.rememberPreviousDefaultSmsPackage()
            val intent = DefaultSmsRoleHelper.createRequestDefaultSmsIntent(this)
            if (intent != null) {
                pendingStartCloneAfterSmsRole = true
                pendingUseSavedCheckpoint = useSavedCheckpoint
                smsRoleLauncher.launch(intent)
                return
            }
        }
        viewModel.startCloningExecution(useSavedCheckpoint = useSavedCheckpoint)
    }

    private fun ensureInstallPermissionThen(action: () -> Unit) {
        if (PermissionHelper.canInstallPackages(this)) {
            action()
        } else {
            pendingInstallAction = action
            installUnknownAppsLauncher.launch(PermissionHelper.createInstallUnknownAppsIntent(this))
        }
    }

    private fun launchInstallConfirmation(confirmIntent: Intent) {
        runOnUiThread {
            runCatching {
                packageInstallerConfirmLauncher.launch(confirmIntent)
            }.onFailure {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { startActivity(confirmIntent) }
            }
        }
    }
}
