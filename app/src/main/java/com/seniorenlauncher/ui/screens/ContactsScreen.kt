package com.seniorenlauncher.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.rememberAsyncImagePainter
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.R
import com.seniorenlauncher.data.model.QuickContact
import com.seniorenlauncher.ui.components.BigButton
import com.seniorenlauncher.ui.components.ScreenHeader
import com.seniorenlauncher.util.ContactNames
import com.seniorenlauncher.util.PhoneNumbers
import com.seniorenlauncher.service.VideoCallConfirmer
import com.seniorenlauncher.util.WhatsAppActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Familia: the people she calls.
 *
 * The saved contacts that have a photo each get a whole page of their own — her picture, then the
 * two things she can do with that person. One swipe goes to the next person and stops there, so the
 * screen never shows halves of two people. The other saved contacts follow as a plain large list,
 * a full screen of it at a time. The screen is read-only on purpose: contacts
 * are added and edited by the caregiver, in Settings behind the PIN, so there is nothing here she
 * can delete or rearrange by accident.
 */
@Composable
fun ContactsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val dao = remember { LauncherApp.instance.database.contactDao() }
    val saved by dao.getAll().collectAsState(initial = emptyList())

    val people = remember(saved) {
        PhoneNumbers.onePerNumber(
            saved,
            canonical = { PhoneNumbers.canonical(it.phoneNumber, context) },
            preferred = { !it.photoUri.isNullOrBlank() },
        )
    }
    val featured = people.filter { !it.photoUri.isNullOrBlank() }.sortedBy { it.sortOrder }

    // Everyone else she has saved. Not the phone's own address book: the SIM card and WhatsApp
    // write entries there that nobody chose for her.
    val rest = people.filter { it.photoUri.isNullOrBlank() }
        .map { DeviceContact(it.name, it.phoneNumber, null) }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp)
    ) {
        ScreenHeader(title = stringResource(R.string.contacts), onBack = onBack)

        if (featured.isEmpty() && rest.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.contacts_empty),
                    textAlign = TextAlign.Center,
                    fontSize = 20.sp,
                    color = Color.Gray
                )
            }
            return@Column
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(bottom = 16.dp)) {
            // As many rows as fit whole, so the list pages like the photos do.
            val textHeight = (52 * LocalDensity.current.fontScale).dp
            val rowHeight = maxOf(56.dp, textHeight) + 28.dp
            val heading = 52.dp
            val perPage = ((maxHeight - heading) / (rowHeight + ROW_GAP)).toInt().coerceAtLeast(1)
            val lists = rest.chunked(perPage)

            val pager = rememberPagerState { featured.size + lists.size }
            VerticalPager(
                state = pager,
                modifier = Modifier.fillMaxSize(),
                pageSpacing = 16.dp,
                // The next picture is ready before she gets to it.
                beyondViewportPageCount = 1,
                // A short swipe is enough, and it settles quickly.
                flingBehavior = PagerDefaults.flingBehavior(
                    state = pager,
                    snapAnimationSpec = tween(180),
                    snapPositionalThreshold = 0.15f
                ),
                key = { page ->
                    featured.getOrNull(page)?.let { "page-${it.id}" } ?: "list-${page - featured.size}"
                }
            ) { page ->
                val contact = featured.getOrNull(page)
                if (contact != null) {
                    FeaturedContactPage(contact = contact, modifier = Modifier.fillMaxSize())
                } else {
                    Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(ROW_GAP)
                    ) {
                        // Only a divider after the photos; on its own the list needs no label.
                        if (featured.isNotEmpty()) {
                            Text(
                                stringResource(R.string.contacts_address_book),
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                        lists.getOrNull(page - featured.size).orEmpty().forEach { entry ->
                            AddressBookRow(
                                entry = entry,
                                onCall = { makeDirectCall(context, entry.number) }
                            )
                        }
                    }
                }
            }
        }
    }
}

private val ROW_GAP = 12.dp

@Composable
private fun FeaturedContactPage(contact: QuickContact, modifier: Modifier = Modifier) {
    val context = LocalContext.current

    // Only offer the video call when WhatsApp has actually written an action row for this number.
    // That needs WhatsApp registered and the number in the system address book; until then the
    // button is simply absent, rather than a button that fails when she presses it.
    var videoCallRow by remember(contact.phoneNumber) { mutableStateOf<Long?>(null) }
    LaunchedEffect(contact.phoneNumber) {
        videoCallRow = withContext(Dispatchers.IO) {
            WhatsAppActions.findActionRow(context, contact.phoneNumber, WhatsAppActions.MIME_VIDEO_CALL)
        }
    }

    Column(modifier.fillMaxWidth()) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(contact.color).copy(alpha = 0.25f)),
            contentAlignment = Alignment.Center
        ) {
            val photo = contact.photoUri
            if (!photo.isNullOrBlank()) {
                Image(
                    painter = rememberAsyncImagePainter(photo),
                    contentDescription = contact.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Text(contact.emoji, fontSize = 110.sp)
            }
        }

        Text(
            // Her screen, so without the accents: the name is stored as spelled, for the speech.
            ContactNames.shown(contact.name),
            fontSize = 30.sp,
            fontWeight = FontWeight.W900,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)
        )

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            BigButton(
                vectorIcon = Icons.Outlined.Call,
                label = stringResource(R.string.contact_action_call),
                color = Color(0xFF38A169),
                tileHeight = 150.dp,
                modifier = Modifier.weight(1f),
                onClick = { makeDirectCall(context, contact.phoneNumber) }
            )
            // Both actions are always on the page, side by side, so the page looks the same for
            // every person. When WhatsApp has written no video row for this number yet — it has
            // none until WhatsApp is registered and the number is in the system address book — the
            // video button is dimmed and says so instead of silently doing nothing.
            val row = videoCallRow
            BigButton(
                vectorIcon = Icons.Outlined.Videocam,
                label = stringResource(R.string.contact_action_video),
                color = if (row != null) Color(0xFF16A34A) else Color(0xFF16A34A).copy(alpha = 0.35f),
                tileHeight = 150.dp,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (row != null && WhatsAppActions.startAction(context, row)) {
                        VideoCallConfirmer.expectQuestion(contact.name, contact.phoneNumber)
                    } else {
                        Toast.makeText(
                            context,
                            context.getString(R.string.contact_video_unavailable),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        }
    }
}

@Composable
private fun AddressBookRow(entry: DeviceContact, onCall: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onCall),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF38A169).copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                val photo = entry.photoUri
                if (!photo.isNullOrBlank()) {
                    Image(
                        painter = rememberAsyncImagePainter(photo),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Text(
                        entry.name.take(1).uppercase(),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.W900,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    entry.name,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    entry.number,
                    fontSize = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1
                )
            }
            Spacer(Modifier.width(12.dp))
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF38A169)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Call,
                    contentDescription = stringResource(R.string.contact_action_call),
                    tint = Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }
        }
    }
}
