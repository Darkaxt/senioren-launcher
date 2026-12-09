package com.seniorenlauncher.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.rememberAsyncImagePainter
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.R
import com.seniorenlauncher.data.model.QuickContact
import com.seniorenlauncher.ui.components.ScreenHeader
import kotlinx.coroutines.launch

/**
 * The caregiver's contact list: add, delete, give someone a photo, mark the emergency contacts.
 *
 * This is everything that used to sit on the Familia screen. It lives behind the Settings PIN
 * because she is not the one who maintains the list — the caregiver is. A contact with a photo gets
 * a page of its own in Familia; one without only appears in the list underneath.
 */
@Composable
fun ContactsManagerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = remember { LauncherApp.instance.database.contactDao() }
    val contacts by dao.getAll().collectAsState(initial = emptyList())

    var showAddDialog by remember { mutableStateOf(false) }
    // Which contact the picker was opened for; the result arrives in a separate callback.
    var photoTarget by remember { mutableStateOf<QuickContact?>(null) }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val target = photoTarget
        photoTarget = null
        if (uri != null && target != null) {
            // The picker's grant dies with the process, so take a persistable one: Familia has to
            // still be able to show the photo weeks later.
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: SecurityException) {
                // Not every provider offers one; the photo then lasts as long as the grant does.
            }
            scope.launch { dao.insert(target.copy(photoUri = uri.toString())) }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        ScreenHeader(title = stringResource(R.string.contacts_manage_title), onBack = onBack)

        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.contacts_my_list),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Button(
                onClick = { showAddDialog = true },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Default.Add, null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.contacts_new), fontSize = 16.sp)
            }
        }

        if (contacts.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.contacts_empty),
                    textAlign = TextAlign.Center,
                    fontSize = 18.sp,
                    color = Color.Gray
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(contacts, key = { it.id }) { contact ->
                    ManagedContactItem(
                        contact = contact,
                        onPickPhoto = {
                            photoTarget = contact
                            photoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onToggleFavorite = {
                            scope.launch { dao.insert(contact.copy(isSosContact = !contact.isSosContact)) }
                        },
                        onDelete = { scope.launch { dao.delete(contact) } }
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddContactDialog(
            onDismiss = { showAddDialog = false },
            onSave = { name, phone ->
                scope.launch {
                    dao.insert(QuickContact(name = name, phoneNumber = phone))
                    showAddDialog = false
                }
            }
        )
    }
}

@Composable
private fun ManagedContactItem(
    contact: QuickContact,
    onPickPhoto: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (contact.isSosContact) Color(0xFFFEF3C7) else MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color(contact.color).copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) {
                val photo = contact.photoUri
                if (!photo.isNullOrBlank()) {
                    Image(
                        painter = rememberAsyncImagePainter(photo),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Text(contact.emoji, fontSize = 28.sp)
                }
            }

            Spacer(Modifier.width(12.dp))

            // The emergency card is painted light yellow, so it needs its own dark text: the
            // theme's onSurface colours are for the dark background and turn grey-on-cream here.
            val textColor = if (contact.isSosContact) Color(0xFF1F2937) else MaterialTheme.colorScheme.onSurfaceVariant

            Column(Modifier.weight(1f)) {
                Text(
                    contact.name,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    contact.phoneNumber,
                    fontSize = 16.sp,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // 40dp rather than the 48dp default: three of them left the name as "Luis M...".
            IconButton(onClick = onPickPhoto, modifier = Modifier.size(40.dp)) {
                Icon(
                    Icons.Default.Photo,
                    contentDescription = stringResource(R.string.contacts_photo_cd),
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            IconButton(onClick = onToggleFavorite, modifier = Modifier.size(40.dp)) {
                Icon(
                    if (contact.isSosContact) Icons.Default.Star else Icons.Default.StarOutline,
                    contentDescription = stringResource(R.string.contacts_favorite_cd),
                    tint = if (contact.isSosContact) Color(0xFFD97706) else Color.Gray
                )
            }

            IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = stringResource(R.string.contacts_delete_cd),
                    tint = Color.Gray
                )
            }
        }
    }
}

@Composable
fun AddContactDialog(onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            Modifier.fillMaxWidth().padding(16.dp),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(R.string.contacts_new_contact_title),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(16.dp))

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.contacts_field_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text(stringResource(R.string.contacts_field_number)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone
                    )
                )

                Spacer(Modifier.height(24.dp))

                // One line each, with narrow content padding: in a split dialog row these labels
                // wrapped mid-word ("Guarda / r") before the buttons were allowed to keep them
                // whole.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 12.dp)
                    ) {
                        Text(
                            stringResource(R.string.contacts_cancel),
                            fontSize = 18.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = { if (name.isNotBlank() && phone.isNotBlank()) onSave(name, phone) },
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 12.dp)
                    ) {
                        Text(
                            stringResource(R.string.contacts_save),
                            fontSize = 18.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
