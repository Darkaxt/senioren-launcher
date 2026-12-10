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
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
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
import com.seniorenlauncher.service.FallAlarm
import android.view.KeyEvent
import android.view.MotionEvent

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

    /**
     * A finger on the glass says the cover is open, because a finger cannot reach the launcher
     * through a shut one: the cover window and the domes sit above us and take every touch that
     * can physically land, and the rest of the screen is under the opaque plastic.
     *
     * A touch, and nothing else. It was onUserInteraction first, which was wrong in the one way
     * that mattered: that fires for key events too, and on this device the hall switch arrives as
     * an F5 key. So the cover closing announced itself twice, as a broadcast saying shut and 97
     * milliseconds later as a keypress we read as a finger, and emporia's buttons came back up.
     *
     * Deliberately not onResume either. Being resumed proves far less than it looks: an alarm, a
     * message, or an `am start` over adb can all bring the launcher forward with the cover shut.
     */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // While a fall is being counted down, any touch at all means she is all right, and
            // that outranks everything else this touch could mean. The owner pressed a dome
            // through the shut cover and the press missed our dome window by a few millimetres,
            // reached the launcher behind it, and was read as the cover having been opened --
            // which threw the full-screen dialog up instead of calling the alarm off, so he had
            // to open the cover to reach a button. Her hands are no steadier than his, and the
            // only safe reading of a finger on this glass during the countdown is that somebody
            // is operating the phone.
            //
            // The cover state is deliberately left alone here: the likeliest way a touch lands
            // during a countdown is through a dome hole, with the cover still shut.
            if (FallAlarm.isRunning) {
                FallAlarm.cancel(this, "screen touched")
                return true
            }
            CoverState.correctOpenOnTouch("launcher touched")
        }
        return super.dispatchTouchEvent(event)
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

            // FallAlarm owns the countdown, so it also decides when this screen is over: it closes
            // when the clock runs out, when she presses a dome on the shut cover, or when a
            // caregiver calls it off, none of which this activity hears about any other way.
            val fallSeconds by FallAlarm.secondsLeft.collectAsState()
            LaunchedEffect(fallSeconds) {
                if (fallSeconds == null) fallDetectedTriggered.value = false
            }
            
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

            // What the cover leaves uncovered is the two moulded domes, and until now the launcher
            // itself was painting behind them: a wall of bright tiles whose edges came through the
            // apertures around our own dome masks, which were measured against emporia's small
            // buttons and not against a full-screen grid. Nothing we draw down there can be read
            // through an opaque cover anyway, so with the cover shut we draw nothing at all and
            // the only things left on the panel are the cover window and the two domes.
            //
            // A veil rather than a different screen on purpose: everything underneath stays
            // composed, so an alarm that is ringing or an SOS that is running carries on. And if
            // the cover state is ever wrong, her first touch says so and the launcher comes back.
            val coverClosed by CoverState.closed.collectAsState()

            SeniorenLauncherTheme(appTheme = settings.theme) {
              Box(Modifier.fillMaxSize()) {
                Surface(Modifier.fillMaxSize()) {
                    if (isFallDetected && fallSeconds != null) {
                        FallDetectionDialog(
                            onConfirm = {
                                fallDetectedTriggered.value = false
                                FallAlarm.confirmNow(this@MainActivity)
                            },
                            onCancel = {
                                fallDetectedTriggered.value = false
                                FallAlarm.cancel(this@MainActivity, "launcher dialog")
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
                if (coverClosed) {
                    Box(Modifier.fillMaxSize().background(Color.Black))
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
