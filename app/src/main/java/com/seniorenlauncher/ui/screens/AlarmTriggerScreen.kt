package com.seniorenlauncher.ui.screens

import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.telephony.SmsManager
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlarmOff
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.R
import com.seniorenlauncher.data.model.MedicationLog
import com.seniorenlauncher.receiver.AlarmReceiver
import com.seniorenlauncher.service.CoverOverlay
import com.seniorenlauncher.util.Speaker
import com.seniorenlauncher.util.MedicationAlarmScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun AlarmTriggerScreen(
    label: String, 
    alarmId: Long = -1L, 
    soundName: String? = null, 
    isForcedRemote: Boolean = false,
    onDismiss: () -> Unit,
    onNavigateToWeather: () -> Unit = {}
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val activity = context as? Activity
    val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val scope = rememberCoroutineScope()
    
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                canDrawOverlays = Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isMedication = label.startsWith(context.getString(R.string.medication_alarm_prefix))
    val isFindPhone = label.equals(context.getString(R.string.remote_find_phone_label), ignoreCase = true)
    val isRemoteMessage = isForcedRemote || activity?.intent?.getStringExtra("agendaTitle") == context.getString(R.string.remote_admin_message_title)
    val medPhotoUri = activity?.intent?.getStringExtra("MED_PHOTO")
    val isAgendaEvent = activity?.intent?.getBooleanExtra("isAgendaEvent", false) ?: false
    val agendaTitle = activity?.intent?.getStringExtra("agendaTitle") ?: ""

    var isNightLampMode by remember { mutableStateOf(false) }
    var currentTime by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())) }

    DisposableEffect(activity) {
        activity?.let { act ->
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    act.setShowWhenLocked(true)
                    act.setTurnScreenOn(true)
                }
                act.window.addFlags(
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                )
            } catch (e: Exception) { Log.e("AlarmTrigger", "Window flags error", e) }
        }
        onDispose {}
    }

    val wakeLock = remember {
        try {
            powerManager.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "SeniorenLauncher:AlarmWakeLock")
        } catch (e: Exception) { null }
    }

    // What is said, over and over until she answers. There is no ringtone: a tune tells a woman
    // who hears poorly that something wants her, but not what, and she cannot read the screen
    // from across the room. The sentence says what it is, in the same clear Spanish voice and at
    // the same full accessibility volume as everything else this phone says.
    val medPrefix = stringResource(R.string.medication_alarm_prefix)
    val spoken = remember(label) {
        val what = when {
            isFindPhone -> appContext.getString(R.string.alarm_trigger_tts_find)
            isRemoteMessage -> appContext.getString(R.string.alarm_trigger_tts_remote, label)
            isMedication -> appContext.getString(R.string.alarm_trigger_tts_med, label.removePrefix(medPrefix).trim())
            isAgendaEvent -> appContext.getString(R.string.alarm_trigger_tts_agenda, label)
            else -> appContext.getString(R.string.alarm_trigger_tts_morning, label)
        }
        if (isFindPhone) what else what + " " + appContext.getString(R.string.alarm_trigger_tts_confirm)
    }

    // Set when she answered, so the spoken goodbye is not cut off by the clean-up below.
    var acknowledged by remember { mutableStateOf(false) }

    // What the green button does, and what either dome on the shut cover does.
    val confirm: () -> Unit = {
        acknowledged = true
        Speaker.say(appContext.getString(R.string.alarm_trigger_tts_ok))
        if (isMedication) {
            scope.launch(Dispatchers.IO) { handleMedicationTakenLogic(alarmId) }
        } else if (!isAgendaEvent && !isFindPhone && !isRemoteMessage) {
            val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            if (currentHour in 5..10) onNavigateToWeather()
        }
        onDismiss()
    }

    // With the cover shut this screen is veiled and out of reach: what she sees is the cover
    // window, and what she can press is the two domes. So the reminder goes there too.
    val coverHeader = stringResource(when {
        isRemoteMessage -> R.string.alarm_trigger_header_remote
        isMedication -> R.string.alarm_trigger_header_med
        isAgendaEvent -> R.string.alarm_trigger_header_agenda
        isFindPhone -> R.string.alarm_trigger_header_find
        else -> R.string.alarm_trigger_header_alarm
    }).dropWhile { !it.isLetter() }.trim()
    val coverText = when {
        isFindPhone -> coverHeader
        isMedication -> coverHeader + "\n" + label.removePrefix(medPrefix).trim()
        isAgendaEvent && !isRemoteMessage -> coverHeader + "\n" + agendaTitle
        else -> coverHeader + "\n" + label
    }
    DisposableEffect(coverText) {
        CoverOverlay.showAlert(appContext, coverText) { confirm() }
        onDispose { CoverOverlay.clearAlert() }
    }

    LaunchedEffect(Unit) {
        delay(5 * 60 * 1000L)
        if (isMedication) handleMedicationMissed(appContext, alarmId)
        onDismiss()
    }

    LaunchedEffect(spoken) {
        try { wakeLock?.acquire(5 * 60 * 1000L) } catch (e: Exception) {}
        while (true) {
            // One short buzz ahead of each sentence, for the phone in a pocket; never a
            // continuous one.
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) vibrator.vibrate(VibrationEffect.createOneShot(600, 255))
                else vibrator.vibrate(600)
            } catch (e: Exception) {}
            Speaker.say(spoken)
            delay(if (isFindPhone) 6_000L else 20_000L)
        }
    }

    LaunchedEffect(Unit) {
        while (true) { currentTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()); delay(1000) }
    }

    DisposableEffect(Unit) {
        onDispose {
            try {
                if (!acknowledged) Speaker.stop()
                vibrator.cancel()
                if (wakeLock?.isHeld == true) wakeLock.release()
            } catch (e: Exception) {}
        }
    }

    val backgroundColor = when {
        isMedication -> Color(0xFF7F1D1D)
        isRemoteMessage -> Color(0xFF1E3A8A)
        isAgendaEvent -> Color(0xFF065F46)
        isFindPhone -> Color(0xFF1E3A8A)
        isNightLampMode -> Color(0xFFD97706)
        else -> Color(0xFF0F1729)
    }

    Column(
        modifier = Modifier.fillMaxSize().background(backgroundColor).pointerInput(Unit) {
            detectTapGestures(onLongPress = { if(!isAgendaEvent && !isMedication && !isFindPhone) isNightLampMode = !isNightLampMode })
        }.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = stringResource(when { 
                isRemoteMessage -> R.string.alarm_trigger_header_remote
                isMedication -> R.string.alarm_trigger_header_med
                isAgendaEvent -> R.string.alarm_trigger_header_agenda
                isFindPhone -> R.string.alarm_trigger_header_find
                else -> R.string.alarm_trigger_header_alarm 
            }), fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 20.dp))
        }
        
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 8.dp)) {
            if (isMedication && medPhotoUri != null) {
                AsyncImage(model = medPhotoUri, contentDescription = null, modifier = Modifier.size(240.dp).clip(RoundedCornerShape(32.dp)).background(Color.White.copy(alpha = 0.1f)), contentScale = ContentScale.Crop)
                Spacer(Modifier.height(24.dp))
                Text(text = label, fontSize = 40.sp, lineHeight = 46.sp, fontWeight = FontWeight.Bold, color = Color.White, textAlign = TextAlign.Center)
            } else if (isRemoteMessage) {
                Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(100.dp))
                Spacer(Modifier.height(20.dp))
                Text(text = label, fontSize = 48.sp, fontWeight = FontWeight.Black, color = Color.White, textAlign = TextAlign.Center, lineHeight = 56.sp)
            } else {
                // 88 dp and never wrapped: at 120 sp "15:27" was wider than the panel, its last
                // digit wrapped onto a second line, and that line was drawn over the first.
                Text(text = currentTime, fontSize = with(LocalDensity.current) { 88.dp.toSp() }, fontWeight = FontWeight.Black, color = Color.White, maxLines = 1, softWrap = false)
                Text(text = if (isAgendaEvent) agendaTitle else label, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.9f), textAlign = TextAlign.Center)
            }
        }

        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (!isAgendaEvent && !isFindPhone && !isRemoteMessage) {
                Button(onClick = { 
                    if (isMedication) MedicationAlarmScheduler.scheduleSnooze(appContext, alarmId, label)
                    else handleSnooze(context, label, alarmId, onDismiss)
                    onDismiss()
                }, modifier = Modifier.fillMaxWidth().height(90.dp), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2B6CB0).copy(alpha = 0.8f)), shape = RoundedCornerShape(24.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.Timer, null, modifier = Modifier.size(32.dp)); Spacer(Modifier.width(12.dp)); Text(stringResource(R.string.alarm_trigger_snooze), fontSize = 22.sp, fontWeight = FontWeight.Black) }
                }
            }
            Button(onClick = confirm, modifier = Modifier.fillMaxWidth().height(if (isMedication || isRemoteMessage) 150.dp else 120.dp), colors = ButtonDefaults.buttonColors(containerColor = if (isMedication || isAgendaEvent || isFindPhone || isRemoteMessage) Color(0xFF10B981) else Color(0xFFEF4444)), shape = RoundedCornerShape(24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) { Icon(if (isMedication || isAgendaEvent || isFindPhone || isRemoteMessage) Icons.Default.Check else Icons.Default.AlarmOff, null, modifier = Modifier.size(48.dp)); Spacer(Modifier.width(16.dp)); Text(text = stringResource(when { isMedication -> R.string.alarm_trigger_btn_taken; isRemoteMessage || isAgendaEvent || isFindPhone -> R.string.alarm_trigger_btn_ok; else -> R.string.alarm_trigger_btn_off }), fontSize = 32.sp, fontWeight = FontWeight.Black) }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

private suspend fun handleMedicationTakenLogic(medId: Long) {
    val dao = LauncherApp.instance.database.medicationDao()
    val med = dao.getById(medId)
    if (med != null && System.currentTimeMillis() - med.lastActionTime > 5 * 60 * 1000) {
        dao.update(med.copy(isPending = false, lastTakenDate = System.currentTimeMillis(), lastActionTime = System.currentTimeMillis(), stockCount = (med.stockCount - 1).coerceAtLeast(0)))
        dao.insertLog(com.seniorenlauncher.data.model.MedicationLog(medicationId = med.id, date = System.currentTimeMillis(), time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()), status = "TAKEN"))
    }
}

private suspend fun handleMedicationMissed(appContext: Context, medId: Long) {
    withContext(Dispatchers.IO) {
        val dao = LauncherApp.instance.database.medicationDao()
        val med = dao.getById(medId)
        if (med != null && med.isPending) {
            dao.insertLog(com.seniorenlauncher.data.model.MedicationLog(medicationId = med.id, date = System.currentTimeMillis(), time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()), status = "MISSED"))
            dao.update(med.copy(isPending = false))
            val sosContacts = LauncherApp.instance.database.contactDao().getSosContactsSync()
            if (sosContacts.isNotEmpty()) {
                val message = appContext.getString(R.string.alarm_trigger_med_missed_sms, med.name)
                val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) appContext.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
                sosContacts.forEach { contact -> try { smsManager?.sendTextMessage(contact.phoneNumber, null, message, null, null) } catch (e: Exception) { Log.e("AlarmTrigger", "SMS FOUT") } }
            }
        }
    }
}

private fun handleSnooze(context: Context, label: String, alarmId: Long, onDismiss: () -> Unit) {
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val snoozeTime = System.currentTimeMillis() + (15 * 60 * 1000L)
    val intent = Intent(context, AlarmReceiver::class.java).apply { putExtra("ALARM_ID", alarmId); putExtra("ALARM_LABEL", context.getString(R.string.alarm_trigger_snooze_suffix, label)); action = "com.seniorenlauncher.ALARM_SNOOZE_$alarmId" }
    val pi = PendingIntent.getBroadcast(context, (alarmId + 9999).toInt(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    try { alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, snoozeTime, pi); Toast.makeText(context, context.getString(R.string.alarm_trigger_snooze_toast), Toast.LENGTH_LONG).show() } catch (e: Exception) {}
    onDismiss()
}
