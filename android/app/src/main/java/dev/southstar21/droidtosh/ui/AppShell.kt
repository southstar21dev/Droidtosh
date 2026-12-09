package dev.southstar21.droidtosh.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.ShortNavigationBarItemDefaults
import androidx.compose.material3.WideNavigationRailItemDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.southstar21.droidtosh.BuildConfig
import dev.southstar21.droidtosh.background.BackgroundSettings
import dev.southstar21.droidtosh.R
import dev.southstar21.droidtosh.ui.components.LocalAnimationsPaused
import dev.southstar21.droidtosh.clipboard.SendClipboardActivity
import dev.southstar21.droidtosh.launch.OverlayPermission
import dev.southstar21.droidtosh.push.UnifiedPushController
import dev.southstar21.droidtosh.transport.ConnectionState
import androidx.compose.foundation.layout.Arrangement
import dev.southstar21.droidtosh.ui.theme.DroidIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** The paired app: Home, Transfers and Settings, with Diagnostics as a detail page of Settings. */
@Composable
fun MainShell(
    state: AppState,
    requestedDestination: Destination?,
    onDestinationHandled: () -> Unit,
    requestedPage: Page? = null,
    onPageHandled: () -> Unit = {},
) {
    val connection by state.connectionState.collectAsStateWithLifecycle()
    val details by state.connectionDetails.collectAsStateWithLifecycle()
    val permissions by state.permissionStatus.collectAsStateWithLifecycle()
    val clipboardEnabled by state.clipboardEnabled.collectAsStateWithLifecycle()
    val batteryOptimizationIgnored by state.batteryOptimizationIgnored.collectAsStateWithLifecycle()
    val overlayAllowed by state.overlayAllowed.collectAsStateWithLifecycle()
    val vendorBatteryHandled by state.vendorBatteryHandled.collectAsStateWithLifecycle()
    val filesReceiveEnabled by state.filesReceiveEnabled.collectAsStateWithLifecycle()
    val transfers by state.transfers.collectAsStateWithLifecycle()
    val findEnabled by state.findEnabled.collectAsStateWithLifecycle()
    val findRinging by state.findRinging.collectAsStateWithLifecycle()
    val fullScreenAllowed by state.fullScreenAllowed.collectAsStateWithLifecycle()
    val pairingMode by state.pairingMode.collectAsStateWithLifecycle()
    val update by state.update.collectAsStateWithLifecycle()
    val betaUpdates by state.betaUpdates.collectAsStateWithLifecycle()
    val wake by state.wake.collectAsStateWithLifecycle()
    var lastMacName by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(connection) {
        (connection as? ConnectionState.Connected)?.macName?.takeIf { it.isNotBlank() }?.let { lastMacName = it }
    }
    // Relative labels ("for 12 min") only need minute precision.
    val now by produceState(System.currentTimeMillis(), details) {
        value = System.currentTimeMillis()
        while (true) {
            delay(15_000)
            value = System.currentTimeMillis()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        state.refreshPermissions()
        state.refreshWake()
    }

    val ui = DroidUiState(
        connection = connection,
        details = details,
        lastMacName = lastMacName,
        permissions = permissions,
        clipboardEnabled = clipboardEnabled,
        filesReceiveEnabled = filesReceiveEnabled,
        findEnabled = findEnabled,
        findRinging = findRinging,
        fullScreenAllowed = fullScreenAllowed,
        batteryOptimizationIgnored = batteryOptimizationIgnored,
        oemVendor = state.oemVendor,
        vendorBatteryHandled = vendorBatteryHandled,
        overlayAllowed = overlayAllowed,
        transfers = transfers,
        connectionMode = pairingMode?.mode,
        relayAvailable = pairingMode?.relayAvailable ?: true,
        relayAddress = pairingMode?.relayAddress,
        relayFingerprint = pairingMode?.relayFingerprint,
        wake = wake.takeIf { pairingMode != null },
        versionName = BuildConfig.VERSION_NAME,
        update = update,
        betaUpdates = betaUpdates,
        nowMs = now,
    )
    val actions = rememberAppActions(state)

    var destination by rememberSaveable { mutableStateOf(Destination.Home) }
    var page by rememberSaveable { mutableStateOf<Page?>(null) }
    LaunchedEffect(requestedDestination) {
        if (requestedDestination != null) {
            destination = requestedDestination
            page = null
            onDestinationHandled()
        }
    }
    LaunchedEffect(requestedPage) {
        if (requestedPage != null) {
            page = requestedPage
            onPageHandled()
        }
    }

    MainScaffold(
        ui = ui,
        actions = actions,
        destination = destination,
        onDestinationChange = { destination = it },
        page = page,
        onPageChange = { page = it },
        diagnostics = {
            val snapshot by state.diagnostics.collectAsStateWithLifecycle()
            DiagnosticsScreen(snapshot = snapshot, actions = actions, onBack = { page = Page.Connection })
        },
    )
}

@Composable
private fun rememberAppActions(state: AppState): AppActions {
    val context = LocalContext.current
    val permissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { state.refreshPermissions() }
    val pickFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) state.sendFiles(uris) }
    val pickFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> if (uri != null) state.sendFolder(uri) }

    return remember(state, context) {
        AppActions(
            requestPermissions = { permissionsLauncher.launch(it) },
            openNotificationAccess = {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            },
            openBatteryOptimization = {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            },
            openVendorBattery = {
                BackgroundSettings.openVendorSettings(context)
                state.refreshPermissions()
            },
            openOverlaySettings = { context.startActivity(OverlayPermission.settingsIntent(context)) },
            openFullScreenSettings = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        Uri.fromParts("package", context.packageName, null),
                    )
                )
            },
            sendFiles = { pickFilesLauncher.launch(arrayOf("*/*")) },
            sendFolder = { pickFolderLauncher.launch(null) },
            // The same path as the connection notification's "Send clipboard" action.
            sendClipboard = { context.startActivity(Intent(context, SendClipboardActivity::class.java)) },
            cancelTransfer = state::cancelTransfer,
            clearFinishedTransfers = state::clearFinishedTransfers,
            setClipboardEnabled = state::setClipboardEnabled,
            setFilesReceiveEnabled = state::setFilesReceiveEnabled,
            setFindEnabled = state::setFindEnabled,
            setConnectionMode = state::setConnectionMode,
            setWakeProvider = state::setWakeProvider,
            pickDistributor = {
                var host: Context? = context
                while (host is ContextWrapper && host !is Activity) host = host.baseContext
                (host as? Activity)?.let { UnifiedPushController.pickDistributor(it) { state.refreshWake() } }
            },
            stopRinging = state::stopRinging,
            reconnectNow = state::reconnectNow,
            unpair = state::unpair,
            copyDiagnosticsReport = {
                state.diagnosticsReport { report ->
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Droidtosh diagnostics", report))
                    Toast.makeText(context, R.string.diagnostics_report_copied, Toast.LENGTH_SHORT).show()
                }
            },
            shareDiagnosticsLogs = { state.shareDiagnosticsLogs { intent -> context.startActivity(intent) } },
            checkForUpdates = state::checkForUpdates,
            installUpdate = state::installUpdate,
            setBetaUpdates = state::setBetaUpdates,
        )
    }
}


private val WideLayoutMinWidth = 600.dp

/**
 * Stateless shell: adaptive navigation (bottom bar or rail) over four tabs, and the pages that
 * open over them (Connection from the Mac card, Settings from the gear, Diagnostics from
 * Connection).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun MainScaffold(
    ui: DroidUiState,
    actions: AppActions,
    destination: Destination,
    onDestinationChange: (Destination) -> Unit,
    page: Page?,
    onPageChange: (Page?) -> Unit,
    diagnostics: @Composable () -> Unit,
) {
    BackHandler(enabled = destination != Destination.Home && page == null) {
        onDestinationChange(Destination.Home)
    }
    val activeCount = ui.activeTransfers.size

    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()

    // While a page is open the tabs underneath must not be reachable by TalkBack or keyboard focus.
    val tabsModifier = if (page != null) {
        Modifier
            .clearAndSetSemantics {}
            .focusProperties {
                canFocus = false
                enter = { FocusRequester.Cancel }
            }
            .focusGroup()
    } else {
        Modifier
    }
    CompositionLocalProvider(LocalAnimationsPaused provides (page != null)) {
        BoxWithConstraints(Modifier.fillMaxSize().then(tabsModifier)) {
            val wide = maxWidth >= WideLayoutMinWidth
            val content: @Composable (PaddingValues) -> Unit = { padding ->
                AnimatedContent(
                    targetState = destination,
                    transitionSpec = {
                        (fadeIn(effects) + scaleIn(spatial, initialScale = 0.96f)).togetherWith(fadeOut(fastEffects))
                    },
                    label = "destination",
                ) { target ->
                    val screenModifier = Modifier
                        .fillMaxSize()
                        .wrapContentWidth(Alignment.CenterHorizontally)
                        .widthIn(max = 720.dp)
                    when (target) {
                        Destination.Home -> HomeScreen(
                            ui = ui,
                            actions = actions,
                            onOpenTransfers = { onDestinationChange(Destination.Transfers) },
                            onOpenConnection = { onPageChange(Page.Connection) },
                            onOpenSettings = { onPageChange(Page.Settings) },
                            modifier = screenModifier,
                            contentPadding = padding,
                        )
                        Destination.Transfers -> TransfersScreen(ui, actions, screenModifier, padding)
                        Destination.Notifications -> NotificationsScreen(ui, actions, screenModifier, padding)
                        Destination.Calls -> CallsScreen(ui, actions, screenModifier, padding)
                    }
                }
            }

            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    WideNavigationRail(
                        arrangement = Arrangement.Center,
                    ) {
                        Destination.entries.forEach { item ->
                            WideNavigationRailItem(
                                selected = destination == item,
                                onClick = { onDestinationChange(item) },
                                icon = { NavIcon(item, activeCount) },
                                label = { Text(destinationLabel(item)) },
                                railExpanded = false,
                                colors = WideNavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimary,
                                    selectedIndicatorColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                ),
                            )
                        }
                    }
                    Scaffold(modifier = Modifier.weight(1f)) { padding -> content(padding) }
                }
            } else {
                Scaffold(
                    bottomBar = {
                        ShortNavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                            Destination.entries.forEach { item ->
                                ShortNavigationBarItem(
                                    selected = destination == item,
                                    onClick = { onDestinationChange(item) },
                                    icon = { NavIcon(item, activeCount) },
                                    label = { Text(destinationLabel(item)) },
                                    colors = ShortNavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.onPrimary,
                                        selectedIndicatorColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    ),
                                )
                            }
                        }
                    },
                ) { padding -> content(padding) }
            }
        }
    }

    // The last page shown stays on screen while the overlay animates out.
    var shownPage by remember { mutableStateOf(page) }
    if (page != null) shownPage = page
    PageOverlay(
        page = page,
        onDismiss = { onPageChange(if (page == Page.Diagnostics) Page.Connection else null) },
    ) {
        AnimatedContent(
            targetState = shownPage,
            transitionSpec = { (fadeIn(effects) + scaleIn(spatial, initialScale = 0.97f)).togetherWith(fadeOut(fastEffects)) },
            label = "page",
        ) { current ->
            when (current) {
                Page.Connection -> ConnectionScreen(
                    ui = ui,
                    actions = actions,
                    onBack = { onPageChange(null) },
                    onOpenDiagnostics = { onPageChange(Page.Diagnostics) },
                )
                Page.Settings -> SettingsScreen(ui = ui, actions = actions, onBack = { onPageChange(null) })
                Page.Diagnostics -> diagnostics()
                null -> Unit
            }
        }
    }
}

/** A page slides over the shell and follows the predictive-back gesture as it goes. */
@Composable
private fun PageOverlay(page: Page?, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val visible = page != null
    val backProgress = remember { Animatable(0f) }
    // The edge of the gesture in flight; null for the back key and 3-button navigation.
    var swipeEdge by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    // Settles the page back to rest. It runs in the composition's scope because the handler's own
    // coroutine is already cancelled when a gesture is abandoned, and a new gesture's snapTo cuts it short.
    fun settle() {
        scope.launch {
            backProgress.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
            swipeEdge = null
        }
    }
    PredictiveBackHandler(enabled = visible) { events: Flow<BackEventCompat> ->
        try {
            events.collect { event ->
                swipeEdge = event.swipeEdge
                backProgress.snapTo(event.progress)
            }
            // Committed: keep the dragged pose and let the exit carry on from it, toward the same side.
            // Back from Diagnostics lands on Connection, which stays open and settles in LaunchedEffect(page).
            onDismiss()
        } catch (cancelled: CancellationException) {
            settle()
            throw cancelled
        }
    }
    val lastPage = remember { arrayOfNulls<Page>(1) }
    LaunchedEffect(page) {
        val previous = lastPage[0]
        lastPage[0] = page
        when {
            page == null -> Unit
            // Opened fresh: drop whatever pose the last exit left behind.
            previous == null -> {
                backProgress.snapTo(0f)
                swipeEdge = null
            }
            // Moved between pages while open (Diagnostics back to Connection): spring back to full size.
            else -> settle()
        }
    }
    val density = LocalDensity.current
    val maxShift = with(density) { 24.dp.toPx() }
    val shape = MaterialTheme.shapes.extraLarge
    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(MaterialTheme.motionScheme.defaultSpatialSpec()) { it / 4 } + fadeIn(),
        exit = slideOutHorizontally(MaterialTheme.motionScheme.fastSpatialSpec()) { BackMotion.exitOffset(swipeEdge, it / 4) } + fadeOut(),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val progress = backProgress.value
                    val scale = BackMotion.scale(progress)
                    scaleX = scale
                    scaleY = scale
                    translationX = BackMotion.translationX(swipeEdge, progress, maxShift)
                    if (progress > 0f) {
                        this.shape = shape
                        clip = true
                    }
                },
            color = MaterialTheme.colorScheme.surface,
        ) { content() }
    }
}

@Composable
private fun NavIcon(destination: Destination, activeTransfers: Int) {
    val icon: ImageVector = when (destination) {
        Destination.Home -> Icons.Default.Home
        Destination.Transfers -> DroidIcons.Transfers
        Destination.Notifications -> Icons.Default.Notifications
        Destination.Calls -> Icons.Default.Call
    }
    if (destination == Destination.Transfers && activeTransfers > 0) {
        BadgedBox(badge = { Badge { Text(activeTransfers.toString()) } }) {
            Icon(icon, contentDescription = null)
        }
    } else {
        Icon(icon, contentDescription = null)
    }
}

@Composable
private fun destinationLabel(destination: Destination): String = when (destination) {
    Destination.Home -> stringResource(R.string.nav_home)
    Destination.Transfers -> stringResource(R.string.nav_files)
    Destination.Notifications -> stringResource(R.string.nav_notifications)
    Destination.Calls -> stringResource(R.string.nav_calls)
}
