package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.model.TvProfile
import com.example.ui.BridgeViewModel
import com.example.ui.components.CrashRecoveryBanner
import com.example.ui.components.DiagnosticLogViewerSheet
import com.example.ui.components.LocalAppResources
import com.example.ui.components.LogViewerTab
import com.example.ui.components.StatusPill
import com.example.ui.components.TvSetupGuideDialog
import com.example.ui.components.copyToClipboard
import com.example.ui.components.detectDeviceLanguage
import com.example.ui.components.rememberLocalizedContext
import com.example.ui.components.resolveScreenFormInfo
import com.example.ui.components.tr
import com.example.ui.screens.DiagnosticsScreen
import com.example.ui.screens.ServerHubScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TranscodeBridgeScreen
import com.example.ui.theme.StreamBridgeTheme
import com.example.ui.theme.resolveIsDarkTheme

const val ROUTE_SERVER = "server"
const val ROUTE_BRIDGE = "bridge"
const val ROUTE_DIAGNOSTICS = "diagnostics"
const val ROUTE_SETTINGS = "settings"

private data class NavDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val TopDestinations = listOf(
    NavDestination(ROUTE_SERVER, R.string.nav_server, Icons.Filled.Router, Icons.Outlined.Router),
    NavDestination(ROUTE_BRIDGE, R.string.nav_bridge, Icons.Filled.AutoFixHigh, Icons.Outlined.AutoFixHigh),
    NavDestination(ROUTE_DIAGNOSTICS, R.string.nav_diagnostics, Icons.Filled.MonitorHeart, Icons.Outlined.MonitorHeart),
    NavDestination(ROUTE_SETTINGS, R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            StreamBridgeAppHost(
                onUpdateSystemBars = { isDark ->
                    val transparent = Color.Transparent.toArgb()
                    if (isDark) {
                        enableEdgeToEdge(
                            statusBarStyle = SystemBarStyle.dark(transparent),
                            navigationBarStyle = SystemBarStyle.dark(transparent)
                        )
                    } else {
                        enableEdgeToEdge(
                            statusBarStyle = SystemBarStyle.light(transparent, transparent),
                            navigationBarStyle = SystemBarStyle.light(transparent, transparent)
                        )
                    }
                }
            )
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            (application as? StreamBridgeApp)?.runSessionCleanup(
                trigger = if (isFinishing) "App Exit" else "Session Backgrounded",
                respectAutoSetting = true,
                onlyIfIdle = true
            )
        }
    }

    override fun onDestroy() {
        if (!isChangingConfigurations && isFinishing) {
            (application as? StreamBridgeApp)?.runSessionCleanup(
                trigger = "App Exit",
                respectAutoSetting = true,
                onlyIfIdle = true
            )
        }
        super.onDestroy()
    }
}

@Composable
private fun StreamBridgeAppHost(
    onUpdateSystemBars: (Boolean) -> Unit,
    viewModel: BridgeViewModel = viewModel()
) {
    val config by viewModel.config.collectAsStateWithLifecycle()
    val isDark = resolveIsDarkTheme(config.themeMode)
    val detectedDeviceLanguage = remember { detectDeviceLanguage() }
    val localizedContext = rememberLocalizedContext(config.appLanguage)

    LaunchedEffect(isDark) {
        onUpdateSystemBars(isDark)
    }

    CompositionLocalProvider(
        LocalAppResources provides localizedContext.resources
    ) {
        StreamBridgeTheme(
            darkTheme = isDark,
            useMaterialYou = config.useMaterialYou,
            colorMixLevel = config.colorMixLevel
        ) {
            StreamBridgeRoot(
                viewModel = viewModel,
                isDarkTheme = isDark,
                detectedDeviceLanguage = detectedDeviceLanguage
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StreamBridgeRoot(
    viewModel: BridgeViewModel = viewModel(),
    isDarkTheme: Boolean = true,
    detectedDeviceLanguage: com.example.data.model.AppLanguage = remember { detectDeviceLanguage() }
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: ROUTE_SERVER

    val serverStats by viewModel.serverStats.collectAsStateWithLifecycle()
    val activeSwarms by viewModel.activeSwarms.collectAsStateWithLifecycle()
    val torrentEngineStatus by viewModel.torrentEngineStatus.collectAsStateWithLifecycle()
    val config by viewModel.config.collectAsStateWithLifecycle()
    val bridgedMedia by viewModel.bridgedMedia.collectAsStateWithLifecycle()
    val requestLogs by viewModel.requestLogs.collectAsStateWithLifecycle()
    val activeTranscode by viewModel.activeTranscode.collectAsStateWithLifecycle()
    val memoryReport by viewModel.memoryReport.collectAsStateWithLifecycle()
    val socTelemetry by viewModel.socTelemetry.collectAsStateWithLifecycle()
    val detectedSoc by viewModel.detectedSoc.collectAsStateWithLifecycle()
    val hardwareCodecs by viewModel.hardwareCodecs.collectAsStateWithLifecycle()
    val selfTestChecks by viewModel.selfTestChecks.collectAsStateWithLifecycle()
    val isProbing by viewModel.isProbing.collectAsStateWithLifecycle()
    val isRunningSelfTest by viewModel.isRunningSelfTest.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val urlInput by viewModel.urlInput.collectAsStateWithLifecycle()
    val titleInput by viewModel.titleInput.collectAsStateWithLifecycle()
    val diagnosticEvents by viewModel.diagnosticEvents.collectAsStateWithLifecycle()
    val latestCrash by viewModel.latestCrash.collectAsStateWithLifecycle()
    val unacknowledgedCrash by viewModel.unacknowledgedCrash.collectAsStateWithLifecycle()
    val redactLocalIps by viewModel.redactLocalIps.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var showTvGuideDialog by remember { mutableStateOf(false) }
    var logViewerTab by remember { mutableStateOf<LogViewerTab?>(null) }

    val toastLogSaved = tr(R.string.toast_log_saved)
    val toastLogSaveFailed = tr(R.string.toast_log_save_failed)
    val toastLogShareFailed = tr(R.string.toast_log_share_failed)
    val toastLogCopied = tr(R.string.toast_log_copied)
    val toastDiagLogsCleared = tr(R.string.toast_diag_logs_cleared)
    val shareLogChooserTitle = tr(R.string.share_log_chooser_title)

    val saveLogLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            viewModel.saveDiagnosticReportToUri(uri) { ok ->
                viewModel.showMessage(if (ok) toastLogSaved else toastLogSaveFailed)
            }
        }
    }

    val handleSaveLogFile: () -> Unit = {
        runCatching {
            saveLogLauncher.launch(viewModel.defaultDiagnosticFilename())
        }.onFailure {
            viewModel.showMessage(toastLogSaveFailed)
        }
    }

    val handleShareLogFile: () -> Unit = {
        val shareUri = viewModel.createShareableReportUri()
        if (shareUri == null) {
            viewModel.showMessage(toastLogShareFailed)
        } else {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, shareUri)
                putExtra(Intent.EXTRA_SUBJECT, shareLogChooserTitle)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                context.startActivity(Intent.createChooser(sendIntent, shareLogChooserTitle))
            }.onFailure {
                viewModel.showMessage(toastLogShareFailed)
            }
        }
    }

    val handleCopyLogReport: () -> Unit = {
        copyToClipboard(context, "StreamBridge Diagnostic Log", viewModel.buildDiagnosticReportText())
        viewModel.showMessage(toastLogCopied)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.toggleServer()
    }

    val handleToggleServer = {
        if (!serverStats.isRunning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.toggleServer()
            }
        } else {
            viewModel.toggleServer()
        }
    }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbar()
    }

    val navigateToRoute: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val backdropBrush = Brush.verticalGradient(
        colors = listOf(
            MaterialTheme.colorScheme.background,
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isDarkTheme) 0.16f else 0.14f),
            MaterialTheme.colorScheme.background
        )
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .background(backdropBrush)
    ) {
        val screenFormInfo = remember(maxWidth, maxHeight, config.layoutFormMode) {
            resolveScreenFormInfo(
                maxWidth = maxWidth,
                maxHeight = maxHeight,
                overrideMode = config.layoutFormMode
            )
        }
        val isTabletMode = screenFormInfo.isTabletMode

        val navBarItemColors = NavigationBarItemDefaults.colors(
            selectedIconColor = MaterialTheme.colorScheme.primary,
            selectedTextColor = MaterialTheme.colorScheme.primary,
            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val navRailItemColors = NavigationRailItemDefaults.colors(
            selectedIconColor = MaterialTheme.colorScheme.primary,
            selectedTextColor = MaterialTheme.colorScheme.primary,
            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = tr(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge
                        )
                    },
                    actions = {
                        StatusPill(
                            text = if (serverStats.isRunning) {
                                tr(R.string.topbar_server_on, serverStats.port)
                            } else {
                                tr(R.string.topbar_server_off)
                            },
                            containerColor = if (serverStats.isRunning) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            contentColor = if (serverStats.isRunning) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(end = 12.dp)
                        )
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = Color.Transparent
                    )
                )
            },
            bottomBar = {
                if (!isTabletMode) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        TopDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            val labelText = tr(dest.labelRes)
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToRoute(dest.route) },
                                colors = navBarItemColors,
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = labelText
                                    )
                                },
                                label = { Text(labelText) },
                                modifier = Modifier.testTag("nav_${dest.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isTabletMode) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        TopDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            val labelText = tr(dest.labelRes)
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToRoute(dest.route) },
                                colors = navRailItemColors,
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = labelText
                                    )
                                },
                                label = { Text(labelText) },
                                modifier = Modifier.testTag("rail_${dest.route}")
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = if (isTabletMode) 1240.dp else 640.dp)
                    ) {
                        CrashRecoveryBanner(
                            crash = unacknowledgedCrash,
                            onViewAndExport = {
                                viewModel.acknowledgeCrashBanner()
                                logViewerTab = LogViewerTab.ERRORS
                            },
                            onDismiss = viewModel::acknowledgeCrashBanner
                        )
                        NavHost(
                            navController = navController,
                            startDestination = ROUTE_SERVER,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) {
                        composable(ROUTE_SERVER) {
                            ServerHubScreen(
                                stats = serverStats,
                                config = config,
                                socTelemetry = socTelemetry,
                                activeSwarms = activeSwarms,
                                torrentEngineStatus = torrentEngineStatus,
                                recentMedia = bridgedMedia,
                                urlInput = urlInput,
                                titleInput = titleInput,
                                isProbing = isProbing,
                                isTabletMode = isTabletMode,
                                isDarkTheme = isDarkTheme,
                                onUrlInputChange = viewModel::onUrlInputChange,
                                onTitleInputChange = viewModel::onTitleInputChange,
                                onToggleServer = handleToggleServer,
                                onRefreshNetwork = viewModel::refreshNetwork,
                                onOpenTvGuide = { showTvGuideDialog = true },
                                onProbeRemoteUrl = viewModel::probeAndBridgeRemoteUrl,
                                onPickLocalVideo = viewModel::probeAndBridgeLocalUri,
                                onSelectTorrentFile = viewModel::selectTorrentFile,
                                onRemoveTorrentSwarm = viewModel::removeTorrentSwarm,
                                onNavigateToBridge = { navigateToRoute(ROUTE_BRIDGE) },
                                onNavigateToDiagnostics = { navigateToRoute(ROUTE_DIAGNOSTICS) },
                                onNotify = viewModel::showMessage
                            )
                        }

                        composable(ROUTE_BRIDGE) {
                            TranscodeBridgeScreen(
                                stats = serverStats,
                                config = config,
                                detectedSoc = detectedSoc,
                                mediaList = bridgedMedia,
                                activeTranscode = activeTranscode,
                                isTabletMode = isTabletMode,
                                onApplyProfile = viewModel::applyTvProfile,
                                onUpdateConfig = viewModel::updateConfig,
                                onStartTranscode = viewModel::startTranscode,
                                onCancelTranscode = viewModel::cancelTranscode,
                                onDeleteMedia = viewModel::deleteMedia,
                                onNotify = viewModel::showMessage
                            )
                        }

                        composable(ROUTE_DIAGNOSTICS) {
                            DiagnosticsScreen(
                                stats = serverStats,
                                config = config,
                                detectedSoc = detectedSoc,
                                socTelemetry = socTelemetry,
                                memoryReport = memoryReport,
                                activeSwarms = activeSwarms,
                                torrentEngineStatus = torrentEngineStatus,
                                selfTestChecks = selfTestChecks,
                                requestLogs = requestLogs,
                                hardwareCodecs = hardwareCodecs,
                                isRunningSelfTest = isRunningSelfTest,
                                isTabletMode = isTabletMode,
                                diagnosticEventCount = diagnosticEvents.size,
                                latestCrash = latestCrash,
                                redactLocalIps = redactLocalIps,
                                onToggleRedactLocalIps = viewModel::setRedactLocalIps,
                                onOpenLogViewer = { tab -> logViewerTab = tab },
                                onShareLogFile = handleShareLogFile,
                                onSaveLogFile = handleSaveLogFile,
                                onCopyLogReport = handleCopyLogReport,
                                onRunSelfTest = viewModel::runSelfTest,
                                onClearLogs = viewModel::clearLogs,
                                onRunMemoryCleanup = viewModel::runManualMemoryCleanup,
                                onRefreshMemory = viewModel::refreshMemorySnapshot,
                                onRefreshSocTelemetry = viewModel::refreshSocTelemetry,
                                onPurgeP2pCache = viewModel::purgeP2pCache
                            )
                        }

                        composable(ROUTE_SETTINGS) {
                            SettingsScreen(
                                stats = serverStats,
                                config = config,
                                detectedSoc = detectedSoc,
                                socTelemetry = socTelemetry,
                                screenFormInfo = screenFormInfo,
                                detectedDeviceLanguage = detectedDeviceLanguage,
                                onUpdateConfig = viewModel::updateConfig,
                                onClearStreamCache = viewModel::clearStreamCache,
                                onClearTranscodedFiles = viewModel::clearTranscodedFiles,
                                onPurgeP2pCache = viewModel::purgeP2pCache,
                                onNotify = viewModel::showMessage
                            )
                        }
                    }
                    }
                }
            }
        }
    }

    if (showTvGuideDialog) {
        val copiedFmt = tr(R.string.toast_copied_item, "%s")
        TvSetupGuideDialog(
            baseUrl = serverStats.baseUrl,
            addonUrl = serverStats.stremioAddonUrl,
            defaultToTizen24 = config.tvProfile == TvProfile.TIZEN_2_4,
            onCopy = { label, value ->
                copyToClipboard(context, label, value)
                viewModel.showMessage(copiedFmt.replace("%s", label))
            },
            onDismiss = { showTvGuideDialog = false }
        )
    }

    val activeViewerTab = logViewerTab
    if (activeViewerTab != null) {
        DiagnosticLogViewerSheet(
            initialTab = activeViewerTab,
            events = diagnosticEvents,
            requestLogs = requestLogs,
            latestCrash = latestCrash,
            rawBundleProvider = viewModel::buildDiagnosticReportText,
            onShareLogFile = handleShareLogFile,
            onSaveLogFile = handleSaveLogFile,
            onCopyReport = handleCopyLogReport,
            onClearDiagnosticLogs = {
                viewModel.clearDiagnosticLogs()
                viewModel.showMessage(toastDiagLogsCleared)
            },
            onDismiss = { logViewerTab = null }
        )
    }
}
