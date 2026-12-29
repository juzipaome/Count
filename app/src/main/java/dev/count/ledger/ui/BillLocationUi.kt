package dev.count.ledger.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.count.ledger.core.BillLocationSource
import dev.count.ledger.core.hasForegroundLocation
import dev.count.ledger.core.hasLocationPermission
import dev.count.ledger.data.BillLocation
import dev.count.ledger.data.BillLocationSetting
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.preference.SwitchPreference

private val foregroundPermissions = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
)

internal val billLocationSaver = mapSaver<BillLocation?>(
    save = { place: BillLocation? ->
        if (place == null) emptyMap() else mapOf(
            "selected" to true, "name" to place.name, "address" to place.address,
            "latitude" to place.latitude, "longitude" to place.longitude,
        )
    },
    restore = { value ->
        if (value["selected"] != true) null else BillLocation(value["name"] as? String,
            value["address"] as? String, value["latitude"] as? Double, value["longitude"] as? Double)
    },
)

@Composable
internal fun BillLocationField(
    place: BillLocation?,
    busy: Boolean,
    model: FoundationViewModel,
    inCard: Boolean = true,
    onChange: (BillLocation) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var panel by rememberSaveable { mutableStateOf("") }
    var editingPlace by rememberSaveable(stateSaver = billLocationSaver) { mutableStateOf<BillLocation?>(null) }
    val nameField = rememberDraftText()
    var name by nameField
    val addressField = rememberDraftText()
    var address by addressField
    var message by remember { mutableStateOf<String?>(null) }
    var finding by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<Job?>(null) }
    var history by remember { mutableStateOf<List<BillLocation>?>(null) }
    LaunchedEffect(panel) {
        if (panel == "history") {
            history = try {
                model.recentBillLocations()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "历史地点读取失败"
                emptyList()
            }
        }
    }

    fun cancelLookup() {
        request?.cancel()
        finding = false
        message = null
    }
    fun locate() {
        cancelLookup()
        finding = true
        request = scope.launch {
            try {
                message = BillLocationSource(context.applicationContext).locate { onChange(it.place) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "暂时无法获取位置"
            } finally {
                finding = false
            }
        }
    }

    val foregroundPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (panel == "actions") {
            if (context.hasForegroundLocation()) locate()
            else message = "位置权限未开启，可在系统设置开启或手动填写"
        }
    }
    val row: @Composable () -> Unit = {
        BasicComponent(
            modifier = Modifier.testTag("账单地点"),
            insideMargin = CountUiDefaults.RowPadding,
            title = "地点",
            summary = place?.label() ?: "未填写",
            enabled = !busy,
            onClick = { panel = "actions"; message = null },
        )
    }
    if (inCard) Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) { row() }
    else row()
    CountGlassBottomSheet(
        show = panel.isNotEmpty(),
        title = when (panel) { "history" -> "选择历史地点"; "edit" -> "手动填写地点"; else -> "地点" },
        onDismissRequest = { panel = ""; cancelLookup() },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 460.dp).imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = CountUiDefaults.CardInset, vertical = CountUiDefaults.ListSpacing),
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
        ) {
            when (panel) {
                "history" -> {
                    val entries = history
                    val err = message
                    if (err != null) Text(err, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
                    else if (entries == null) Text("正在读取历史地点")
                    else if (entries.isEmpty()) Text("还没有保存过地点")
                    else entries.forEach { entry ->
                        BasicComponent(title = entry.label().orEmpty(), enabled = !busy, onClick = {
                            onChange(entry)
                            panel = ""
                        })
                    }
                }
                "edit" -> {
                    FormText(nameField, "地点名称（可选）")
                    FormText(addressField, "地址（可选）")
                    Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
                        val trimmedAddress = address.trim().ifEmpty { null }
                        val keepCoordinates = trimmedAddress == editingPlace?.address?.trim()?.ifEmpty { null }
                        val latitude = editingPlace?.latitude
                        val longitude = editingPlace?.longitude
                        onChange(BillLocation(
                            name.trim().ifEmpty { null }, trimmedAddress,
                            latitude.takeIf { keepCoordinates && longitude != null },
                            longitude.takeIf { keepCoordinates && latitude != null },
                        ))
                        panel = ""
                    }) { Text("确定") }
                }
                else -> {
                    BasicComponent(title = "使用当前位置", summary = if (finding) "正在定位" else null,
                        enabled = !busy && !finding, onClick = {
                            if (context.hasForegroundLocation()) locate()
                            else foregroundPermission.launch(foregroundPermissions)
                        })
                    message?.let { Text(it, style = MiuixTheme.textStyles.body2) }
                    BasicComponent(title = "选择历史地点", enabled = !busy, onClick = {
                        cancelLookup()
                        history = null
                        message = null
                        panel = "history"
                    })
                    BasicComponent(title = "手动填写", enabled = !busy, onClick = {
                        cancelLookup()
                        editingPlace = place
                        name = place?.name.orEmpty()
                        address = place?.address.orEmpty()
                        panel = "edit"
                    })
                    BasicComponent(title = "清除", enabled = !busy, onClick = {
                        cancelLookup()
                        onChange(BillLocation())
                        panel = ""
                    })
                }
            }
        }
    }
}

@Composable
internal fun BillLocationSettings(model: FoundationViewModel, enabled: Set<BillLocationSetting>, busy: Boolean) {
    val context = LocalContext.current
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var explainBackground by rememberSaveable { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    val backgroundPermission = Manifest.permission.ACCESS_BACKGROUND_LOCATION
    val openAppSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val setting = pending?.let(BillLocationSetting::valueOf)
        pending = null
        if (setting != null && context.hasForegroundLocation() &&
            (setting != BillLocationSetting.PAYMENT || context.hasLocationPermission(backgroundPermission))
        ) {
            message = null
            model.setBillLocationEnabled(setting, true)
        } else {
            message = "位置权限未开启"
        }
    }
    val requestForeground = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val setting = pending?.let(BillLocationSetting::valueOf)
        pending = null
        if (!context.hasForegroundLocation()) {
            message = "位置权限未开启，可在系统设置开启"
        } else if (setting == BillLocationSetting.PAYMENT && !context.hasLocationPermission(backgroundPermission)) {
            explainBackground = true
        } else if (setting != null) {
            model.setBillLocationEnabled(setting, true)
        }
    }

    fun toggle(setting: BillLocationSetting, checked: Boolean) {
        message = null
        if (!checked) model.setBillLocationEnabled(setting, false)
        else if (!context.hasForegroundLocation()) {
            pending = setting.name
            requestForeground.launch(foregroundPermissions)
        } else if (setting == BillLocationSetting.PAYMENT && !context.hasLocationPermission(backgroundPermission)) {
            explainBackground = true
        } else model.setBillLocationEnabled(setting, true)
    }

    SwitchPreference(
        title = "手动记账自动定位",
        summary = "记账时自动获取当前位置",
        checked = BillLocationSetting.FOREGROUND in enabled,
        enabled = !busy,
        insideMargin = CountUiDefaults.RowPadding,
        onCheckedChange = { toggle(BillLocationSetting.FOREGROUND, it) },
    )
    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
    SwitchPreference(
        title = "付款现场定位",
        summary = "自动记账时获取位置，需始终允许",
        checked = BillLocationSetting.PAYMENT in enabled,
        enabled = !busy,
        insideMargin = CountUiDefaults.RowPadding,
        onCheckedChange = { toggle(BillLocationSetting.PAYMENT, it) },
    )
    message?.let { Text(it, modifier = Modifier.padding(CountUiDefaults.CardInset), style = MiuixTheme.textStyles.body2) }
    CountGlassDialog(show = explainBackground, title = "允许付款现场定位",
        summary = "请在系统应用详情的「权限 → 位置」中选择「始终允许」。",
        onDismissRequest = { explainBackground = false }) {
        CountDialogButton("打开系统设置", onClick = {
            explainBackground = false
            pending = BillLocationSetting.PAYMENT.name
            val launched = runCatching {
                openAppSettings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)))
            }.isSuccess
            if (!launched) {
                pending = null
                message = "无法打开系统设置，请手动前往应用权限开启位置"
            }
        }, modifier = Modifier.fillMaxWidth())
    }
}
