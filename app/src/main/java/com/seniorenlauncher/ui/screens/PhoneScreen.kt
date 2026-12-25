package com.seniorenlauncher.ui.screens

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.ContactsContract
import android.telecom.TelecomManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.seniorenlauncher.R
import com.seniorenlauncher.ui.components.ScreenHeader

data class DeviceContact(val name: String, val number: String, val photoUri: String? = null, val isMe: Boolean = false)

/**
 * The dialer: the number being typed and a keypad, nothing else.
 *
 * The tab strip, the call log and the device-contact browser that used to live here are gone. She
 * cannot read a call log, people are reached through Familia, and every extra control was another
 * thing to land on by accident. Nothing in here has a fixed height: the keypad takes whatever the
 * screen has left, so a larger chosen text size moves the keys instead of pushing them off-screen.
 */
@Composable
fun PhoneScreen(onNavigate: (String) -> Unit, onBack: () -> Unit, settingsVm: SettingsViewModel = viewModel()) {
    val context = LocalContext.current

    val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
    var isDefaultDialer by remember {
        mutableStateOf(telecomManager.defaultDialerPackage == context.packageName)
    }
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        isDefaultDialer = telecomManager.defaultDialerPackage == context.packageName
    }

    val requiredPermissions = arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS)
    var permissionsGranted by remember {
        mutableStateOf(
            requiredPermissions.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results -> permissionsGranted = results.values.all { it } }

    var phoneNumber by remember { mutableStateOf("") }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color(0xFF0F172A)
    ) { innerPadding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            ScreenHeader(title = stringResource(R.string.phone_title_dialer), onBack = onBack)

            if (!isDefaultDialer) {
                DefaultDialerBanner {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val roleManager = context.getSystemService(RoleManager::class.java)
                        roleLauncher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_DIALER))
                    }
                }
            }

            if (!permissionsGranted) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Button(
                        onClick = { permissionLauncher.launch(requiredPermissions) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp),
                        shape = RoundedCornerShape(24.dp)
                    ) {
                        Text(
                            stringResource(R.string.phone_grant_permission),
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Black,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                return@Column
            }

            // What she has typed so far, as large as one line allows.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = phoneNumber,
                    modifier = Modifier.weight(1f),
                    fontSize = 46.sp,
                    fontWeight = FontWeight.W900,
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                    listOf("*", "0", "#")
                ).forEach { row ->
                    Row(
                        Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        row.forEach { key ->
                            DialKey(
                                label = key,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                onClick = {
                                    vibrate(context)
                                    phoneNumber += key
                                }
                            )
                        }
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = {
                        if (phoneNumber.isNotEmpty()) {
                            vibrate(context)
                            phoneNumber = phoneNumber.dropLast(1)
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 96.dp),
                    shape = RoundedCornerShape(24.dp),
                    // Colour-coded: green calls, red erases. Nothing here depends on reading a word.
                    color = Color(0xFFDC2626)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.AutoMirrored.Filled.Backspace,
                            contentDescription = stringResource(R.string.phone_delete_digit_cd),
                            tint = Color.White,
                            modifier = Modifier.size(42.dp)
                        )
                    }
                }
                Surface(
                    onClick = { if (phoneNumber.isNotBlank()) makeDirectCall(context, phoneNumber) },
                    modifier = Modifier.weight(2f).heightIn(min = 96.dp),
                    shape = RoundedCornerShape(24.dp),
                    // Always green, only dimmed while there is nothing to call, so the button she
                    // has to find is the same colour every time she opens the dialer.
                    color = if (phoneNumber.isBlank()) Color(0xFF38A169).copy(alpha = 0.45f) else Color(0xFF38A169)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Call,
                            contentDescription = stringResource(R.string.call),
                            tint = Color.White,
                            modifier = Modifier.size(52.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DialKey(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF1E293B),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                label,
                fontSize = 40.sp,
                fontWeight = FontWeight.W900,
                color = Color.White,
                maxLines = 1
            )
        }
    }
}

fun normalizeNumber(number: String): String = number.replace(Regex("[^0-9]"), "")

fun isNumberMatch(num1: String, num2: String): Boolean {
    val n1 = normalizeNumber(num1)
    val n2 = normalizeNumber(num2)
    if (n1.isEmpty() || n2.isEmpty()) return false
    val shortest = minOf(n1.length, n2.length, 9)
    return n1.takeLast(shortest) == n2.takeLast(shortest)
}

/** The device address book, for the caregivers' app. Her own screens show only saved contacts. */
fun fetchAllDeviceContacts(context: Context): List<DeviceContact> {
    val contacts = mutableListOf<DeviceContact>()
    try {
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.PHOTO_URI
            ),
            // The operator's service numbers, read from the SIM card, are not people, and WhatsApp
            // only repeats entries that are already here.
            "${ContactsContract.RawContacts.ACCOUNT_TYPE} IS NULL OR ${ContactsContract.RawContacts.ACCOUNT_TYPE} NOT IN ('SDN Account', 'com.whatsapp')",
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
        )?.use { cursor ->
            val seen = mutableSetOf<String>()
            while (cursor.moveToNext()) {
                val name = cursor.getString(0) ?: continue
                val number = cursor.getString(1) ?: continue
                val key = normalizeNumber(number)
                if (key.isEmpty() || !seen.add(key)) continue
                // Removed from her lists by a caregiver; the address book itself is not ours to edit.
                if (com.seniorenlauncher.remote.HiddenNumbers.isHidden(context, number)) continue
                contacts.add(DeviceContact(name, number, cursor.getString(2)))
            }
        }
    } catch (e: Exception) {
        // No READ_CONTACTS, or a provider that refuses: an empty address book, not a crash.
    }
    return contacts
}

/** The call screen takes a couple of seconds to appear, and she presses again meanwhile. */
private const val REPEAT_PRESS_MS = 4_000L
private var lastCallPressedAt = -REPEAT_PRESS_MS

fun makeDirectCall(context: Context, number: String) {
    val trimmed = number.trim()
    if (trimmed.isEmpty()) return
    // A second call while one is starting only gets her a system error message to dismiss.
    val now = android.os.SystemClock.elapsedRealtime()
    if (now - lastCallPressedAt < REPEAT_PRESS_MS ||
        com.seniorenlauncher.service.SeniorInCallService.currentCall.value != null
    ) return
    lastCallPressedAt = now
    val hasCallPermission = ContextCompat.checkSelfPermission(
        context, Manifest.permission.CALL_PHONE
    ) == PackageManager.PERMISSION_GRANTED
    val action = if (hasCallPermission) Intent.ACTION_CALL else Intent.ACTION_DIAL
    try {
        context.startActivity(
            Intent(action, Uri.parse("tel:${Uri.encode(trimmed)}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (e: Exception) {
        try {
            context.startActivity(
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(trimmed)}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (ignored: Exception) {
        }
    }
}

fun vibrate(context: Context) {
    try {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        vibrator.vibrate(VibrationEffect.createOneShot(20, VibrationEffect.DEFAULT_AMPLITUDE))
    } catch (e: Exception) {
        // A device without a vibrator is not a failure to dial.
    }
}

@Composable
fun DefaultDialerBanner(onRequest: () -> Unit) {
    Surface(
        onClick = onRequest,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFF92400E)
    ) {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = Color.White)
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(R.string.phone_default_dialer_banner),
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
