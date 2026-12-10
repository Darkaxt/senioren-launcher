# Remote maintenance from the caregivers' app

Owner's requirement: "the caregiver app should be able to manage everything maintenance related
remotely", including contact photos. Everything a caregiver used to have to do with the phone in his
hand -- contacts, who is called in an emergency, who may give commands, photos, blocked numbers,
alarms -- can be seen and changed from the caregivers' app, over the relay, with SMS as the fallback
wherever a text command can carry it.

Settings that were already remote (ring and media volume, silent mode, brightness, screen timeout,
Wi-Fi, Bluetooth, PIN, lock, scam protection, fall alarm, church zone, restart) stay as they are.
Medication and agenda are on the battery cut-list and are not extended.

## Requirements

| ID | Requirement | Acceptance |
| --- | --- | --- |
| M1 | The phone's state reports its maintenance lists: contacts (id, name, number, SOS, may command, order, photo fingerprint), blocked numbers, alarms (id, time, label, on). | Unit test of the state JSON; relay state on the server shows the lists after a visit. |
| M2 | The relay stores and forwards those lists inside the state, validated (lists of flat objects or strings, bounded), still within the 8192-byte frame. | Relay tests. |
| M3 | Contact commands, same text over SMS and relay: `#CONTACT <name...> <number>` adds or, for a known number, renames (multi-word names); `#CONTACT_WIJZIG <id> <number> <name...>` edits; `#VERWIJDER_CONTACT <id or exact name>` removes exactly one and refuses an ambiguous name; `#SOS <id> AAN/UIT`; `#BEHEER <id> AAN/UIT`; `#VOLGORDE <id> <id> ...`; `#FOTO_WEG <id>`. | Unit tests of the parsing and the safe matching; handset run over the relay. |
| M4 | Who may command by SMS is its own flag, separate from the SOS chain (finding F5/F11). Database 9 -> 10 by a real migration that keeps every contact; existing SOS contacts keep their command right. The phone refuses a change that would leave nobody allowed to command. | Migration test (schema SQL), guard unit test, handset upgrade keeps the contacts. |
| M5 | `#DEBLOKKEER <number>` and `#WEKKER_WEG <id>`. | Unit/handset check. |
| M6 | Contact photos: the caregiver picks a picture; the app crops it square, scales it to 480 px and sends a JPEG in a `photo` frame (at most 96 KiB). The relay forwards it at once to an online phone, otherwise keeps it on its volume (one per contact, at most 12, 7 days) and hands it over on the phone's next visit, deleting it once handed over. The phone stores it in its private files, sets it on the contact and answers. Photos do not go over SMS. | Relay tests; handset shows the photo on the contact's page. |
| M7 | The caregivers' app has a Contacts tab: the list in the phone's order with SOS, command and photo marks; add, edit, remove (with confirmation), SOS and command switches, move up/down, set and remove photo; blocked numbers with unblock; alarms with add and remove. | Emulator screenshots against the live relay state. |
| M8 | The fall-alarm card names the SOS contacts the phone reports instead of fixed names. | Emulator screenshot. |
| M9 | PROTOCOL.md describes the lists and the photo frame; nothing personal is published (scrub passes). | Publish run. |

## Plan and ledger

| Stage | Covers | Status | Evidence |
| --- | --- | --- | --- |
| S1 source: relay (lists in state, photo frame, store, tests, PROTOCOL.md) | M2, M6 relay, M9 | COMPLETE | the user-relay 0b54cee, then f57361e (`bye`): 20 relay tests pass; deployed, served file hash matches the commit, no host port published. |
| S2 source: launcher (state lists, commands, migration, command flag, photo receipt) | M1, M3, M4, M5, M6 phone | COMPLETE | Build and 65 unit tests pass; handset upgrade 9 -> 10 kept every contact. Correction after validation (stage remote-maintenance-2): on a quarter-hour visit `drained` cut the session short after a command, and the next command was forwarded into the closing socket and lost without an answer. The phone now keeps the window open while commands come and says `bye`, carrying out whatever arrives before the close; the relay queues what comes after `bye`. 66 tests pass. |
| S3 source: caregivers' app (decode, Contacts tab, photo send, fall card) | M6 app, M7, M8 | COMPLETE | Build and 25 unit tests pass. |
| S4 validation: relay tests + redeploy; launcher and app build/tests; handset over the live relay; emulator UI | all | COMPLETE | Live probe over the relay on the handset, 32 commands, every one answered: add, SOS and command switches, order, photo (file written, reported fingerprint equals the sent JPEG's), photo removal, edit, both guards refuse the last commander and the last SOS contact, remove, alarm add/remove, block/unblock. Emulator against the live state: Contactos list in the phone's order with SOS/Órdenes/Foto marks, contact dialog with the live switches, fall card naming the SOS contacts. Note: a photo set by another caregiver shows as the initial in this app, which keeps only photos it sent itself. |
| S5 publish both forks | M9 | COMPLETE | publish-public.sh in both repositories after the final commit; scrub passed. |
