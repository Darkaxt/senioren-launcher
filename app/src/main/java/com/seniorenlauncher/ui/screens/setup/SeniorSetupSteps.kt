package com.seniorenlauncher.ui.screens.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.R
import com.seniorenlauncher.data.model.AppTheme
import com.seniorenlauncher.data.model.QuickContact
import com.seniorenlauncher.ui.screens.SettingsViewModel
import kotlinx.coroutines.launch

@Composable
fun SeniorWelcomeStep(onNext: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("👋", fontSize = 100.sp)
        Text(stringResource(R.string.setup_senior_welcome_title), fontSize = 40.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(24.dp))
        Text(
            stringResource(R.string.setup_senior_welcome_desc),
            fontSize = 26.sp,
            textAlign = TextAlign.Center,
            lineHeight = 36.sp
        )
        Spacer(Modifier.height(64.dp))
        Button(
            onClick = onNext,
            modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
            shape = RoundedCornerShape(20.dp)
        ) {
            Text(stringResource(R.string.setup_senior_start), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun SeniorColorsStep(onNext: () -> Unit, settingsVm: SettingsViewModel) {
    val settings by settingsVm.settings.collectAsState()
    
    // Same pinned-action pattern as the reading step: at the largest font scale this content also
    // overflows a 360dp-wide handset, which would hide the VOLGENDE button.
    Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(stringResource(R.string.setup_senior_colors_title), fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(48.dp))

            SeniorThemeCard(stringResource(R.string.setup_senior_theme_classic), AppTheme.CLASSIC, settings.theme == AppTheme.CLASSIC) { settingsVm.updateTheme(AppTheme.CLASSIC) }
            Spacer(Modifier.height(32.dp))
            SeniorThemeCard(stringResource(R.string.setup_senior_theme_contrast), AppTheme.HIGH_CONTRAST, settings.theme == AppTheme.HIGH_CONTRAST) { settingsVm.updateTheme(AppTheme.HIGH_CONTRAST) }
            Spacer(Modifier.height(24.dp))
        }

        Button(
            onClick = onNext,
            modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
            shape = RoundedCornerShape(20.dp)
        ) {
            Text(stringResource(R.string.common_next), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun SeniorThemeCard(label: String, theme: AppTheme, selected: Boolean, onClick: () -> Unit) {
    val bgColor = if (theme == AppTheme.HIGH_CONTRAST) Color.Black else Color(0xFFF0F2F5)
    val textColor = if (theme == AppTheme.HIGH_CONTRAST) Color.Yellow else Color.Black
    
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 140.dp)
            .clickable { onClick() },
        shape = RoundedCornerShape(24.dp),
        border = if (selected) androidx.compose.foundation.BorderStroke(4.dp, MaterialTheme.colorScheme.primary) else null
    ) {
        // fillMaxWidth, not fillMaxSize: the card now has a minimum height rather than a fixed
        // one, so filling the height would stretch it to whatever the parent offers.
        Box(
            Modifier.fillMaxWidth().heightIn(min = 140.dp).background(bgColor),
            contentAlignment = Alignment.Center
        ) {
            Text(label, color = textColor, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun SeniorEmergencyStep(onNext: () -> Unit) {
    val scope = rememberCoroutineScope()
    val contactDao = remember { LauncherApp.instance.database.contactDao() }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("🆘", fontSize = 60.sp)
        Text(stringResource(R.string.setup_senior_emergency_title), fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(32.dp))
        
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.contacts_field_name)) },
            modifier = Modifier.fillMaxWidth(),
            textStyle = LocalTextStyle.current.copy(fontSize = 20.sp)
        )
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = phone,
            onValueChange = { phone = it },
            label = { Text(stringResource(R.string.contacts_field_number)) },
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            textStyle = LocalTextStyle.current.copy(fontSize = 20.sp)
        )
        
        Spacer(Modifier.height(32.dp))
        
        Button(
            onClick = {
                if (name.isNotBlank() && phone.isNotBlank()) {
                    scope.launch {
                        contactDao.insert(QuickContact(name = name, phoneNumber = phone, isSosContact = true, canCommand = true, emoji = "🆘", color = 0xFFDC2626))
                        onNext()
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
            enabled = name.isNotBlank() && phone.isNotBlank(),
            shape = RoundedCornerShape(20.dp)
        ) {
            Text(stringResource(R.string.setup_senior_save_contact), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.setup_senior_emergency_note), fontSize = 16.sp, textAlign = TextAlign.Center, color = Color.Gray)
    }
}