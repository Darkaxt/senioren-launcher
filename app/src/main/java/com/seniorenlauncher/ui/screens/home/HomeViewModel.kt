package com.seniorenlauncher.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.data.model.AppSettings
import com.seniorenlauncher.data.model.WeatherData
import com.seniorenlauncher.data.model.ALL_APPS
import com.seniorenlauncher.util.AppLauncher
import kotlinx.coroutines.flow.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalHospital
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector

/** Line icons for the tiles, as in the agreed layout. An emoji is drawn by the text renderer at a
 *  fixed line height, which is what pushed the tile labels out of a short tile; a vector icon is
 *  drawn at exactly the size the tile gives it, and reads as one clear shape rather than a small
 *  multi-coloured picture. Tiles without an entry here keep their emoji. */
private val TILE_ICONS: Map<String, ImageVector> = mapOf(
    "phone" to Icons.Outlined.Call,
    "whatsapp" to Icons.Outlined.Chat,
    "sms" to Icons.Outlined.Sms,
    "contacts" to Icons.Outlined.People,
    "photos" to Icons.Outlined.Image,
    "camera" to Icons.Outlined.PhotoCamera,
    "sos" to Icons.Outlined.Warning,
    "emergency" to Icons.Outlined.LocalHospital,
    "settings" to Icons.Outlined.Settings,
    "wifi" to Icons.Outlined.Wifi,
    "bluetooth" to Icons.Outlined.Bluetooth,
    "alarm" to Icons.Outlined.Alarm,
    "flashlight" to Icons.Outlined.Lightbulb,
    "remote_support" to Icons.Outlined.Build,
    "all_apps" to Icons.Outlined.Apps
)

data class HomeState(
    val settings: AppSettings = AppSettings(),
    val allVisibleApps: List<HomeApp> = emptyList(),
    val weatherData: WeatherData? = null,
    val pendingMedsCount: Int = 0
)

class HomeViewModel : ViewModel() {
    private val repository = LauncherApp.instance.settingsRepository
    private val medicationDao = LauncherApp.instance.database.medicationDao()

    private val _weatherData = MutableStateFlow<WeatherData?>(null)
    
    val state: StateFlow<HomeState> = combine(
        repository.settingsFlow,
        _weatherData,
        medicationDao.getPending()
    ) { settings, weather, pendingMeds ->
        HomeState(
            settings = settings,
            weatherData = weather,
            pendingMedsCount = pendingMeds.size,
            allVisibleApps = calculateVisibleApps(settings, weather)
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeState())

    private fun calculateVisibleApps(settings: AppSettings, weatherData: WeatherData?): List<HomeApp> {
        val context = LauncherApp.instance.applicationContext
        
        val mappedApps = settings.appMappings.keys
            .filter { it.startsWith("mapped_") && it in settings.visibleApps }
            .map { id ->
                val pkg = settings.appMappings[id] ?: ""
                val info = AppLauncher.getAppInfo(context, pkg)
                HomeApp(
                    id = id,
                    name = info?.name ?: "App",
                    emoji = null,
                    icon = info?.icon,
                    vectorIcon = null,
                    color = Color(0xFF718096)
                )
            }

        // Only what the caregiver chose. Settings, Wi-Fi and Bluetooth used to be forced onto the
        // home grid; Settings is now reached by long-pressing the clock, and the other two are
        // caregiver tasks, so none of them takes a tile from the six she uses.
        val visibleStandardApps = ALL_APPS.filter { it.id in settings.visibleApps }.map { 
            HomeApp(
                id = it.id,
                name = context.getString(it.nameRes),
                emoji = if (it.id == "weather" && weatherData != null) getHomeWeatherEmoji(weatherData.iconUrl) else it.emoji,
                icon = null,
                vectorIcon = TILE_ICONS[it.id],
                color = Color(it.color),
                weatherOverlay = if (it.id == "weather" && weatherData != null) "${weatherData.temp.toInt()}°" else null
            )
        }
        return (visibleStandardApps + mappedApps).distinctBy { it.id }
    }

    fun setWeatherData(data: WeatherData?) {
        _weatherData.value = data
    }

    private fun getHomeWeatherEmoji(iconUrl: String): String {
        return when {
            iconUrl.contains("01d") -> "☀️"
            iconUrl.contains("01n") -> "🌙"
            iconUrl.contains("02d") || iconUrl.contains("02n") -> "⛅"
            iconUrl.contains("03") || iconUrl.contains("04") -> "☁️"
            iconUrl.contains("09") || iconUrl.contains("10") -> "🌧️"
            iconUrl.contains("11") -> "⛈️"
            iconUrl.contains("13") -> "❄️"
            iconUrl.contains("50") -> "🌫️"
            else -> "☁️"
        }
    }
}
