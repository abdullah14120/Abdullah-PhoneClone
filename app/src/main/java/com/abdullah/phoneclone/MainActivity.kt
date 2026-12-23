package com.abdullah.phoneclone

import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Bundle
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.abdullah.phoneclone.core.data.DefaultSmsRoleHelper
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.usb.UsbAccessoryAttachedActivity
import com.abdullah.phoneclone.ui.screens.CategoryPickerScreen
import com.abdullah.phoneclone.ui.screens.CompletionReportScreen
import com.abdullah.phoneclone.ui.screens.HomeScreen
import com.abdullah.phoneclone.ui.screens.ReceiverScanScreen
import com.abdullah.phoneclone.ui.screens.SenderScreen
import com.abdullah.phoneclone.ui.screens.TransferProgressScreen
import com.abdullah.phoneclone.ui.screens.UsbConnectScreen
import com.abdullah.phoneclone.ui.theme.PhoneCloneTheme
import com.abdullah.phoneclone.ui.util.PermissionHelper
import com.abdullah.phoneclone.ui.viewmodel.AppRole
import com.abdullah.phoneclone.ui.viewmodel.PhoneCloneViewModel
import com.abdullah.phoneclone.ui.viewmodel.ScreenRoute

class MainActivity : ComponentActivity() {

    private val viewModel: PhoneCloneViewModel by viewModels()

    private var pendingRoleAfterPermissions: AppRole = AppRole.NONE
    private var pendingUseUsbAfterPermissions: Boolean = false
    private var pendingStartCloneAfterSmsRole: Boolean = false
    private var pendingInstallAction: (() -> Unit)? = null

    private var showUsbRoleDialog by mutableStateOf(false)

    private val runtimePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        continueRoleFlowAfterPermissions()
    }

    private val allFilesAccessLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        launchPendingRoleFlow()
    }

    private val smsRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (pendingStartCloneAfterSmsRole) {
            pendingStartCloneAfterSmsRole = false
            viewModel.startCloningExecution()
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
            Toast.makeText(this, "يجب السماح بتثبيت التطبيقات للمتابعة", Toast.LENGTH_SHORT).show()
        }
    }

    private val packageInstallerConfirmLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // النتيجة النهائية تصل عبر InstallResultReceiver -> AppInstallerBus
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingUsbIntent(intent)

        setContent {
            val state by viewModel.uiState.collectAsState()

            PhoneCloneTheme(darkTheme = state.isDarkTheme) {
                BackHandler(enabled = state.currentScreen != ScreenRoute.HOME) {
                    when (state.currentScreen) {
                        ScreenRoute.TRANSFER_PROGRESS -> {
                            Toast.makeText(
                                this,
                                "استخدم زر إلغاء النقل لإيقاف العملية بأمان",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        else -> viewModel.returnToHome()
                    }
                }

                AnimatedContent(
                    targetState = state.currentScreen,
                    transitionSpec = {
                        fadeIn(animationSpec = tween(260)) togetherWith fadeOut(animationSpec = tween(200))
                    },
                    label = "screenTransition"
                ) { screen ->
                    when (screen) {
                        ScreenRoute.HOME -> HomeScreen(
                            isDarkTheme = state.isDarkTheme,
                            isVpnActive = state.isVpnWarningVisible,
                            onToggleTheme = viewModel::toggleTheme,
                            onSelectSender = { requestPermissionsThenStart(AppRole.SENDER) },
                            onSelectReceiver = { requestPermissionsThenStart(AppRole.RECEIVER) }
                        )

                        ScreenRoute.SENDER_WAIT -> SenderScreen(
                            hotspotState = state.hotspotState,
                            qrPayload = state.qrPayload,
                            qrBitmap = state.qrBitmap,
                            isPasswordVisible = state.isPasswordVisible,
                            peerDeviceName = state.transferProgress.peerDeviceName,
                            onTogglePasswordVisibility = viewModel::togglePasswordVisibility,
                            onRetry = viewModel::startSenderFlow,
                            onBack = viewModel::returnToHome
                        )

                        ScreenRoute.RECEIVER_SCAN -> ReceiverScanScreen(
                            hasCameraPermission = PermissionHelper.hasCameraPermission(this@MainActivity),
                            wifiConnectState = state.wifiConnectState,
                            isLoadingCatalog = state.isLoadingCatalog,
                            connectionError = state.connectionError,
                            onRequestCameraPermission = {
                                requestPermissionsThenStart(AppRole.RECEIVER)
                            },
                            onQrScanned = viewModel::onQrScanned,
                            onManualConnect = viewModel::connectManually,
                            onBack = viewModel::returnToHome
                        )

                        ScreenRoute.USB_CONNECT -> UsbConnectScreen(
                            role = state.role,
                            usbLinkState = state.usbLinkState,
                            usbBridgeState = state.usbBridgeState,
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
                                    onToggleCategory = viewModel::toggleCategory,
                                    onToggleApp = viewModel::toggleAppSelection,
                                    onSetAllAppsSelected = viewModel::setAllAppsSelected,
                                    onStartTransfer = { handleStartTransferWithSmsRoleCheck() },
                                    onBack = viewModel::returnToHome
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

                // حوار سريع لاختيار الدور عند توصيل كابل USB-C من الشاشة الرئيسية
                if (showUsbRoleDialog) {
                    AlertDialog(
                        onDismissRequest = { showUsbRoleDialog = false },
                        title = { Text("تم توصيل كابل USB-C") },
                        text = { Text("اختر دور هذا الهاتف لبدء النقل السلكي السريع:") },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showUsbRoleDialog = false
                                    requestPermissionsThenStart(AppRole.RECEIVER, useUsb = true)
                                }
                            ) {
                                Text("الهاتف الجديد (المستقبِل)")
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    showUsbRoleDialog = false
                                    requestPermissionsThenStart(AppRole.SENDER, useUsb = true)
                                }
                            ) {
                                Text("الهاتف القديم (المرسِل)")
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
    }

    private fun handleIncomingUsbIntent(intent: Intent?) {
        val action = intent?.action ?: return
        if (action == UsbAccessoryAttachedActivity.ACTION_OPEN_USB_MODE ||
            action == UsbManager.ACTION_USB_ACCESSORY_ATTACHED
        ) {
            when (viewModel.uiState.value.currentScreen) {
                ScreenRoute.SENDER_WAIT -> requestPermissionsThenStart(AppRole.SENDER, useUsb = true)
                ScreenRoute.RECEIVER_SCAN -> requestPermissionsThenStart(AppRole.RECEIVER, useUsb = true)
                ScreenRoute.HOME -> showUsbRoleDialog = true
                else -> Unit
            }
        }
    }

    private fun requestPermissionsThenStart(role: AppRole, useUsb: Boolean = false) {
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
            Toast.makeText(
                this,
                "يُرجى تفعيل صلاحية الوصول لكل الملفات لنقل المستندات والوسائط بالكامل",
                Toast.LENGTH_LONG
            ).show()
            allFilesAccessLauncher.launch(PermissionHelper.createAllFilesAccessIntent(this))
        } else {
            launchPendingRoleFlow()
        }
    }

    private fun launchPendingRoleFlow() {
        val role = pendingRoleAfterPermissions
        val useUsb = pendingUseUsbAfterPermissions
        pendingRoleAfterPermissions = AppRole.NONE
        pendingUseUsbAfterPermissions = false

        when (role) {
            AppRole.SENDER -> if (useUsb) viewModel.startUsbFlow(AppRole.SENDER) else viewModel.startSenderFlow()
            AppRole.RECEIVER -> if (useUsb) viewModel.startUsbFlow(AppRole.RECEIVER) else viewModel.startReceiverFlow()
            AppRole.NONE -> Unit
        }
    }

    private fun handleStartTransferWithSmsRoleCheck() {
        val state = viewModel.uiState.value
        val needsSmsRole = DataCategory.SMS in state.selectedCategories &&
            !DefaultSmsRoleHelper.isDefaultSmsApp(this)

        if (needsSmsRole) {
            viewModel.rememberPreviousDefaultSmsPackage()
            val intent = DefaultSmsRoleHelper.createRequestDefaultSmsIntent(this)
            if (intent != null) {
                pendingStartCloneAfterSmsRole = true
                smsRoleLauncher.launch(intent)
                return
            }
        }
        viewModel.startCloningExecution()
    }

    private fun ensureInstallPermissionThen(action: () -> Unit) {
        if (PermissionHelper.canInstallPackages(this)) {
            action()
        } else {
            pendingInstallAction = action
            Toast.makeText(
                this,
                "فعّل خيار السماح بتثبيت التطبيقات من هذا المصدر للمتابعة",
                Toast.LENGTH_LONG
            ).show()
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
