# Fork findings — emporiaSMART.7lite (cover-and-voice)

Device under test: emporia E7LT, Android 16 / API 36, 720x1440 px @ 320 dpi (360x720 dp).
Upstream under test: cma58/senioren-launcher, branch `develop/restart-20261208`, commit `5d343b8`,
debug APK `com.seniorenlauncher.debug` 0.8.8-dev, built 2026-12-08.

Findings are ours, against upstream. Each needs a fix in the fork or a decision to live with it.

## F1 — BLOCKER: onboarding text-size screen does not scroll and traps the user

**Observed.** The first wizard step ("Welkom. Hoe groot wilt u de letters?") offers three sizes and a
VOLGENDE button. Selecting a size immediately re-lays out the whole screen at that size. On a 360x720 dp
screen, selecting "grote tekst" pushes the third option and the VOLGENDE button off the bottom; selecting
the third size ("reusachtig") makes the heading alone fill the entire viewport, broken mid-word
("Welko / m."), with every option and the button off-screen. The screen has no vertical scroll, so there
is no way to continue and no way to choose a smaller size. The only escape is the Back key, which exits
the wizard to the system launcher and abandons setup.

Confirmed independently by the device owner looking at the handset.

**Why it matters here.** The intended user is 80+ with roughly severe low vision and none in the
other. The largest size is exactly the option she would want, and it is the option that bricks the
wizard on this hardware.

**Fix in fork.**
1. Make the onboarding step scrollable, or pin the primary action to the bottom of the viewport so it
   can never be displaced by content.
2. Cap heading scaling independently of body scaling, so the title cannot consume the viewport.
3. Retune the size tiers for a 360 dp width. The third tier is not usable on this device at all.

## F2 — system high-contrast rendering is honoured but looks broken

**Observed.** With Android's `secure high_text_contrast_enabled=1`, every text run is drawn on an opaque
black box, fragmenting each wrapped line into separate blocks. Notably the app *does* honour system
accessibility settings, unlike the stock emporia launcher, which ignores them entirely.

**Decision.** System high-contrast is now disabled on the device (`high_text_contrast_enabled=0`); the
app's own high-contrast theme is used instead. Revisit after full integration.

## F3 — debug build renders slowly

**Observed.** `BufferQueueProducer` reported `fps=1.61` with frame durations up to 13.6 s on the privacy
screen, and taps appeared to be dropped when they had in fact been queued behind a slow frame.

**Status.** Unconfirmed as a real defect. Expected to be partly debug-build overhead (no R8, debuggable).
Re-measure on a release build before treating it as a bug.

## F4 — no Spanish, and the command vocabulary is Dutch

Locales present: `ar de en fr tr` plus default. No `values-es`. All remote commands and all replies are
Dutch keywords (`#WAAR`, `#STIL`, `#HELDER`). The fork needs `values-es` and Spanish command aliases.

## F5 — command authority is coupled to the SOS call chain

Upstream authorises remote commands by "is a starred SOS contact", and `#SOS_NU` calls the first SOS
contact. The fork must separate the two lists: authorised commanders (two sons plus the grandson, who is
technical support only) versus the SOS call chain (the two sons, who are in Spain).

## F6 — v0 transport is plaintext SMS authorised by caller ID

Per upstream `docs/PROTOCOL_SPECIFICATION.md`, SMS carries readable content and the sender number is not
cryptographic proof; the historical launcher even accepted a suffix match on the number. Anyone able to
spoof a caregiver's sender ID can request her location with `#WAAR`.

Upstream's own v1 design goal — per-caregiver pairing, explicit capabilities, request IDs, replay
protection, revocation, keys in Android Keystore, and TLS 1.3 for an optional online channel — is
unimplemented. Our WebSocket channel is that v1. Sensitive v0 commands should be restricted to the
authenticated channel once it works, with SMS retained as an unauthenticated-but-limited fallback.

## F7 — BLOCKER: permission step 1 can never be completed, only skipped

**Root cause, confirmed in source.** `ui/screens/PermissionsSetupScreen.kt` builds the LOCATIE category
with `ACCESS_BACKGROUND_LOCATION` on API 29+ (lines ~56-58), but that permission is **not declared in
`AndroidManifest.xml`** (zero occurrences). The system therefore returns `false` for it permanently, and
`isGranted = results.values.all { it }` (line 138) can never become true, so the advance affirmation at
line 277 is unreachable. The only working path is "NU EVEN NIET" (line 330), which skips the step.

Observed: with every runtime permission pre-granted via adb, tapping "JA, DIT IS GOED" seven times did
not advance; `GrantPermissionsActivity` launched and closed instantly each time.

**Fix in fork.** Drop `ACCESS_BACKGROUND_LOCATION` from the request array. The app holds
`FOREGROUND_SERVICE_LOCATION`, which covers SOS location while its foreground service runs. If background
location is genuinely wanted later, it must be declared in the manifest and requested in the separate
second-step flow Android requires, never bundled into one `requestPermissions` array.

## F8 — home screen layout breaks at 720x1440

The clock renders **overlapping itself** ("22:" drawn on top of "12"). The date wraps mid-word
("DICIEMBR / E") and is drawn in purple on black, which is poor contrast for low vision. The single
visible tile label is truncated to "TOEVOE...". The whole home screen appears tuned for a taller,
wider display than this one.

## F9 — the chosen high-contrast theme does not visibly apply

Selecting "Hoog Contrast (Fel)" (black with bright yellow) in the visual wizard produced a home screen
that still looks like the ordinary dark theme, not yellow-on-black. Needs tracing before we trust the
`#THEMA` command.

## F10 — remote screen viewing is enabled by default

"Hulp op afstand" (remote viewing via RustDesk) is **on by default** in the security step. For this
deployment that matches the grandson's technical-support role, and RustDesk is self-hostable, so the
relay can live on our own server and keep the traffic on our premises. It must be a deliberate choice,
not a default, and the senior should be able to see when it is active.

## F11 — main contacts are capped at four and double as SOS contacts

The wizard states that chosen numbers "worden direct als favoriet en SOS-contact ingesteld". Confirms F5
from the UI side: one list, maximum four, with no separation between a favourite to call and a number
authorised to command the phone.

## F12 — mixed Dutch/English strings in shipped UI

Examples: "Stel de launcher in als standaard **for** Home", "Dit vergrendelt de instellingen **for** de
senior". Hardcoded fragments rather than resource strings, which also means they will not be picked up
by the Spanish localisation in F4.

## F13 — fall detection exists, labelled beta

Sensor-based hard-fall detection that alarms and notifies SOS contacts. Off by default and honestly
marked as an aid, not a replacement for professional help. Worth revisiting for an 80+ user living alone.

## Device state after this evaluation

The debug build currently holds the HOME, SMS and DIALER roles on the handset, has all runtime
permissions granted, notification-listener access, draw-over-other-apps, install-unknown-apps and
battery-optimisation exemption. `secure high_text_contrast_enabled` is now `0`. One test contact
(Luis Alberto) is stored in the debug app. None of this is the final configuration; the debug build is
disposable and will be replaced by our fork build.

## F14 — the app is not actually localised; its UI is hardcoded Dutch

`res/values*/strings.xml` holds **19 strings** in each of `values`, `values-en`, `-de`, `-fr`, `-ar`,
`-tr`. Those 19 are the privacy screen plus `app_name`, `sos_emergency`, `call`, `messages`, `settings`,
`flashlight`, `contacts`, `back`. Everything else is hardcoded in Kotlin: roughly **729 candidate UI
string literals across 33 files** (209 of them bare `Text("...")` calls).

So the advertised multi-language support covers the privacy screen and six labels. Switching the device
to Spanish localises almost nothing; the date on the home screen is Spanish only because it is formatted
from the system locale.

**Consequence for the fork.** Spanish is not a `values-es` drop-in. It requires extracting the literals
of every screen we keep. The practical way to bound it is to cut the features this deployment does not
need first, then translate what remains.

Features surplus to requirements here: medication reminders, radio, step counter, magnifier, notes,
calendar, weather, and the self-update channel. Removing them also removes their permissions
(ACTIVITY_RECOGNITION, CAMERA, READ_CALENDAR/WRITE_CALENDAR, READ_MEDIA_IMAGES,
REQUEST_INSTALL_PACKAGES) and their dependencies (CameraX, Media3, Retrofit/OkHttp for updates —
though OkHttp must stay for the WebSocket channel), shrinking the APK and the attack surface.

Screens that must be kept and translated: home, phone/dialer, contacts, incoming call, calling,
messages, SOS, settings, remote support, and the two setup wizards.

## Verification of the F1 and F7 fixes on the handset (2026-12-08)

Both confirmed fixed on `com.seniorenlauncher.debug` built from commit `cfa5af5`.

**F1.** Selecting "DIT IS REUSACHTIG." no longer strands the user: VOLGENDE stays pinned at the
bottom, is tappable, and both the reading and the colour step advance at the largest scale.

**F7.** Tapping "JA, DIT IS GOED" on STAP 1 VAN 6 now opens the real Android location dialog, where
previously `GrantPermissionsActivity` opened and closed instantly. After granting "while using the
app", the green "VOLGENDE STAP →" appeared and advanced to STAP 2 VAN 6.

## F15 — headings and button labels scale with the body text and overflow

Selecting the largest size makes the step heading alone fill the viewport, hyphenated mid-word
("Welko / m. / Hoe groot wilt u de"), and clips the pinned button's own label to "VOL / GEN". The
wizard is completable (F1 is fixed), but the screen is unreadable at that setting. The chosen size
must scale body text and option cards only; headings and button labels need their own capped scale.
This is point 2 of the original F1 fix list, still outstanding.

## F16 — the pinned action overlaps content on the permission steps

On the permission wizard steps the pinned button is drawn on top of the grey "Privacy: ..." note
behind it, cutting the note in half. Same pattern as F15: the pinned action needs to sit in its own
row, not overlay the scrolling content.

## F17 — the senior emergency-contact step does not scroll

`SeniorSetupSteps.kt` `SeniorEmergencyStep` uses a plain non-scrolling `Column`. With the keyboard
open, the phone-number field and the BEWAAR/GUARDAR button are both behind the IME and unreachable;
the layout also shifts between the two fields depending on whether the name has wrapped. Filling the
step in needs the same scroll-plus-pinned-action treatment as the reading step. Neither text field
sets an IME action, so there is no way to move from the name to the number from the keyboard.

## F8 update — the home screen is worse than first recorded

At 720x1440 with Spanish strings the home screen renders with the clock drawn far off the right edge
and rotated out of the layout, the date reduced to a column of clipped purple glyphs, and no contact
tiles visible at all. Only the battery/Wi-Fi pill and the red "SOS AYUDA" button render correctly.
The home screen needs a rebuild for this display rather than a tweak.

## Spanish localisation verified on the handset

Commit `9d8f055` builds (`BUILD SUCCESSFUL`, debug APK 34,376,304 bytes) and runs in Spanish:
privacy screen, role screen, senior welcome, text-size step, colour step, emergency-contact step and
the SOS button are all Spanish. Remaining string issues seen on device:

- The role card "Preparo el teléfono para otra persona" is clipped by the card's fixed height.
- `SettingsScreen` language picker has no Spanish entry; Spanish comes only from `values/` being the
  default. Add `"es" to "Español"` when settings are revisited.
- `privacy_version_label` is a hardcoded "Versión 0.8.8" and will go stale.

## Home screen rebuilt to the agreed layout (verified on the handset)

Upstream's home screen was patched four times for sizing without ever showing a tile label, because
the layout itself spent the column on things she cannot read. It has been rebuilt instead:

- `HomeTopBar` is now only a 30sp clock and a 15sp sentence-case date. The battery/Wi-Fi capsule and
  the notification bell are gone.
- The full-width SOS bar is gone from the Scaffold `bottomBar`, replaced by page-indicator dots. The
  emergency action is the red `sos` tile, which calls `onSOSClick` — the confirmation dialog with a
  countdown, not the `sos` route's press-and-hold screen, which she cannot perform.
- Tiles are rounded rectangles (18dp) with Material **outline** icons (`TILE_ICONS` in
  `HomeViewModel`) instead of emoji, and sentence-case labels.
- `ALL_APPS` is ordered so a 2x3 page is exactly Llamar, Mensajes, Familia, Fotos, Cámara, SOS;
  `settings`, `wifi` and `bluetooth` (which `HomeViewModel` always forces visible) fall to page 2.
- Tile padding, icon size, gap and label size derive from the height the tile actually receives;
  horizontal padding is a fixed 6dp and the label is its own row, so the icon can never displace it.

Measured on `the handset` after the third attempt of ticket `66b8759476d03837af6f5da0b82a5a28`
(`a scratch folder/layout2-hier.xml`): six tiles of 270x325px, all six labels rendered in full
("Mensajes" at 236px inside a 269px tile), clock 94px tall, no pill, no bell, no SOS bar.

Remaining difference from the owner's reference image: its sixth tile is labelled "Emergencia" and
its second "WhatsApp". The sixth still reads "SOS" (`home_tile_sos`), which is shorter and fits on
one line; the second is still "Mensajes" because WhatsApp is not installed yet.

## Home screen made static and text-free (owner decision, verified on the handset)

The owner asked for no text on the tiles and no second page: "the more static the launcher the more
reliable". So:

- `BigButton` draws only the icon, at 58% of the tile height (up to 108dp). The label survives as
  the tile's `contentDescription`, so TalkBack and the voice assistant still announce it.
- `HomeScreenContent` has no pager, no page dots, no add-app tile and no long-press remapping. It
  renders exactly one page of tiles and ignores anything past it.
- `HomeViewModel` no longer forces `settings`, `wifi` and `bluetooth` onto the grid. Default tiles
  are phone, sms, contacts, photos, camera, sos.
- Settings is reached by **long-pressing the clock**, which opens the existing PIN dialog. That is
  the only route into Settings from the home screen; verified on device ("AJUSTES PROTEGIDOS" with
  the keypad).

Measured on `the handset` (`a scratch folder/static-hier.xml`): six tiles of 270x344px, no
text nodes inside them, each carrying its Spanish name as `content-desc`, no page dots.

## The dialer is only a keypad now (verified on the handset)

The owner: "The telefone probably only needs the numpad and the number being typed, nothing fancy
but big." `PhoneScreen` went from 855 lines to about 330: the tab strip, the recents/call-log list
and the device-contact browser are gone, because she cannot read a call log and people are reached
through Familia.

What is left is the typed number (46sp, one line, ellipsised) and a 4x3 keypad, then a delete and a
call button. Nothing in it has a fixed height: the keypad is nested weighted rows, so it takes
whatever the screen has left instead of being pushed past the bottom edge.

At the owner's instruction the two action buttons are colour-coded rather than labelled: the call
button is green at all times (only dimmed while there is nothing to call, never grey) and the
delete button is red. Verified on `the handset` (`a scratch folder/dialer3.png`).

## Familia rebuilt: a page per person, then the agenda (verified on the handset)

The owner: "The 'family' is where the saved contacts live in proper format. The members with a photo
should show first at one page by member scrolling down, and the rest of the agenda should leave as
an easy to read list."

- A saved contact **with a photo** gets a page of its own in a `LazyColumn`, sized
  `fillParentMaxHeight(0.92f)` so the next person peeks in at the bottom and scrolling is
  discoverable without instructions. The page is the photo filling the width, the name at 30sp, and
  the actions underneath.
- The actions are a green `Llamar` and, when it exists, a green `Videollamada`. The video button is
  drawn only when WhatsApp has actually written a video-call row for that number into the system
  contacts database, so it can never fail when pressed; when there is none, the call button takes
  the whole width.
- Everyone else — saved contacts without a photo plus `fetchAllDeviceContacts` — follows under
  "Resto de la agenda" as large single-tap rows, deduplicated by `normalizeNumber`. The heading is
  drawn only when there are photo pages above it.

Measured on `the handset` (`a scratch folder/familia2.png`): photo 656x640px, name row,
one full-width call button centred at x=360.

## Familia is read-only; the caregiver maintains the list

The owner: "If new contacts have to be added, the caretaker helper will do it." Adding, deleting,
favouriting and assigning a photo moved out of `ContactsScreen` into a new `ContactsManagerScreen`
on the `contacts_manage` route, reachable only from Settings, which is behind the PIN. The new photo
picker takes a persistable URI grant, so the photo still resolves weeks later.

Verified on the handset: Familia shows no add button and no delete or star controls; the caregiver
screen adds a contact, assigns a gallery photo and the person then appears as a photo page.

## The chosen-text-size feature is removed entirely (owner decision)

`eefc81c` fixed the double-scaling in `Theme.kt`, but the owner tested the result and concluded:
"not a single page is rendering properly with big letters, we may need to just restore the font size
to normal, remove that feature and manually patch the interfaces we care about."

Upstream's fixed-height layouts cannot survive a global zoom, and there are dozens of them. So the
feature is gone rather than patched:

- `Theme.kt` no longer overrides `LocalDensity` at all. Android's own accessibility font scale still
  applies; the app no longer adds a second one.
- The Settings slider, the setup wizard's reading-size step (`SeniorReadingStep`,
  `ReadingOptionCard`), the `#LETTER 1-5` remote command and `processFontSize`, the stored
  `font_size` preference, `AppSettings.fontSize`, `setFontSize` and `updateFontSize` are all
  removed. The wizard now goes from the welcome step straight to the colour step.
- The screens she uses are sized generously by hand instead.

One layout defect this exposed on the handset: the Settings colour-theme and button-size choosers
put three options in narrow side-by-side columns, which wrapped their labels one letter per line.
Both are now one full-width row per option.

Fixed heights on buttons and cards across the dialogs, settings, permission and setup screens were
also relaxed from `height(n.dp)` to `heightIn(min = n.dp)` so text can grow out of them rather than
be clipped by them.

## Known residue

- `settings_text_size` and the `setup_senior_text_*` strings are now unused in both locales.
- `#LETTER` no longer appears in the `Codes 2` help SMS. The remote command set is otherwise
  unchanged and still needs the F5/F11 split of command authority from the SOS call chain.

## Call and video call are separate buttons

The contact page used to carry one action. It now draws two: a green `Llamar` and a green
`Videollamada`. The video button is always present, because a contact page with a changing number
of buttons is harder to learn than one with a dead button. When WhatsApp has written no video
action row for that number the button is dimmed to alpha 0.35 and tapping it explains why
(`contact_video_unavailable`) instead of doing nothing.

## No status bar, no rotation

`MainActivity.hideStatusBar()` hides the system bars behind `WindowInsetsControllerCompat` with
`BEHAVIOUR_SHOW_TRANSIENT_BARS_BY_SWIPE`, re-applied from `onWindowFocusChanged` because Android
restores them after a dialog or a permission prompt. The clock, battery and carrier name mean
nothing to her and the icons invited taps that silenced the phone.

`android:screenOrientation="portrait"` on `MainActivity` pins the launcher. The device itself was
also set with `settings put system accelerometer_rotation 0` and `user_rotation 0`, because other
apps would otherwise still rotate.

## The emergency button calls every emergency contact

Upstream `SOSService` sent its SMS to the first SOS contact and dialled that one number. It now:

1. sends the alert SMS, with location when there is a fix, to every contact marked `isSosContact`;
2. forces the speaker on, so she does not have to hold the phone to her ear;
3. dials each emergency contact in saved order until one of them actually answers.

`awaitAnswered()` waits up to `CALL_APPEAR_TIMEOUT_MS` (10 s) for the call to appear in
`SeniorInCallService.currentCall`, then polls `call.state` every 500 ms for up to
`RING_TIMEOUT_MS` (35 s). It returns true on `STATE_ACTIVE` and false on `DISCONNECTED` or
`DISCONNECTING`; on failure it calls `SeniorInCallService.endCall()`, waits two seconds and moves
to the next contact. The state is polled on the `Call` object rather than on the retained
`callState` flow, which still holds the previous call's value when a new call starts.

Both SOS queries in `LauncherDatabase` now `ORDER BY sortOrder ASC, id ASC`, so "first contact"
means something. The notification and both SMS bodies are Spanish strings
(`sos_notification_title`, `sos_notification_text`, `sos_sms_with_location`,
`sos_sms_no_location`); the Dutch originals moved to `values-nl`.

## Header, dialogs and the caregiver list

- The back control is a blue (`0xFF2563EB`) 80dp button with a centred
  `Icons.AutoMirrored.Filled.ArrowBack`. It was a text glyph before, which sits on its baseline
  and never centres in a button.
- The header title is 26sp over up to two lines with overflow visible. Two attempts at shrinking
  it to one line failed on the handset: an `onTextLayout` feedback loop never fired, because a
  `Text` that already ellipsises reports a width that fits, and a `TextMeasurer` measured against
  `BoxWithConstraints` did not see a bounded width either. Wrapping is what actually works.
- The caregiver screen has its own short title (`contacts_manage_title`, "Contactos de Familia")
  rather than reusing the long Settings row label.
- Dialog buttons keep their label whole: `maxLines = 1`, `softWrap = false`, ellipsis, and 4dp
  horizontal content padding. "Guardar" was wrapping mid-word as "Guarda / r".
- The emergency contact card in the caregiver list is painted light yellow, so it now carries its
  own dark text colour. The theme's `onSurface` colours are for the dark background and rendered
  as unreadable grey on cream. Its three icon buttons are 40dp so they do not squeeze the name.
- The photo delete dialog was hardcoded Dutch and is now `photos_delete_title`,
  `photos_delete_body`, `photos_delete_confirm` and `photos_empty` in both locales.

A resource trap worth remembering: a raw apostrophe in `strings.xml` fails the build with
"Invalid unicode escape sequence". Use `&#8217;`.

## Known residue

- Contact names longer than about nine characters are still ellipsised in the caregiver list.
- `privacy_version_label` hardcodes "Versión 0.8.8" and the Settings language picker has no
  `"es" to "Español"` entry.

## Remaining hardcoded Dutch strings extracted

All remaining user-visible Dutch strings hardcoded in `app/src/main/java` have been extracted into
`res/values/strings.xml` (Spain-Spanish) and `res/values-nl/strings.xml` (original Dutch), bringing
both locales from 378 to 736 entries in lockstep:

- **Notification channels and foreground services**: `LauncherApp.kt` (all eight channel names and
  four descriptions), `FallDetectionService.kt` and `StepCounterService.kt`.
- **Receivers**: `AlarmReceiver.kt`, `CalendarReminderReceiver.kt`, `MedicationAlarmReceiver.kt`
  and `SmsReceiver.kt` (all caregiver SMS replies, error/usage replies, and the four `#HULP` code
  summaries; Dutch command keywords and `legacyStatusReply` were kept intact so command parsing and
  `SharedLegacyContractTest` remain unchanged).
- **Screens and utilities**: `PhotosScreen.kt` (including "Foto Albums", "Foto bekijken", toasts
  and button descriptions), `AlarmScreen.kt`, `AlarmTriggerScreen.kt`, `AllAppsScreen.kt`,
  `CalendarScreen.kt`, `FlashlightScreen.kt`, `MagnifierScreen.kt`, `MedicationScreen.kt`,
  `NotesScreen.kt`, `NotificationsScreen.kt`, `PrivacyScreen.kt`, `RadioScreen.kt`,
  `RadioMiniPlayer.kt`, `StepsScreen.kt`, `WeatherScreen.kt`, `WeatherViewModel.kt`,
  `AppLauncher.kt` and `UpdateManager.kt`.

Notable findings left untouched because they are logic or dead code rather than visible strings:

- `MainActivity.kt`, `MedicationAlarmReceiver.kt`, `SmsReceiver.kt` and `AlarmTriggerScreen.kt`
  passed human-readable Dutch strings (`"Medicijn:"`, `"BERICHT VAN BEHEERDER"`, `"TELEFOON ZOEKEN"`)
  as intent-routing sentinels. All three now read from shared string resources so routing stays in
  sync in both locales.
- `AlarmTriggerScreen.kt` and `WeatherScreen.kt` still hardcode `Locale.forLanguageTag("nl-NL")`
  for TTS, `CalendarScreen.kt` hardcodes `Locale("nl", "BE")`, `MedicationScreen.kt` hardcodes
  `Locale("nl", "NL")`, and `WeatherViewModel.kt` passes `language=nl` to the Open-Meteo geocoding
  API. Those should be switched to `Locale.getDefault()` if those screens are kept.
- `EmergencyInfoScreen.kt` contains Dutch sample data (`dummyInfo`/`dummyMeds`) behind a hardcoded
  `val isDemoMode = false` flag; left untouched.
- `SOSService.kt` and `NotificationListener.kt` had no remaining user-visible Dutch strings (only
  Dutch `Log.*` calls).

## The flip cover (stage cover-screen-1)

The cover leaves a window over the top 547 px of the panel and four moulded domes that press the
touchscreen underneath the opaque part. emporia's own cover screen is an ordinary activity,
`com.emporia.smartcover.launcher.activity.LauncherActivity`, and it holds the answer and reject
domes. We deliberately leave those alone: answering a call is the one interaction that must never
fail, so no code of ours sits in that path.

Measured on the handset (serial the handset):

- **Cover state arrives as a broadcast.** `com.emporia.hall_changed` is delivered to a
  third-party receiver registered with `RECEIVER_EXPORTED`, with both senses correct -- a
  simulated close logged `cover CLOSED`, a simulated open logged `cover OPENED`. This works
  whatever holds focus, which matters because with the cover shut emporia's activity is in front,
  not us. `com.emporia.broadcast.ACTION_COVER` is registered for as well.
- **The raw F5/F6 keys are a dead end on this device.** The hall switch has no keylayout, so it
  falls back to Generic.kl and surfaces as F5/F6 -- but the system consumes them before the
  focused app sees them. An injected F5 reached `dispatchKeyEvent` not at all, and instead came
  back as the hall broadcast. `Activity.onKeyDown` is worse still: Compose holds focus and
  swallows the key first. The handler is kept in `dispatchKeyEvent` as a fallback only.
- **Overlay geometry, from `dumpsys window`:** content `[0,0][720,547]`, top dome
  `[250,784][470,864]`, bottom dome `[250,974][470,1054]`. The green dome at (190,919) and the red
  at (530,919) fall outside every window of ours, so those touches pass through to emporia. The
  windows are `TYPE_APPLICATION_OVERLAY`, not focusable and not touch-modal, so emporia's activity
  below keeps focus and its own input.
- **Speech is real output, not just a synthesis request.** A top-dome press produced
  `AudioPlaybackConfiguration piid:623 state:started usage=USAGE_ASSISTANCE_ACCESSIBILITY
  content=CONTENT_TYPE_SPEECH deviceIds:[3] mutedState:none` -- device 3 is the loudspeaker, and
  it appears in none of the ducked, faded or muted lists. The `AudioHardening background playback
  would be muted` warning that accompanies it is informational.
- **The voice is chosen, not inherited.** The engine is Google TTS, already set to `spa-ESP`.
  Asking for the highest-quality offline Spanish voice selects `es-es-x-eee-local` (quality 400),
  which dispatches to `es-es-x-eee-lstm-embedded`, the neural voice rather than the compact one.
  She hears poorly as well as seeing poorly, so this is worth doing explicitly.
- **`STREAM_ACCESSIBILITY` is aliased to `STREAM_MUSIC` here.** Audio focus therefore does not
  duck a ringtone at all, so the incoming-call announcement lowers `STREAM_RING` for each sentence
  and restores it afterwards, including on an exception path -- she must never be left with a
  phone that rings at volume 1.

Still unverified, and needing hardware we do not have yet:

- Whether the window area passes touch at all. emporia places no hit target anywhere in the
  visible 0..547 band, which is strong evidence it does not, but it is an inference.
- The ringing announcement and the suppression of our own call UI while the cover is shut. Both
  need a SIM.

Verified since, by the owner on the handset:

- **The physical top dome works.** Pressed through the cover plastic, it speaks the time. The
  injected taps were not misleading about the input path.

## The dome pictures (stage cover-domes-1)

- **The domes are translucent, and emporia's glyphs shine through them.** The first cut of the
  cover overlay made both dome windows `PixelFormat.TRANSPARENT` and drew nothing in them, on the
  written assumption that they sit under opaque plastic. They do not: emporia draws the torch bulb
  and the camera on the screen underneath and the moulded dome shows them. The owner found this
  immediately -- the domes did our jobs while still showing emporia's pictures. Taking a dome's
  function means taking its picture too.
- **Measured glyph bounds, so ours cover theirs exactly:** emporia's bulb spans y 780..867 and its
  camera y 986..1041, while the answer and reject handsets occupy y 876..961. Our dome windows are
  sized into that gap -- top 96 px at `[250,776][470,872]`, bottom 84 px at `[250,972][470,1056]` --
  so no part of our overlay is ever drawn over the two icons she needs while it rings. After the
  change the green and red icons measure byte-identical to the capture taken before it.
- **The glyphs are drawn on canvas, not imported.** `CoverDomeGlyph` paints a loudspeaker and a
  microphone in heavy white on black. The dome aperture caps how large a glyph can be, so with size
  fixed, stroke weight is the only contrast left to give. The first attempt sized the glyph from the
  window's shorter side and produced a 47x61 px microphone against an 81x73 loudspeaker; sizing from
  the height instead, and fattening the capsule past a real microphone's proportions, brings them to
  90x80 and 62x79.
- Note for anyone reading the stage receipt: its reconciliation text, which the gate requires to
  stay byte-identical through a correction, still states the bottom window as 72 px spanning
  y 978..1050. The shipped value is 84 px spanning y 972..1056. The constraint that text records --
  clearing the call icons at y 876..961 -- still holds, with 11 px of margin.

## The keyguard eats the overlay (stage cover-keyguard-1)

- **An overlay window is dropped the moment the keyguard appears**, and with the cover shut that is
  every single wake of the screen, not an edge case. Found when the owner plugged in the charger:
  emporia's pale clock, torch and camera all came back. All three of our windows were still added
  but reported `mPolicyVisibility=false` with `mViewVisibility=0x0`, `mAppOpVisibility=true`,
  `parentHidden=false` and `mForceHideNonSystemOverlayWindow=false` -- hidden by the window policy,
  nothing of ours. `wm dismiss-keyguard` made all three `isVisible=true` at once, which settles it.
  emporia's cover activity is allowed over the keyguard and ours was not.
- **`FLAG_SHOW_WHEN_LOCKED` on the overlay's `LayoutParams` fixes it here.** The flag is deprecated
  for activities, which have `setShowWhenLocked` instead, but an overlay window has no such method
  and the policy still honours the flag on API 36. Verified by sleeping and waking the screen with
  the cover closed: `isKeyguardShowing=true` and all three windows `isVisible=true`, with the glyph
  and call-icon geometry measuring identical to the baseline.
- **Defect found here, fixed in stage cover-restore-state-1 below:** `CoverState` started at open and
  only ever reacted to a change, so a restart or a reboot with the cover already shut left her with
  no overlay until the cover was opened and closed again. The owner hit it on the next reboot
  ("original icons restored").

## The cover state is remembered, not asked (stage cover-restore-state-1)

- **Nothing on this device lets an application read the hall switch's current state.** Checked three
  ways: the hall is input device 7 `st_keys`, and an app cannot open an input device;
  `dumpsys sensorservice` lists no hall or lid sensor at all (MTK accelerometer, magnetometer,
  orientation, gyro, light, proximity, gravity, linear accel, rotation vector, uncalibrated mag,
  game rotation vector, significant motion, geomagnetic rotation vector, tilt detector, wake gesture
  and SAR, and that is the whole list); and the only cover-ish settings keys are `cover_limit_time`,
  `lid_behavior=0` and `notificationCountCover=1`, none of which carries the state. emporia's
  `com.emporia.hall_changed` broadcast is edge-triggered only.
- **So the last known state is written down.** `CoverState.setClosed` persists `closed` to
  SharedPreferences `cover_state` on every change, and `CoverState.restore(context)` reads it back in
  `LauncherApp.onCreate`, before `register`. Both ordinary cases come out right, because the cover is
  rarely moved while the phone is off.
- **A wrong remembered "closed" corrects itself without waiting for the cover.**
  `MainActivity.onResume` sets open, and the launcher cannot be in front while the cover is shut --
  emporia's cover activity is, which is the whole reason the overlay exists. The opposite error, a
  remembered open with the cover shut, is no worse than the defect being fixed and clears on the next
  real movement.
- **Verified across a real reboot**, cover untouched: `CoverState: cover CLOSED (via remembered
  state)` and all three windows back with identical geometry (content `[0,0][720,547]`, top dome
  `[250,776][470,882]`, bottom dome `[250,972][470,1066]`). Opening the cover then logged
  `cover OPENED (via launcher resumed)` and persisted `closed=false`.
- **Trap for later:** injected `KEYCODE_F5`/`F6` stopped producing emporia's hall broadcast after
  that reboot, with the process alive, the screen awake and the keyguard gone. Cause unknown.
  Injection only ever worked as a *transition* anyway. The fallback is to seed
  `shared_prefs/cover_state.xml` through `run-as` and reboot -- not `am start`, which fires
  `onResume` and sets open.

## The microphone dome listens (stage cover-voice-1)

- **The cover can be simulated again.** Injected `KEYCODE_F5`/`F6` stopped working, but
  `am broadcast -a com.emporia.hall_changed --ei hallstate 1` (and `0` for open) is picked up by our
  receiver and drives the whole mechanism. This is now the way to test the cover without touching
  the phone. Note the broadcast arrives more than once on this device, with alternating states
  settling on the one sent; `setClosed` is idempotent, so that is harmless, but a log read straight
  after an injection shows three lines, not one.
- **Recognition is on-device and offline.** `pm query-services -a android.speech.RecognitionService`
  lists `com.google.android.as` (Android System Intelligence) and the Google TTS one.
  `SpeechRecognizer.isOnDeviceRecognitionAvailable` is true, and
  `createOnDeviceSpeechRecognizer` is what the dome uses: there is no Google account on this phone,
  the owner's rule is that her data stays on his premises, and the cover has to answer the same in a
  dead spot as at home. Verified on the handset: `using the on-device recogniser`, the microphone
  opens, and silence comes back as `ERROR_NO_MATCH` (7) rather than hanging.
- **`RECORD_AUDIO` was not in the manifest at all**, and the on-device recogniser needs a
  `<queries>` entry for `android.speech.RecognitionService` to be resolvable under package
  visibility. Both added.
- **The prompt and the microphone cannot overlap.** Everything the launcher says goes out at the
  accessibility stream's maximum volume, so a recogniser started alongside "dime" hears the phone and
  nothing else. `Speaker.say` now takes an `onDone`, reported on the main thread, and listening
  starts from that. A bounded fallback starts it anyway after 2.5 s, because some engines never
  report an utterance done and a microphone that never opens is the worse failure.
- **A third way emporia's buttons came back, now closed.** `MainActivity.onResume` took being in
  front as proof the cover was open. That is true after a reboot, which is what it was written for,
  but an alarm, a message or the SOS screen can all bring the launcher forward with the cover still
  shut -- and that would have removed the overlay *and* persisted `closed=false`, so even a reboot
  would not have brought it back. `CoverState.correctRememberedOpen` now refuses once the cover
  itself has been heard from. Verified on the handset: with `closed=true` observed, bringing
  `MainActivity` to the front left all three windows in place and the preference still `true`.
- **What is left is a force-stop, and nothing can cover it.** `am kill` cannot touch the process
  because it holds the home role (verified: pid unchanged, overlay intact). An explicit force-stop
  does kill it, and then nothing restarts the launcher until HOME is pressed or the phone reboots. A
  manifest-declared receiver would not help: Android does not deliver an implicit broadcast to one,
  and emporia's hall broadcast is implicit. The alternatives are a foreground service held for the
  whole time the cover is shut, which costs battery the owner explicitly asked to protect, or
  nothing. Nothing, for now, and recorded here.
- **Gate note: attempt numbers are global to the ticket, not per check.** A receipt declaring
  `debug-apk` and `unit-tests` issues attempt 1 to the first and attempt 2 to the second;
  `--build-attempt 1` on the second is refused with `BUILD_ATTEMPT_CONSUMED`. Read `build-status`
  for the issued number rather than assuming each check starts at 1.

## The engine hands the words over as a partial, then says it heard nothing (stage cover-voice-1)

The microphone dome answered every spoken command with NO TE HE OIDO. Three things were
suspected: a background microphone, a missing Spanish model, a mis-set locale. The phone's own
logging settled all three and none of them was it.

- `installed=[es-ES] pending=[] supported=[...] online=[]` — Spanish is on the handset and the
  recogniser is genuinely offline. The system language is `es-ES` and so is the intent.
- `speech began` ... `speech ended, peak level 10.0 dB` — the microphone is live and loud.
- `partial: keys [current_locale, results_recognition, android.speech.extra.UNSTABLE_TEXT]
  transcripts [<para>]` then `partial: keys [final_result, ...] transcripts [<>]` then
  `recogniser error 7`.

So the on-device engine does transcribe. It delivers the words as **partial results** and then
closes the shot with an **empty final result** and ERROR_NO_MATCH: it is discarding a hypothesis it
is not confident enough of. `onResults` never carries the transcript. The empty final result was
all the cover screen ever saw, so NO TE HE OIDO was true from where it stood.

`VoiceListener` now keeps the last non-blank partial (the committed words plus the uncommitted
`UNSTABLE_TEXT` tail) and emits it as `Heard` when the shot ends with nothing. Her phone acts on
the words it did hear rather than ask her to repeat herself.

Two smaller things found with it:

- **What is shown must not be what is spoken.** The shown strings are upper case and unaccented so
  they can be read through the cover window; read aloud by the Spanish engine, `NO TE HE OIDO`
  comes out as a word that is not *oído*. Every answer now has its own spoken resource.
- **The EXTRA_SPEECH_INPUT_* silence lengths are ignored** by this engine: measured, it ended the
  shot 0.9 s after speech began. Keeping the partial is also what compensates for that.

## The panel carries its state as colour (stage cover-voice-1)

The owner's request, and the right signal here: a block of colour filling the cover window reaches
her at severe low vision when the words on it do not. Yellow (`#FFD400`, black text) while
it is her turn to speak, green (`#00C853`, black text) while it is doing what she asked, red
(`#D50000`, white text) when it failed, black with white figures the rest of the time. Verified on
the handset for the listening state.

## A reinstall takes the home role away (operational)

After `adb install -r`, `cmd role get-role-holders android.app.role.HOME` came back
`com.android.launcher3`: the role falls back to the stock launcher while the package's components
are gone and is not given back. Pressing HOME then goes straight to launcher3, with no wizard and
no chooser. `cmd role add-role-holder android.app.role.HOME com.seniorenlauncher.debug` restores it.
The durable answer is Familia pinning the launcher as device owner, so nothing can move it.

## The announcement did not look at which way the call went (stage missed-calls-1)

`CoverOverlay.loadLastCall()` asked the call log for the newest row with `DATE DESC LIMIT 1` and
never read `CallLog.Calls.TYPE`. A call she had just made was therefore announced as a call she had
received: "Te ha llamado Luis Alberto." The owner caught it by standing next to the phone and
listening; nothing in any diagnostic showed it, because the sentence was never written anywhere.

The query now asks for `TYPE = MISSED_TYPE AND DATE >= since` over a day, counts the rows, and says
how long ago the last one was. The empty case is spoken out loud -- "no tienes ninguna llamada
perdida" -- because silence is ambiguous to someone who cannot tell a phone with nothing to report
from a phone that did not hear the press.

The window is a day on purpose. Past that the sons have followed up, and a week-old missed call
repeated at every press is noise she has no way to switch off.

## Every sentence the phone says is logged (stage cover-speaker-log-1)

`Speaker.say()` writes `saying: <text>` at info. Both wording bugs so far -- a mispronounced
unaccented word and the wrong-direction call announcement -- were found by ear, by the owner, in the
room. The phone talks to someone who cannot report back what she heard, so the only way to test the
words from a desk is to read them out of the log:

```
adb logcat -c; adb shell input tap 360 824; sleep 4; adb logcat -d -s Speaker:* | grep saying
```

## The dome windows have to cover emporia's whole button, not its glyph (stage cover-dome-mask-1)

The first masks were measured against emporia's drawn icons: the torch bulb spans y 780..867 and the
camera y 986..1041, so the windows were 106 and 94 pixels tall. But each icon sits on a filled
circle 190 pixels tall, and the two ends of that circle went on showing above and below ours as blue
arcs. Measured from a screenshot: emporia's torch button is x 278..441, y 729..918, and its camera
button the same width about y 919..1109.

Both masks are now 190 tall, centred on the dome centres, which are exactly 190 apart -- so they
meet without overlapping and nothing of emporia's is left between them. `DOME_W` already cleared
both circles and still leaves emporia's answer glyph (x 179..200) and reject glyph (x 487..572)
alone, which she needs while it rings.

The paint was the smaller half of this. Whatever is not masked is emporia's button and is pressable
at exactly the place her thumb goes. That is not hypothetical: during this stage a scripted tap at
360,824 landed while our overlay was not yet up after a reinstall, and switched the torch on. It
stayed on until Quick Settings was opened and `Linterna` was turned off by hand; `dumpsys
media.camera | grep 'Torch for camera'` shows the on and off events, newest first, and an unmatched
"turned on" means it is still lit. The lesson for scripts is to check the overlay is up first --
`dumpsys window windows | grep -c seniorenlauncher.debug` is 12 with it and 9 without -- and the
lesson for the product is that the mask is a guard, not decoration.

The green stripe at the bottom centre (x 352..367, y 1256..1440) is also emporia's, and is left
alone: it is behind the opaque part of the cover and she never sees it.
