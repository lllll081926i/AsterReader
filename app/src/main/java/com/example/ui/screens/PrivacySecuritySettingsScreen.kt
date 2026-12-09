package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.asterreader.core.designsystem.AsterSettingsChoice
import com.asterreader.core.designsystem.AsterChoice
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import com.asterreader.core.designsystem.AsterLayout
import com.example.data.local.SystemBiometrics
import com.example.ui.*
import com.example.ui.components.*

@Composable
fun PrivacySecuritySettingsScreen(
    uiState: AsterUiState,
    viewModel: AsterViewModel,
    onBack: () -> Unit,
    section: String? = null
) {
    com.asterreader.core.designsystem.AsterSettingsScale {
        PrivacySecuritySettingsScreenBody(uiState, viewModel, onBack, section)
    }
}

@Composable
private fun PrivacySecuritySettingsScreenBody(
    uiState: AsterUiState,
    viewModel: AsterViewModel,
    onBack: () -> Unit,
    section: String?
) {
    val back: () -> Unit = {
        if (section == "pin") viewModel.cancelPendingAppLockActivation()
        onBack()
    }
    BackHandler(enabled = section == "pin" || !com.example.ui.components.LocalRootHandlesBack.current, onBack = back)
    val context = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var availability by remember(context) { mutableStateOf(SystemBiometrics.availability(context)) }
    DisposableEffect(owner, context) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                availability = SystemBiometrics.availability(context)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val biometricReady = availability == SystemBiometrics.Availability.READY
    var pin by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(uiState.requestPinSetup) {
        if (uiState.requestPinSetup && section == null) {
            viewModel.consumePinSetupRequest()
            viewModel.pushSubScreen(SubScreen.SecuritySection("pin"))
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).statusBarsPadding()
        .testTag("privacy_security_settings_screen")) {
        com.asterreader.core.designsystem.AsterPreferenceHeader(
            when (section) { "pin" -> "应用 PIN"; "timeout" -> "自动锁定"; else -> "安全" },
            back
        )
        Column(Modifier.weight(1f).widthIn(max = com.asterreader.core.designsystem.AsterPreferenceLayout.ContentMaxWidth).fillMaxWidth()
            .align(androidx.compose.ui.Alignment.CenterHorizontally).verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding()
            .padding(horizontal = AsterLayout.PagePadding).padding(top = AsterLayout.ControlSpacing, bottom = AsterLayout.PagePadding),
            verticalArrangement = Arrangement.spacedBy(com.asterreader.core.designsystem.AsterPreferenceLayout.SectionSpacing)) {
            when (section) {
                "pin" -> {
                    OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(8); error = null },
                        label = { Text("新 PIN（4–8 位数字）") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth(), isError = error != null)
                    OutlinedTextField(confirmation, { confirmation = it.filter(Char::isDigit).take(8); error = null },
                        label = { Text("确认 PIN") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth(), isError = error != null)
                    if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error)
                    AsterPairedActions("取消", Icons.Outlined.Close, back,
                        "保存", Icons.Outlined.Check, {
                            when {
                                pin.length !in 4..8 -> error = "PIN 需为 4–8 位数字"
                                pin != confirmation -> error = "两次输入不一致"
                                else -> {
                                    val candidate = pin
                                    val firstSetup = !uiState.hasCustomPin
                                    viewModel.setCustomPin(candidate)
                                    if (firstSetup) { pin = ""; confirmation = "" }
                                }
                            }
                        }, primaryOnRight = true, rightEnabled = pin.length in 4..8 && pin == confirmation)
                }
                "timeout" -> com.asterreader.core.designsystem.AsterPreferenceGroup {
                    val labels = listOf("立即锁定", "30 秒后", "1 分钟后", "5 分钟后", "仅息屏锁定")
                    AsterSettingsChoice(labels.map { AsterChoice(it, Icons.Outlined.Timer) },
                        labels.indexOf(uiState.autoLockPolicyLabel), { viewModel.setAutoLockPolicyLabel(labels[it]) })
                }
                else -> {
                    com.asterreader.core.designsystem.AsterPreferenceGroup("文件加密") {
                        com.asterreader.core.designsystem.AsterPreferenceItem("文件保险库", leadingIcon = Icons.Outlined.EnhancedEncryption,
                            trailingText = if (uiState.fileVaultOpen) "已解锁" else if (uiState.fileVaultConfigured) "已锁定" else "未建立",
                            onClick = { viewModel.pushSubScreen(SubScreen.SettingsSection("fileVault")) })
                    }
                    com.asterreader.core.designsystem.AsterPreferenceGroup("身份验证") {
                        com.asterreader.core.designsystem.AsterPreferenceSwitch("应用锁", checked = uiState.isAppLockEnabled, onCheckedChange = viewModel::setAppLockEnabled)
                        com.asterreader.core.designsystem.AsterPreferenceDivider()
                        com.asterreader.core.designsystem.AsterPreferenceItem("应用 PIN", leadingIcon = Icons.Outlined.Password, trailingText = if (uiState.hasCustomPin) "已设置" else "未设置",
                            onClick = { viewModel.pushSubScreen(SubScreen.SecuritySection("pin")) })
                        com.asterreader.core.designsystem.AsterPreferenceDivider()
                        com.asterreader.core.designsystem.AsterPreferenceSwitch(
                            title = if (biometricReady) "系统验证" else when (availability) {
                                SystemBiometrics.Availability.NEEDS_ENROLLMENT -> "系统验证（需先设置锁屏）"
                                SystemBiometrics.Availability.NO_HARDWARE -> "系统验证（设备不支持）"
                                else -> "系统验证（暂不可用）"
                            },
                            checked = uiState.biometricUnlockEnabled && biometricReady, enabled = biometricReady,
                            onCheckedChange = viewModel::setBiometricUnlockEnabled)
                    }
                    com.asterreader.core.designsystem.AsterPreferenceGroup("锁定时机") {
                        com.asterreader.core.designsystem.AsterPreferenceItem("自动锁定", leadingIcon = Icons.Outlined.Timer, trailingText = uiState.autoLockPolicyLabel,
                            onClick = { viewModel.pushSubScreen(SubScreen.SecuritySection("timeout")) })
                        com.asterreader.core.designsystem.AsterPreferenceDivider()
                        com.asterreader.core.designsystem.AsterPreferenceSwitch("息屏锁定", checked = uiState.lockOnScreenOff, onCheckedChange = viewModel::setLockOnScreenOff)
                        com.asterreader.core.designsystem.AsterPreferenceDivider()
                        com.asterreader.core.designsystem.AsterPreferenceItem("立即锁定", leadingIcon = Icons.Outlined.Lock, onClick = {
                            if (uiState.isAppLockEnabled || uiState.fileVaultOpen || uiState.isVaultUnlocked) {
                                viewModel.lockAppImmediately()
                            } else {
                                viewModel.showSnackbar("请先开启应用锁或解锁保险库")
                            }
                        })
                    }
                    com.asterreader.core.designsystem.AsterPreferenceGroup("内容与防窥") {
                        com.asterreader.core.designsystem.AsterPreferenceItem("隐藏作品", leadingIcon = Icons.Outlined.VisibilityOff, onClick = viewModel::openHiddenBooks)
                        com.asterreader.core.designsystem.AsterPreferenceDivider()
                        com.asterreader.core.designsystem.AsterPreferenceSwitch("禁止截屏", checked = uiState.flagSecureEnabled, onCheckedChange = viewModel::setFlagSecureEnabled)
                        com.asterreader.core.designsystem.AsterPreferenceDivider()
                        com.asterreader.core.designsystem.AsterPreferenceSwitch("隐藏任务预览", checked = uiState.hideRecentsPreview, onCheckedChange = viewModel::setHideRecentsPreview)
                    }
                }
            }
        }
    }
}
