@file:OptIn(ExperimentalMaterial3Api::class)

package tk.glucodata.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import tk.glucodata.Natives
import tk.glucodata.R
import tk.glucodata.SensorSourceResolver
import tk.glucodata.alerts.AlertRepository
import tk.glucodata.alerts.AlertType
import tk.glucodata.alerts.CustomAlertRepository
import tk.glucodata.alerts.FullScreenIntentReadiness
import tk.glucodata.data.settings.FloatingSettingsRepository
import tk.glucodata.ui.components.AdaptiveButtonRow
import tk.glucodata.ui.components.AdaptiveTrailingRow
import tk.glucodata.ui.components.AppScaffold
import tk.glucodata.ui.components.AppTopBar
import tk.glucodata.ui.components.CardPosition
import tk.glucodata.ui.components.DeviceCardDefaults
import tk.glucodata.ui.components.IconButtonTooltip
import tk.glucodata.ui.components.cardShape
import tk.glucodata.ui.components.scrollsUnderTopBar
import tk.glucodata.ui.symbols.Symbols
import tk.glucodata.ui.util.readableOn
import tk.glucodata.ui.util.semanticReadableOn

private const val CGM_READINESS_PREFS = "cgm_readiness"
private const val DISMISS_SENSORS = "dismiss_sensors_signature"
private const val DISMISS_DASHBOARD = "dismiss_dashboard_signature"
private const val DISMISS_SETUP = "dismiss_setup_signature"

private enum class CgmReadinessStatus {
    Critical,
    Warning,
    Advisory,
    Ready
}

private enum class CgmReadinessAction {
    RequestBlePermissions,
    RequestNotificationPermission,
    EnableBluetooth,
    OpenBatteryOptimization,
    OpenExactAlarmSettings,
    OpenFullScreenIntentSettings,
    OpenNotificationSettings,
    OpenDndSettings,
    OpenLocationSettings,
    OpenNfcSettings,
    OpenDataSaverSettings,
    OpenOverlaySettings,
    OpenAppSettings
}

private data class CgmReadinessItem(
    val id: String,
    val titleRes: Int,
    val detailRes: Int,
    val status: CgmReadinessStatus,
    val action: CgmReadinessAction? = null,
    val actionLabelRes: Int? = null,
)

private data class CgmReadinessSnapshot(
    val items: List<CgmReadinessItem>
) {
    // Keep dismissal signatures in check order, independent of presentation.
    val attentionItems: List<CgmReadinessItem> = items.filter { it.status != CgmReadinessStatus.Ready }
    val criticalItems: List<CgmReadinessItem> = attentionItems.filter { it.status == CgmReadinessStatus.Critical }
    val signature: String = attentionItems.joinToString("|") { "${it.id}:${it.status.name}" }
    val criticalSignature: String = criticalItems.joinToString("|") { "${it.id}:${it.status.name}" }
}

private fun android.content.SharedPreferences.Editor.dismissReadinessEverywhere(
    snapshot: CgmReadinessSnapshot
): android.content.SharedPreferences.Editor {
    return putString(DISMISS_SENSORS, snapshot.signature)
        .putString(DISMISS_DASHBOARD, snapshot.criticalSignature)
        .putString(DISMISS_SETUP, snapshot.signature)
}

@Composable
fun CgmReadinessScreen(navController: NavController) {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    val snapshot = remember(refreshTick) { buildCgmReadinessSnapshot(context) }
    val actionHandler = rememberCgmReadinessActionHandler { refreshTick++ }

    RefreshReadinessOnResume { refreshTick++ }

    val groups = remember(snapshot) { snapshot.items.groupBy { it.status }.toSortedMap() }
    AppScaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.cgm_readiness_title),
                onNavigateBack = { navController.popBackStack() },
                actions = {
                    IconButtonTooltip(stringResource(R.string.refresh)) {
                        IconButton(onClick = { refreshTick++ }, shapes = IconButtonDefaults.shapes()) {
                            Icon(
                                Symbols.RefreshFilled,
                                contentDescription = stringResource(R.string.refresh)
                            )
                        }
                    }
                },
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState().scrollsUnderTopBar())
                .padding(padding)
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            groups.forEach { (status, checks) ->
                ReadinessGroup(status, checks, actionHandler)
            }
            // Android cannot verify manufacturer-specific background restrictions.
            CheckDescription(
                title = stringResource(R.string.cgm_readiness_manufacturer_title),
                detail = stringResource(R.string.cgm_readiness_manufacturer_detail),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
fun SensorsCgmReadinessBanner(
    modifier: Modifier = Modifier,
    onOpenReadiness: () -> Unit
) {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    val snapshot = remember(refreshTick) { buildCgmReadinessSnapshot(context) }
    val items = snapshot.attentionItems
    val prefs = remember(context) { context.getSharedPreferences(CGM_READINESS_PREFS, Context.MODE_PRIVATE) }
    var dismissedSignature by remember { mutableStateOf(prefs.getString(DISMISS_SENSORS, null)) }
    val actionHandler = rememberCgmReadinessActionHandler { refreshTick++ }

    RefreshReadinessOnResume { refreshTick++ }
    ClearDismissalWhenReady(
        prefs = prefs,
        key = DISMISS_SENSORS,
        shouldClear = items.isEmpty(),
        dismissedSignature = dismissedSignature,
        onCleared = { dismissedSignature = null }
    )

    AnimatedVisibility(
        visible = items.isNotEmpty() && dismissedSignature != snapshot.signature,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier
    ) {
        CgmReadinessSummaryCard(
            items = items,
            onDismiss = {
                prefs.edit().dismissReadinessEverywhere(snapshot).apply()
                dismissedSignature = snapshot.signature
            },
            onOpenReadiness = onOpenReadiness,
            onAction = actionHandler
        )
    }
}

@Composable
fun DashboardCgmReadinessBanner(
    modifier: Modifier = Modifier,
    onOpenReadiness: () -> Unit
) {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    val snapshot = remember(refreshTick) { buildCgmReadinessSnapshot(context) }
    val items = snapshot.criticalItems
    val prefs = remember(context) { context.getSharedPreferences(CGM_READINESS_PREFS, Context.MODE_PRIVATE) }
    var dismissedSignature by remember { mutableStateOf(prefs.getString(DISMISS_DASHBOARD, null)) }
    val actionHandler = rememberCgmReadinessActionHandler { refreshTick++ }

    RefreshReadinessOnResume { refreshTick++ }
    ClearDismissalWhenReady(
        prefs = prefs,
        key = DISMISS_DASHBOARD,
        shouldClear = items.isEmpty(),
        dismissedSignature = dismissedSignature,
        onCleared = { dismissedSignature = null }
    )

    AnimatedVisibility(
        visible = items.isNotEmpty() && dismissedSignature != snapshot.criticalSignature,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier
    ) {
        CgmReadinessSummaryCard(
            items = items,
            onDismiss = {
                prefs.edit().dismissReadinessEverywhere(snapshot).apply()
                dismissedSignature = snapshot.criticalSignature
            },
            onOpenReadiness = onOpenReadiness,
            onAction = actionHandler,
        )
    }
}

@Composable
fun CgmReadinessSetupBanner(
    modifier: Modifier = Modifier,
    includeLibreNfc: Boolean = false,
    onOpenReadiness: () -> Unit
) {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    val snapshot = remember(refreshTick, includeLibreNfc) {
        buildCgmReadinessSnapshot(context, includeLibreNfc = includeLibreNfc)
    }
    val items = snapshot.attentionItems
    val prefs = remember(context) { context.getSharedPreferences(CGM_READINESS_PREFS, Context.MODE_PRIVATE) }
    var dismissedSignature by remember { mutableStateOf(prefs.getString(DISMISS_SETUP, null)) }
    val actionHandler = rememberCgmReadinessActionHandler { refreshTick++ }

    RefreshReadinessOnResume { refreshTick++ }
    ClearDismissalWhenReady(
        prefs = prefs,
        key = DISMISS_SETUP,
        shouldClear = items.isEmpty(),
        dismissedSignature = dismissedSignature,
        onCleared = { dismissedSignature = null }
    )

    AnimatedVisibility(
        visible = items.isNotEmpty() && dismissedSignature != snapshot.signature,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier
    ) {
        CgmReadinessSummaryCard(
            items = items,
            onDismiss = {
                prefs.edit().dismissReadinessEverywhere(snapshot).apply()
                dismissedSignature = snapshot.signature
            },
            onOpenReadiness = onOpenReadiness,
            onAction = actionHandler,
        )
    }
}

@Composable
private fun CgmReadinessSummaryCard(
    items: List<CgmReadinessItem>,
    onDismiss: () -> Unit,
    onOpenReadiness: () -> Unit,
    onAction: (CgmReadinessAction) -> Unit,
) {
    // Keep the quick action tied to the issue being described, even with several checks pending.
    val issue = items.minByOrNull { it.status } ?: return
    val dismiss = stringResource(R.string.cgm_readiness_dismiss_action)
    val review = if (items.size == 1) {
        stringResource(R.string.cgm_readiness_review_action)
    } else {
        stringResource(R.string.cgm_readiness_review_count, items.size)
    }
    val colors = MaterialTheme.colorScheme
    val accent = issue.status.statusColor()
    val container = issue.status.containerColor()
    val foreground = when (issue.status) {
        CgmReadinessStatus.Critical -> colors.onErrorContainer
        CgmReadinessStatus.Warning -> colors.onSurface
        else -> colors.onSecondaryContainer
    }.readableOn(container, colors.onSurface)
    val supporting = colors.onSurfaceVariant.readableOn(container, foreground)
    val actionColor = accent.semanticReadableOn(container, minRatio = 3f)
    val onActionColor = when (issue.status) {
        CgmReadinessStatus.Critical -> colors.onError
        CgmReadinessStatus.Warning -> colors.surface
        else -> colors.onSecondary
    }.readableOn(actionColor, colors.surface)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = DeviceCardDefaults.Shape,
        color = container,
    ) {
        Column(Modifier.padding(top = 4.dp, bottom = 12.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Give the text the illustration's space on narrow screens and at large font scales.
                val showArt = maxWidth >= 160.dp + 192.dp * LocalDensity.current.fontScale
                val severity = stringResource(issue.status.labelRes())
                if (showArt) {
                    // Let the card crop the illustration without making it determine the banner height.
                    Icon(
                        imageVector = issue.action.illustration(),
                        contentDescription = null,
                        tint = accent.copy(alpha = 0.22f),
                        modifier = Modifier.matchParentSize()
                            .wrapContentSize(Alignment.TopEnd, unbounded = true)
                            .offset(x = (-36).dp, y = (-16).dp)
                            .size(120.dp)
                            .rotate(16f),
                    )
                }
                Row(modifier = Modifier.padding(start = 16.dp, end = 4.dp)) {
                    Column(
                        Modifier.weight(1f).padding(top = 12.dp, end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(issue.titleRes),
                            style = if (showArt) MaterialTheme.typography.titleLargeEmphasized
                                else MaterialTheme.typography.titleMediumEmphasized,
                            color = foreground,
                            modifier = Modifier.semantics {
                                heading()
                                stateDescription = severity
                            },
                        )
                        Text(
                            text = stringResource(issue.detailRes),
                            style = MaterialTheme.typography.bodyLarge,
                            color = supporting,
                        )
                    }
                    if (showArt) Spacer(Modifier.width(80.dp))
                    IconButtonTooltip(dismiss) {
                        IconButton(onClick = onDismiss, shapes = IconButtonDefaults.shapes()) {
                            Icon(Symbols.CloseFilled, contentDescription = dismiss, tint = supporting)
                        }
                    }
                }
            }
            AdaptiveButtonRow(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
                if (issue.action != null && issue.actionLabelRes != null) {
                    FilledTonalButton(
                        onClick = { onAction(issue.action) },
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = actionColor,
                            contentColor = onActionColor,
                        ),
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(issue.actionLabelRes), textAlign = TextAlign.Center)
                    }
                }
                TextButton(
                    onClick = onOpenReadiness,
                    modifier = Modifier.wrapContentWidth(),
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.textButtonColors(contentColor = supporting),
                ) {
                    Text(review, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

private fun CgmReadinessAction?.illustration(): ImageVector = when (this) {
    CgmReadinessAction.RequestNotificationPermission,
    CgmReadinessAction.OpenNotificationSettings -> Symbols.NotificationsFilled
    CgmReadinessAction.RequestBlePermissions,
    CgmReadinessAction.EnableBluetooth -> Symbols.BluetoothFilled
    CgmReadinessAction.OpenBatteryOptimization -> Symbols.BatterySaverFilled
    CgmReadinessAction.OpenExactAlarmSettings -> Symbols.AlarmFilled
    CgmReadinessAction.OpenFullScreenIntentSettings -> Symbols.FullscreenFilled
    CgmReadinessAction.OpenDndSettings -> Symbols.DoNotDisturbOnFilled
    CgmReadinessAction.OpenLocationSettings -> Symbols.LocationOnFilled
    CgmReadinessAction.OpenNfcSettings -> Symbols.NfcFilled
    CgmReadinessAction.OpenDataSaverSettings -> Symbols.DataSaverOffFilled
    CgmReadinessAction.OpenOverlaySettings -> Symbols.PhoneAndroidFilled
    CgmReadinessAction.OpenAppSettings, null -> Symbols.SecurityFilled
}

@Composable
private fun ReadinessGroup(
    status: CgmReadinessStatus,
    checks: List<CgmReadinessItem>,
    onAction: (CgmReadinessAction) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = status.statusColor()
    val container = status.containerColor()
    val actionFill = accent.copy(alpha = 0.16f).compositeOver(container)
    val content = accent.semanticReadableOn(container, otherBackground = actionFill)
    val buttonColors = ButtonDefaults.filledTonalButtonColors(containerColor = actionFill, contentColor = content)

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        checks.forEachIndexed { index, check ->
            val position = when {
                checks.size == 1 -> CardPosition.SINGLE
                index == 0 -> CardPosition.TOP
                index == checks.lastIndex -> CardPosition.BOTTOM
                else -> CardPosition.MIDDLE
            }
            Surface(
                shape = cardShape(position, radius = 20.dp),
                color = container,
                contentColor = colors.onSurface,
            ) {
                val inset = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
                if (status == CgmReadinessStatus.Ready) {
                    val ready = stringResource(status.labelRes())
                    Row(
                        modifier = inset.semantics(mergeDescendants = true) { stateDescription = ready },
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(status.symbol(), contentDescription = null, tint = content)
                        Text(stringResource(check.titleRes), style = MaterialTheme.typography.titleMedium)
                    }
                } else {
                    Column(inset, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (index == 0) {
                            Row(
                                modifier = Modifier.semantics(mergeDescendants = true) { heading() },
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(status.symbol(), contentDescription = null, tint = content)
                                Text(
                                    stringResource(status.labelRes()),
                                    style = MaterialTheme.typography.titleMediumEmphasized,
                                    color = content,
                                )
                            }
                        }
                        AdaptiveTrailingRow(
                            modifier = Modifier.fillMaxWidth(),
                            trailingContent = {
                                if (check.action != null && check.actionLabelRes != null) {
                                    val actionLabel = stringResource(check.actionLabelRes)
                                    FilledTonalButton(
                                        onClick = { onAction(check.action) },
                                        modifier = Modifier.semantics { contentDescription = actionLabel },
                                        colors = buttonColors,
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text(stringResource(check.action.shortLabel()), textAlign = TextAlign.Center)
                                    }
                                }
                            },
                        ) {
                            CheckDescription(stringResource(check.titleRes), stringResource(check.detailRes))
                        }
                    }
                }
            }
        }
    }
}

private fun CgmReadinessAction.shortLabel() = when (this) {
    CgmReadinessAction.RequestBlePermissions,
    CgmReadinessAction.RequestNotificationPermission -> R.string.cgm_readiness_allow_action
    CgmReadinessAction.EnableBluetooth -> R.string.cgm_readiness_turn_on_action
    else -> R.string.cgm_readiness_change_action
}

@Composable
private fun CheckDescription(title: String, detail: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            text = detail,
            modifier = Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CgmReadinessStatus.containerColor(): Color {
    val colors = MaterialTheme.colorScheme
    return when (this) {
        CgmReadinessStatus.Critical -> colors.errorContainer.copy(alpha = 0.52f)
            .compositeOver(colors.surfaceContainerHigh)
        CgmReadinessStatus.Warning -> StatusPalette.warning().copy(alpha = 0.16f)
            .compositeOver(colors.surfaceContainerHigh)
        CgmReadinessStatus.Advisory -> colors.secondaryContainer
        CgmReadinessStatus.Ready -> StatusPalette.success().copy(alpha = 0.16f)
            .compositeOver(colors.surfaceContainerHigh)
    }
}

private fun CgmReadinessStatus.symbol(): ImageVector = when (this) {
    CgmReadinessStatus.Critical -> Symbols.ErrorFilled
    CgmReadinessStatus.Warning -> Symbols.WarningAmberFilled
    CgmReadinessStatus.Ready -> Symbols.CheckCircleFilled
    CgmReadinessStatus.Advisory -> Symbols.InfoFilled
}

@Composable
private fun CgmReadinessStatus.statusColor(): Color = when (this) {
    CgmReadinessStatus.Ready -> StatusPalette.success()
    CgmReadinessStatus.Critical -> MaterialTheme.colorScheme.error
    CgmReadinessStatus.Warning -> StatusPalette.warning()
    CgmReadinessStatus.Advisory -> MaterialTheme.colorScheme.secondary
}

private fun CgmReadinessStatus.labelRes(): Int {
    return when (this) {
        CgmReadinessStatus.Ready -> R.string.cgm_readiness_status_ready
        CgmReadinessStatus.Critical -> R.string.cgm_readiness_status_critical
        CgmReadinessStatus.Warning -> R.string.cgm_readiness_status_warning
        CgmReadinessStatus.Advisory -> R.string.cgm_readiness_status_recommended
    }
}

@Composable
private fun rememberCgmReadinessActionHandler(onChanged: () -> Unit): (CgmReadinessAction) -> Unit {
    val context = LocalContext.current
    val blePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onChanged()
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        onChanged()
    }
    val activityLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        onChanged()
    }

    return remember(context, onChanged) {
        { action ->
            when (action) {
                CgmReadinessAction.RequestBlePermissions -> {
                    blePermissionLauncher.launch(requiredBleRuntimePermissions())
                }
                CgmReadinessAction.RequestNotificationPermission -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        onChanged()
                    }
                }
                CgmReadinessAction.EnableBluetooth -> {
                    activityLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                }
                else -> {
                    context.startReadinessSettingsActivity(action)
                    onChanged()
                }
            }
        }
    }
}

@Composable
private fun RefreshReadinessOnResume(onResume: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, onResume) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun ClearDismissalWhenReady(
    prefs: android.content.SharedPreferences,
    key: String,
    shouldClear: Boolean,
    dismissedSignature: String?,
    onCleared: () -> Unit
) {
    LaunchedEffect(shouldClear, dismissedSignature) {
        if (shouldClear && dismissedSignature != null) {
            prefs.edit().remove(key).apply()
            onCleared()
        }
    }
}

private fun buildCgmReadinessSnapshot(
    context: Context,
    includeLibreNfc: Boolean = false
): CgmReadinessSnapshot {
    val appContext = context.applicationContext
    val shouldCheckNfc = includeLibreNfc || hasActiveLibreSensor()
    return CgmReadinessSnapshot(
        listOf(
            blePermissionItem(appContext),
            bluetoothItem(appContext),
            legacyLocationServicesItem(appContext),
            appNotificationItem(appContext),
            exactAlarmItem(appContext),
            fullScreenIntentItem(appContext),
            batteryOptimizationItem(appContext),
            dndItem(appContext),
            overlayItem(appContext),
            dataSaverItem(appContext),
            if (shouldCheckNfc) nfcItem(appContext) else null,
        ).filterNotNull()
    )
}

private fun hasActiveLibreSensor(): Boolean {
    return runCatching {
        Natives.activeSensors()
            ?.filterNotNull()
            ?.any(::isLibreSensorId) == true
    }.getOrDefault(false)
}

private fun isLibreSensorId(sensorId: String): Boolean {
    val kind = runCatching {
        SensorSourceResolver.resolveSensorKind(
            sensorId,
            SensorSourceResolver.SENSOR_KIND_UNKNOWN
        )
    }.getOrDefault(SensorSourceResolver.SENSOR_KIND_UNKNOWN)
    if (kind != SensorSourceResolver.SENSOR_KIND_UNKNOWN) {
        // Includes the managed families, which native alone calls Libre 2 by elimination.
        return SensorSourceResolver.isLibreKind(kind)
    }
    val sensorPtr = runCatching { Natives.str2sensorptr(sensorId) }.getOrDefault(0L)
    if (sensorPtr != 0L) {
        val nativeKind = runCatching { Natives.getSensorptrLibreVersion(sensorPtr) }
            .getOrDefault(SensorSourceResolver.SENSOR_KIND_UNKNOWN)
        return nativeKind == SensorSourceResolver.SENSOR_KIND_LIBRE2 ||
            nativeKind == SensorSourceResolver.SENSOR_KIND_LIBRE3
    }
    return false
}

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
private fun bluetoothItem(context: Context): CgmReadinessItem? {
    if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
    ) {
        return null
    }
    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    val adapter = manager?.adapter ?: BluetoothAdapter.getDefaultAdapter()
    val ready = adapter?.isEnabled == true
    return CgmReadinessItem(
        id = "bluetooth",
        titleRes = if (ready) R.string.settings_bluetooth_section else R.string.cgm_readiness_bluetooth_off,
        detailRes = R.string.cgm_readiness_bluetooth_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = if (ready) null else CgmReadinessAction.EnableBluetooth,
        actionLabelRes = if (ready) null else R.string.cgm_readiness_enable_bluetooth_action
    )
}

private fun blePermissionItem(context: Context): CgmReadinessItem? {
    val required = requiredBleRuntimePermissions()
    if (required.isEmpty()) return null
    val ready = required.all { permission ->
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
    val titleRes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        R.string.cgm_readiness_nearby_title
    } else {
        R.string.cgm_readiness_location_permission_title
    }
    val detailRes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        R.string.cgm_readiness_nearby_detail
    } else {
        R.string.cgm_readiness_location_permission_detail
    }
    return CgmReadinessItem(
        id = "ble_permissions",
        titleRes = titleRes,
        detailRes = detailRes,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = if (ready) null else CgmReadinessAction.RequestBlePermissions,
        actionLabelRes = if (ready) null else R.string.cgm_readiness_allow_action
    )
}

private fun legacyLocationServicesItem(context: Context): CgmReadinessItem? {
    if (Build.VERSION.SDK_INT !in Build.VERSION_CODES.M..Build.VERSION_CODES.R) return null
    val ready = context.isLocationEnabledCompat()
    return CgmReadinessItem(
        id = "location_services",
        titleRes = R.string.cgm_readiness_location_services_title,
        detailRes = R.string.cgm_readiness_location_services_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = if (ready) null else CgmReadinessAction.OpenLocationSettings,
        actionLabelRes = if (ready) null else R.string.cgm_readiness_open_location_action
    )
}

private fun appNotificationItem(context: Context): CgmReadinessItem {
    if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
        return CgmReadinessItem(
            id = "notification_permission",
            titleRes = R.string.cgm_readiness_notifications_off,
            detailRes = R.string.cgm_readiness_notification_permission_detail,
            status = CgmReadinessStatus.Critical,
            action = CgmReadinessAction.RequestNotificationPermission,
            actionLabelRes = R.string.cgm_readiness_allow_action,
        )
    }
    val ready = NotificationManagerCompat.from(context).areNotificationsEnabled()
    return CgmReadinessItem(
        id = "notifications",
        titleRes = if (ready) R.string.cgm_readiness_notifications_title else R.string.cgm_readiness_notifications_off,
        detailRes = R.string.cgm_readiness_notification_permission_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = if (ready) null else CgmReadinessAction.OpenNotificationSettings,
        actionLabelRes = if (ready) null else R.string.cgm_readiness_open_notifications_action
    )
}

private fun exactAlarmItem(context: Context): CgmReadinessItem? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
    val ready = alarmManager?.canScheduleExactAlarms() != false
    return CgmReadinessItem(
        id = "exact_alarms",
        titleRes = R.string.cgm_readiness_exact_alarm_title,
        detailRes = R.string.cgm_readiness_exact_alarm_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = if (ready) null else CgmReadinessAction.OpenExactAlarmSettings,
        actionLabelRes = if (ready) null else R.string.cgm_readiness_open_alarm_action
    )
}

private fun fullScreenIntentItem(context: Context): CgmReadinessItem? {
    // Since Android 14 the manifest declaration alone no longer grants
    // USE_FULL_SCREEN_INTENT; it can be missing after install and is taken away
    // again by app updates, so it is re-checked on every snapshot, not cached.
    if (!FullScreenIntentReadiness.shouldCheck(Build.VERSION.SDK_INT, isFullScreenDeliveryEnabledForAnyAlert())) {
        return null
    }
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    val ready = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
        manager?.canUseFullScreenIntent() != false
    return CgmReadinessItem(
        id = "full_screen_intent",
        titleRes = R.string.cgm_readiness_full_screen_title,
        detailRes = R.string.cgm_readiness_full_screen_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = if (ready) null else CgmReadinessAction.OpenFullScreenIntentSettings,
        actionLabelRes = if (ready) null else R.string.cgm_readiness_open_full_screen_action
    )
}

private fun isFullScreenDeliveryEnabledForAnyAlert(): Boolean {
    val alerts = AlertType.settingsEntries.map { AlertRepository.loadConfig(it) }
    val customAlerts = runCatching { CustomAlertRepository.getAll() }.getOrDefault(emptyList())
    return FullScreenIntentReadiness.anyAlertUsesFullScreen(alerts, customAlerts)
}

private fun batteryOptimizationItem(context: Context): CgmReadinessItem? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val ready = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    return CgmReadinessItem(
        id = "battery_optimization",
        titleRes = if (ready) R.string.cgm_readiness_battery_unrestricted else R.string.cgm_readiness_battery_restricted,
        detailRes = R.string.cgm_readiness_battery_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = if (ready) null else CgmReadinessAction.OpenBatteryOptimization,
        actionLabelRes = if (ready) null else R.string.cgm_readiness_open_battery_action
    )
}

private fun dndItem(context: Context): CgmReadinessItem? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
    if (!isDndOverrideEnabledForAnyAlert()) return null

    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    val ready = manager?.isNotificationPolicyAccessGranted == true
    return CgmReadinessItem(
        id = "dnd_access",
        titleRes = R.string.cgm_readiness_dnd_title,
        detailRes = R.string.cgm_readiness_dnd_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Warning,
        action = if (ready) null else CgmReadinessAction.OpenDndSettings,
        actionLabelRes = if (ready) null else R.string.cgm_readiness_open_dnd_action
    )
}

private fun isDndOverrideEnabledForAnyAlert(): Boolean {
    return AlertType.settingsEntries.any { type ->
        val config = AlertRepository.loadConfig(type)
        config.enabled && config.overrideDND
    }
}

private fun overlayItem(context: Context): CgmReadinessItem? {
    val prefs = context.getSharedPreferences("tk.glucodata_preferences", Context.MODE_PRIVATE)
    val enabled = prefs.getBoolean(FloatingSettingsRepository.KEY_ENABLED, false)
    // One permission serves both uses, so it gets one row. Alarms are the more important one.
    val alarmsNeedIt = FullScreenIntentReadiness.alarmsNeedOverlay(
        Build.VERSION.SDK_INT, isFullScreenDeliveryEnabledForAnyAlert())
    if (!enabled && !alarmsNeedIt) return null
    val ready = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
    return CgmReadinessItem(
        id = "overlay",
        titleRes = if (alarmsNeedIt) {
            R.string.cgm_readiness_alarm_over_apps_title
        } else {
            R.string.cgm_readiness_overlay_title
        },
        detailRes = if (alarmsNeedIt) {
            R.string.cgm_readiness_alarm_over_apps_detail
        } else {
            R.string.cgm_readiness_overlay_detail
        },
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Warning,
        action = if (ready) null else CgmReadinessAction.OpenOverlaySettings,
        actionLabelRes = if (ready) null else R.string.cgm_readiness_open_overlay_action
    )
}

private fun dataSaverItem(context: Context): CgmReadinessItem? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val restricted = manager?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    return CgmReadinessItem(
        id = "data_saver",
        titleRes = R.string.cgm_readiness_data_saver_title,
        detailRes = R.string.cgm_readiness_data_saver_detail,
        status = if (restricted) CgmReadinessStatus.Advisory else CgmReadinessStatus.Ready,
        action = if (restricted) CgmReadinessAction.OpenDataSaverSettings else null,
        actionLabelRes = if (restricted) R.string.cgm_readiness_open_data_saver_action else null
    )
}

private fun nfcItem(context: Context): CgmReadinessItem? {
    val adapter = NfcAdapter.getDefaultAdapter(context) ?: return null
    val ready = adapter.isEnabled
    return CgmReadinessItem(
        id = "nfc",
        titleRes = R.string.cgm_readiness_nfc_title,
        detailRes = R.string.cgm_readiness_nfc_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Advisory,
        action = if (ready) null else CgmReadinessAction.OpenNfcSettings,
        actionLabelRes = if (ready) null else R.string.cgm_readiness_open_nfc_action
    )
}

private fun requiredBleRuntimePermissions(): Array<String> {
    return when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        else -> emptyArray()
    }
}

private fun Context.isLocationEnabledCompat(): Boolean {
    val manager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        manager.isLocationEnabled
    } else {
        @Suppress("DEPRECATION")
        manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }
}

private fun Context.startReadinessSettingsActivity(action: CgmReadinessAction) {
    val packageUri = Uri.parse("package:$packageName")
    val intent = when (action) {
        CgmReadinessAction.OpenBatteryOptimization -> {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri)
        }
        CgmReadinessAction.OpenExactAlarmSettings -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
            }
        }
        CgmReadinessAction.OpenFullScreenIntentSettings -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
            }
        }
        CgmReadinessAction.OpenNotificationSettings -> {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
        CgmReadinessAction.OpenDndSettings -> {
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        }
        CgmReadinessAction.OpenLocationSettings -> {
            Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        }
        CgmReadinessAction.OpenNfcSettings -> {
            Intent(Settings.ACTION_NFC_SETTINGS)
        }
        CgmReadinessAction.OpenDataSaverSettings -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, packageUri)
            } else {
                Intent(Settings.ACTION_SETTINGS)
            }
        }
        CgmReadinessAction.OpenOverlaySettings -> {
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri)
        }
        CgmReadinessAction.OpenAppSettings -> {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        }
        CgmReadinessAction.RequestBlePermissions,
        CgmReadinessAction.RequestNotificationPermission,
        CgmReadinessAction.EnableBluetooth -> return
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.cgm_readiness_settings_unavailable), Toast.LENGTH_LONG).show()
        }
    } catch (_: SecurityException) {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.cgm_readiness_settings_unavailable), Toast.LENGTH_LONG).show()
        }
    }
}
