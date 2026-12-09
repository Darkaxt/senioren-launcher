package com.seniorenlauncher

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.seniorenlauncher.ui.AppNavigation
import com.seniorenlauncher.ui.components.RadioMiniPlayer
import com.seniorenlauncher.ui.screens.*
import com.seniorenlauncher.ui.theme.SeniorenLauncherTheme
import com.seniorenlauncher.ui.screens.home.*
import com.seniorenlauncher.service.SeniorInCallService
import com.seniorenlauncher.util.UpdateManager
import android.telecom.Call
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.seniorenlauncher.service.StepCounterService
import com.seniorenlauncher.service.CoverState
import android.view.KeyEvent

class MainActivity : ComponentActivity() {
    
    private var currentAlarmId = mutableStateOf<Long>(-1L)
    private var alarmTriggered = mutableStateOf<String?>(null)
    private var alarmSoundUri = mutableStateOf<String?>(null)
    private var alarmIsRemote = mutableStateOf(false)
    private var navigateToSmsAddress = mutableStateOf<String?>(null)
    private var navigateToIncomingCall = mutableStateOf(false)
    private var navigateToWeatherAfterAlarm = mutableStateOf(false)
    private var fallDetectedTriggered = mutableStateOf(false)

    private fun hideStatusBar() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Returning from another app, or from a transient swipe, restores the bar; hide it again.
        if (hasFocus) hideStatusBar()
    }

    override fun onResume() {
        super.onResume()
        // We cannot be in front with the cover shut -- emporia's cover activity is, which is the
        // whole reason the overlay exists. So this corrects a remembered state that turned out to
        // be wrong without waiting for the cover to be moved. It deliberately cannot overrule the
        // cover's own word: something else can put us in front while the cover is still shut.
        CoverState.correctRememberedOpen("launcher resumed")
    }

    /**
     * The flip cover as a keypress. The hall switch has no keylayout of its own on this device, so
     * Android falls back to Generic.kl and it arrives as plain F5 (shut) and F6 (opened). This is
     * only the fallback: it needs us to hold focus, and with the cover shut emporia's own cover
     * activity usually has it. CoverState's broadcasts are the real mechanism.
     *
     * Taken in dispatchKeyEvent rather than onKeyDown because Compose holds focus and swallows
     * the key before the activity callback ever runs -- measured on the handset, where an
     * injected F5 produced nothing at all through onKeyDown.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_F5 -> { CoverState.setClosed(true, "KEYCODE_F5"); return true }
                KeyEvent.KEYCODE_F6 -> { CoverState.setClosed(false, "KEYCODE_F6"); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (intent?.getStringExtra("NAVIGATE_TO") == "alarm_trigger" || intent?.getStringExtra("NAVIGATE_TO") == "fall_detected") {
            setupLockscreenBypass()
        }
        
        super.onCreate(savedInstanceState)
        
        // Android 15/16 Edge-to-Edge ondersteuning
        enableEdgeToEdge()
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        // The status bar is hidden. Signal strength, the battery percentage and notification icons
        // mean nothing to her and only crowd the clock, and the owner asked for them to be out of
        // the way. A swipe down from the top edge still brings the bar back temporarily, so the
        // caregiver has not lost it.
        hideStatusBar()
        
        handleIntent(intent)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Predictive Back support: do not intercept if there's no custom UI showing
                if (alarmTriggered.value == null) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })

        setContent {
            val settingsVm: SettingsViewModel = viewModel()
            val radioVm: RadioViewModel = viewModel()
            val settings by settingsVm.settings.collectAsState()
            
            val triggerLabel by alarmTriggered
            val alarmId by currentAlarmId
            val soundUri by alarmSoundUri
            val isRemote by alarmIsRemote
            val smsAddress by navigateToSmsAddress
            val showIncomingCall by navigateToIncomingCall
            val shouldNavToWeather by navigateToWeatherAfterAlarm
            val isFallDetected by fallDetectedTriggered
            
            val currentCall by SeniorInCallService.currentCall.collectAsState()
            
            var currentRoute by remember { mutableStateOf<String?>(null) }

            // Auto-update check bij opstarten
            LaunchedEffect(Unit) {
                val updateManager = UpdateManager(this@MainActivity)
                val release = updateManager.checkForUpdates()
                if (release != null) {
                    updateManager.downloadAndInstall(release)
                }

                // Start stappenteller als we de permissie hebben
                if (hasStepPermission()) {
                    startForegroundService(Intent(this@MainActivity, StepCounterService::class.java))
                }
            }

            if (triggerLabel != null) {
                LaunchedEffect(Unit) {
                    setupLockscreenBypass()
                }
            }

            SeniorenLauncherTheme(appTheme = settings.theme) {
                Surface(Modifier.fillMaxSize()) {
                    if (isFallDetected) {
                        FallDetectionDialog(
                            onConfirm = {
                                fallDetectedTriggered.value = false
                                val intent = Intent(this@MainActivity, com.seniorenlauncher.service.SOSService::class.java)
                                startForegroundService(intent)
                            },
                            onCancel = {
                                fallDetectedTriggered.value = false
                            }
                        )
                    } else if (triggerLabel != null) {
                        AlarmTriggerScreen(
                            label = triggerLabel!!,
                            alarmId = alarmId,
                            soundName = soundUri,
                            isForcedRemote = isRemote,
                            onDismiss = {
                                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                                nm.cancel(alarmId.toInt())
                                if (triggerLabel!!.startsWith(getString(R.string.medication_alarm_prefix))) {
                                    nm.cancel(alarmId.toInt() + 5000)
                                }
                                alarmTriggered.value = null
                                alarmSoundUri.value = null
                                alarmIsRemote.value = false
                                currentAlarmId.value = -1L
                            },
                            onNavigateToWeather = {
                                navigateToWeatherAfterAlarm.value = true
                            }
                        )
                    } else if (!settings.hasCompletedSetup) {
                        SetupWizardScreen(
                            onFinished = { settingsVm.completeSetup() },
                            settingsVm = settingsVm
                        )
                    } else {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .navigationBarsPadding()
                        ) {
                            Box(Modifier.weight(1f)) {
                                AppNavigation(
                                    settingsVm = settingsVm, 
                                    radioVm = radioVm, 
                                    initialSmsAddress = smsAddress,
                                    initialIncomingCall = showIncomingCall || (currentCall != null && currentCall?.state == Call.STATE_RINGING),
                                    initialWeatherNav = shouldNavToWeather,
                                    onNavigatedToSms = { navigateToSmsAddress.value = null },
                                    onNavigatedToCall = { navigateToIncomingCall.value = false },
                                    onNavigatedToWeather = { navigateToWeatherAfterAlarm.value = false },
                                    onRouteChanged = { currentRoute = it }
                                )
                            }
                            if (currentRoute != "radio") {
                                RadioMiniPlayer(
                                    radioVm = radioVm,
                                    onOpenRadio = {
                                        // Optioneel: Navigeer naar radio
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun setupLockscreenBypass() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            keyguardManager.requestDismissKeyguard(this, null)
        }
        
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getStringExtra("NAVIGATE_TO") == "alarm_trigger" || intent.getStringExtra("NAVIGATE_TO") == "fall_detected") {
            setupLockscreenBypass()
        }
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent?.let {
            val navigateTo = it.getStringExtra("NAVIGATE_TO")
            if (navigateTo == "alarm_trigger") {
                val label = it.getStringExtra("ALARM_LABEL") ?: getString(R.string.alarm_default_label)
                val id = it.getLongExtra("ALARM_ID", -1L)
                val isRemote = it.getStringExtra("agendaTitle") == getString(R.string.remote_admin_message_title)
                
                alarmTriggered.value = label
                currentAlarmId.value = id
                alarmIsRemote.value = isRemote
                alarmSoundUri.value = it.getStringExtra("ALARM_SOUND")
            } else if (navigateTo == "fall_detected") {
                fallDetectedTriggered.value = true
            } else if (navigateTo == "sms") {
                navigateToSmsAddress.value = it.getStringExtra("SMS_ADDRESS")
            } else if (navigateTo == "incoming_call") {
                navigateToIncomingCall.value = true
            }
        }
    }

    private fun hasStepPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
        } else true
    }
}
