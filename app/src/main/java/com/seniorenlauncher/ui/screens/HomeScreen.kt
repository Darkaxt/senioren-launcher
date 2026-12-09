package com.seniorenlauncher.ui.screens

import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.R
import com.seniorenlauncher.data.model.*
import com.seniorenlauncher.service.NotificationListener
import com.seniorenlauncher.service.SOSService
import com.seniorenlauncher.ui.components.*
import com.seniorenlauncher.ui.screens.home.*
import com.seniorenlauncher.ui.theme.SeniorenLauncherTheme
import com.seniorenlauncher.util.AppLauncher

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(onNavigate: (String) -> Unit, settingsVm: SettingsViewModel) {
    val context = LocalContext.current
    val homeVm: HomeViewModel = viewModel()
    val uiState by homeVm.state.collectAsState()
    
    val activeNotifications by NotificationListener.activeNotificationsFlow.collectAsState()
    val badgeCounts by NotificationListener.notifications.collectAsState()
    
    val weatherVm: WeatherViewModel = viewModel()
    val weatherData by weatherVm.currentWeather.collectAsState()
    
    // Sync weather data to homeViewModel
    LaunchedEffect(weatherData) {
        homeVm.setWeatherData(weatherData)
    }

    var showPinDialogForSettings by remember { mutableStateOf(false) }
    var showWifiDialog by remember { mutableStateOf(false) }
    var showBluetoothDialog by remember { mutableStateOf(false) }
    var showSOSCountdown by remember { mutableStateOf(false) }

    HomeScreenContent(
        settings = uiState.settings,
        allVisibleApps = uiState.allVisibleApps,
        activeNotificationsCount = activeNotifications.size,
        badgeCounts = badgeCounts,
        pendingMedsCount = uiState.pendingMedsCount,
        onNavigate = onNavigate,
        onSettingsClick = { showPinDialogForSettings = true },
        onWifiClick = { showWifiDialog = true },
        onBluetoothClick = { showBluetoothDialog = true },
        onSOSClick = { showSOSCountdown = true }
    )

    if (showPinDialogForSettings) {
        PinDialog(
            correctPin = uiState.settings.pinCode ?: "1234",
            onDismiss = { showPinDialogForSettings = false },
            onSuccess = { 
                showPinDialogForSettings = false
                onNavigate("settings")
            }
        )
    }

    if (showWifiDialog) {
        WifiDialog(onDismiss = { showWifiDialog = false })
    }

    if (showBluetoothDialog) {
        BluetoothDialog(onDismiss = { showBluetoothDialog = false })
    }

    if (showSOSCountdown) {
        SOSCountdownDialog(
            onDismiss = { showSOSCountdown = false },
            onConfirm = {
                showSOSCountdown = false
                val intent = Intent(context, SOSService::class.java)
                context.startForegroundService(intent)
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreenContent(
    settings: AppSettings,
    allVisibleApps: List<HomeApp>,
    activeNotificationsCount: Int,
    badgeCounts: Map<String, Int>,
    pendingMedsCount: Int,
    onNavigate: (String) -> Unit,
    onSettingsClick: () -> Unit,
    onWifiClick: () -> Unit,
    onBluetoothClick: () -> Unit,
    onSOSClick: () -> Unit
) {
    val context = LocalContext.current

    // One static page. The owner asked for the launcher to be as fixed as possible: no swiping
    // between pages, no "add app" tile, no long-press remapping, nothing she can wander into or
    // rearrange by accident. Anything beyond the first page's worth of tiles is simply not shown
    // here; the tiles are chosen in Settings, which is behind the PIN.
    val cols = when (settings.layout) {
        LayoutType.GRID_1x1 -> 1
        LayoutType.GRID_2x3 -> 2
        LayoutType.GRID_3x4 -> 3
    }
    val maxTiles = when (settings.layout) {
        LayoutType.GRID_1x1 -> 1
        LayoutType.GRID_2x3 -> 6
        LayoutType.GRID_3x4 -> 12
    }
    val tiles = allVisibleApps.take(maxTiles)
    // The emergency tile spans the full width on its own last row, as the owner laid the screen
    // out: two ordinary tiles per row, then one wide red one she cannot miss or mistake for
    // anything else. It is counted as a whole row of its own when sizing the rows.
    val spansFullWidth: (HomeApp) -> Boolean = { it.id == "sos" && cols > 1 }
    val wideCount = tiles.count(spansFullWidth)
    val gridRows = (((tiles.size - wideCount) + cols - 1) / cols + wideCount).coerceAtLeast(1)

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = { Spacer(Modifier.navigationBarsPadding()) }
    ) { innerPadding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // A long press on the clock is the only way into Settings from here, so the screen has
            // no control she can reach by accident but the caregiver still has a route in.
            HomeTopBar(onLongPress = onSettingsClick)

            if (pendingMedsCount > 0) {
                HomeStatusCard(
                    pendingMedsCount = pendingMedsCount,
                    onMedsClick = { onNavigate("meds") }
                )
            }

            BoxWithConstraints(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp)
            ) {
                // Tiles used a fixed height, so the bottom row was cut off by the viewport. Derive
                // the height from the space the grid actually has, so every row always fits.
                val naturalHeight = if (settings.layout == LayoutType.GRID_3x4) 120.dp else 200.dp
                val tileHeight = ((maxHeight - 20.dp * (gridRows - 1)) / gridRows)
                    .coerceAtMost(naturalHeight)
                    .coerceAtLeast(56.dp)

                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    userScrollEnabled = false
                ) {
                    items(
                        items = tiles,
                        span = { app -> GridItemSpan(if (spansFullWidth(app)) maxLineSpan else 1) }
                    ) { app ->
                        BigButton(
                            emoji = app.emoji,
                            icon = app.icon,
                            vectorIcon = app.vectorIcon,
                            label = app.name,
                            color = app.color,
                            small = settings.layout == LayoutType.GRID_3x4,
                            badge = if (app.id == "sms" || app.id == "phone") {
                                NotificationListener.getBadgeCountByAppId(app.id, settings.appMappings, badgeCounts)
                            } else 0,
                            weatherText = app.weatherOverlay,
                            tileHeight = tileHeight,
                            onClick = {
                                when {
                                    // The emergency tile replaces the removed full-width SOS bar, so
                                    // it keeps that bar's behaviour: a confirmation dialog with a
                                    // countdown, then SOSService. The "sos" route's own screen needs
                                    // a press-and-hold, which she cannot reliably perform.
                                    app.id == "sos" -> onSOSClick()
                                    // WhatsApp is an ordinary installed app, but it gets a
                                    // first-class tile rather than a remapped one so the tile
                                    // survives a reinstall and cannot be moved from this screen.
                                    app.id == "whatsapp" -> AppLauncher.launchApp(context, "com.whatsapp")
                                    app.id == "camera" -> AppLauncher.openSystemCamera(context)
                                    app.id == "wifi" -> onWifiClick()
                                    app.id == "bluetooth" -> onBluetoothClick()
                                    app.id == "remote_support" -> onNavigate("remote_support")
                                    app.id == "settings" -> onSettingsClick()
                                    app.id.startsWith("mapped_") -> {
                                        val pkg = settings.appMappings[app.id]
                                        if (pkg != null) AppLauncher.launchApp(context, pkg)
                                    }
                                    else -> onNavigate(app.id)
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Preview(showSystemUi = true)
@Composable
fun PreviewHomeScreen() {
    SeniorenLauncherTheme {
        HomeScreenContent(
            settings = AppSettings(
                layout = LayoutType.GRID_2x3,
                visibleApps = setOf("phone", "sms", "camera", "photos", "meds", "weather", "wifi")
            ),
            allVisibleApps = emptyList(),
            activeNotificationsCount = 2,
            badgeCounts = mapOf("sms" to 1),
            pendingMedsCount = 1,
            onNavigate = {},
            onSettingsClick = {},
            onWifiClick = {},
            onBluetoothClick = {},
            onSOSClick = {}
        )
    }
}
