# AGENTS.md

Guide for developers and AI coding assistants working on **meshcore-voice**. Read [README.md](README.md) for what the app does and [SPEC.md](SPEC.md) for the full specification and test plan.

## What this is

An Android app that bridges one private MeshCore channel to Google Voice SMS for a fixed list of contacts. A phone, plugged into a MeshCore radio over USB, reads commands from the channel, sends texts through the Gmail API to a contact's `…@txt.voice.google.com` address, polls Gmail for the replies, and posts them back on the channel.

## Layout

| Module | Type | Contents |
|---|---|---|
| `core/` | Kotlin/JVM, no Android imports | Frame codec, companion protocol, `CompanionClient`, `RadioLink` (connect, preset check, channel write, reconnect), all bridge rules (`Bridge`, `CommandParser`, rate limit, retry queue, inbox, dedupe), Gmail poller and parsers. **Every unit test lives here.** |
| `app/` | Android app | Android USB transport, encrypted store, real Gmail (REST), foreground service, boot receiver, screens, debug-only adb hooks (`src/debug/`) |
| `harness/` | JVM command line | Mac-side radio tools: `probe`, `bridge`, `fieldsim`, dev-only radio configuration |
| `scripts/` | shell | `dev-adb.sh`, `dev-provision.sh` for driving a debug build over adb |

Rules live in `core/`, behind small interfaces (`Transport`, `GmailClient`, `GmailInbox`, `MeshPoster`, `Clock`). Keep Android code out of `core/` so tests run on the JVM. All tunable numbers are in `core/.../bridge/Limits.kt`.

## Commands

Gradle needs **JDK 17**. If your default `java` is newer, set `org.gradle.java.home` in `~/.gradle/gradle.properties` (not in this repo).

```bash
./gradlew :core:test :harness:test :app:testDebugUnitTest      # all unit tests, no hardware
./gradlew :app:assembleDebug :app:assembleRelease              # APKs in app/build/outputs/apk/
./gradlew :harness:installDist                                 # Mac tools: harness/build/install/harness/bin/harness
```

Run the unit tests several times in a row after touching timing-sensitive code (`RadioLinkTest`, `CompanionClientTest`). A test that passes once and fails later is a bug.

## Test rig (optional, needs hardware)

Two radios on the **Companion USB** firmware, both on the preset in `Preset.kt`, plus an Android phone:

- **Bridge radio** plugged into the phone (a USB-C cable that carries data; if `adb shell dumpsys usb` shows `current_mode=none` the phone sees nothing, so swap the cable).
- **Field radio** plugged into the Mac, acting as the field companion.
- The phone is driven over **wireless adb**. Reconnect after a Wi-Fi change or reboot (the port changes): find it with `dns-sd -B _adb-tls-connect._tcp local.`, resolve with `dns-sd -L <instance> _adb-tls-connect._tcp local.`, then `adb connect <ip>:<port>`. If `adb connect` says "No route to host" while `ping` works, run `adb kill-server` and retry. Android turns Wireless debugging off when Wi-Fi drops, so re-enable it on the phone.
- Use a **throwaway channel**, never a real one. `harness/harness.local.properties` is created automatically with a random secret on first use and is gitignored.

Harness commands (`harness <command> --port /dev/cu.usbmodemXXXX`; only one program can hold a radio at a time):

```
ports                                    list radio serial ports
probe info                               handshake, firmware, radio settings, preset check (read-only)
probe setup-test-channel [--slot N] [--send "text"]
                                         set the radio clock and write the throwaway test channel
probe say --text "…" [--wait S]          send one line on the test channel, print replies
probe listen [--seconds N]               print channel messages as they arrive
probe pair-test --sender P --receiver P  two radios: prove receiving, measure the line cap
probe configure [--name N]               put a radio on the preset and rename it (dev tool)
bridge --port P [--gmail accept|fail|auth]
                                         run the real bridge on the Mac against a radio, fake Gmail
fieldsim --port P                        scripted field companion; exits non-zero on a failed scenario
```

Driving a **debug** build on the phone:

```bash
scripts/dev-provision.sh [contact]   # pushes the throwaway channel and a contact with a FAKE reply address
scripts/dev-adb.sh start | stop | state | logs | sample
scripts/dev-adb.sh mode fake_accept|fake_fail|fake_invalid_grant|real
scripts/dev-adb.sh inject <from-address> "<body>"   # fake inbound Voice text
```

Typical loop: `./gradlew :app:installDebug`, `dev-provision.sh`, `dev-adb.sh start`, `dev-adb.sh state`, run `fieldsim` on the Mac, read `dev-adb.sh logs`.

## UI and design system

The app uses Material 3 (`com.google.android.material`) with plain XML layouts and `AppCompatActivity`.

- **Theme and colors:** `res/values/themes.xml`, `res/values/colors.xml`, and the dark overrides in `res/values-night/colors.xml` (same color names). Never hard-code a color in a layout or in code: use `?attr/colorX` or `@color/...`, so both themes stay in step. Status colors are `status_ok`, `status_warn`, `error` and `status_idle`, each with a `*_container` pair.
- **Screens:** `activity_main.xml` (status headline, then Connections and Activity cards, rows from `row_status.xml`) and `activity_settings.xml` (grouped cards, Save pinned below the scrolling area). Contacts use `item_contact.xml` and `dialog_contact.xml`.
- **Light and dark:** follows the system by default. The operator can force one in Settings. The choice is stored in plain preferences by `ThemePrefs`, applied in `MeshcoreVoiceApp`.
- **Edge to edge:** Android 15 draws apps behind the system bars. `View.fitSystemBars()` (in `SystemBars.kt`) pads a screen's root for the bars and the keyboard. Call it on every new screen's root.
- **A theme change restarts the screen.** Anything a screen holds in memory must survive that. `SettingsActivity` keeps its unsaved contact draft in a `ViewModel` (memory only, so reply addresses never reach saved state) and gives its `ScrollView` an id so the scroll position is restored.
- **Rules of the design:** status is never shown by color alone (a word always sits beside the dot); touch targets are at least 48dp; text pairs meet WCAG AA contrast (4.5:1) in both themes; one primary action per screen.
- **Checking changes on a phone:** `adb shell cmd uimode night yes|no` flips dark mode, `adb exec-out screencap -p > shot.png` takes a screenshot, and `adb shell uiautomator dump` lists on-screen text and bounds. Screenshots of a real phone show real data: keep them out of the repo.
- **A debug build on a real phone** replaces the release build and starts with a fake Gmail. Reinstall the release build (`adb install -r app/build/outputs/apk/release/app-release.apk`) when you are done.

## Demo build and screenshots

`./gradlew :app:installDebug -Pdemo` installs the debug app as a **separate app** (`com.meshcore.voice.demo`) next to the real one. It runs against a simulated radio (`DemoRadio`, debug sources only) with a fake Gmail, so it can be run and photographed without any hardware, real accounts, or real data, and it never touches the real app's store. The real app is not affected. A release build contains none of this.

To redo the README screenshots after a UI change:

1. Install the demo build, open it once, and allow the notification prompt.
2. Provision fake data: push a `provision.json` to `/sdcard/Android/data/com.meshcore.voice.demo/files/` (channel name, a random 32-hex secret, `gmailAccount` such as `you@example.com`, and contacts with `1555…` numbers and fake tokens), then broadcast `PROVISION`. Use `PKG=com.meshcore.voice.demo scripts/dev-adb.sh start`.
3. Give the Activity card some content: `dev-adb.sh inject <fake-address> "<text>"` for an inbound text, and the debug `HEAR` action (`--es text 'field: mom need help'`) for a mesh command.
4. `adb shell cmd uimode night yes|no` for each theme, and `adb exec-out screencap -p`. Crop off the status and navigation bars (`sips -c 2160 1040 --cropOffset 100 20`), shrink to about 520px wide, and **strip all PNG metadata** (the screenshot tool embeds EXIF and XMP).
5. Look at every image before committing it, and uninstall the demo app.

## Rules that matter

- **Never commit or log secrets.** No channel secrets, reply addresses (they contain a token), OAuth tokens, real phone numbers, keystores, or `*.local.properties`. Logs show contact names and the last four digits only. Tests use fake numbers (`1555…`) and fake tokens.
- **The app must never change radio settings.** Setting radio parameters, the node name, or TX power exists only in `harness/` (`RadioConfig.kt`), for development.
- **Debug builds default to a fake Gmail.** `real` mode really texts the configured contacts. Switch to `fake_accept` before running scripted scenarios. In real mode, only text a contact that is the developer's own phone.
- **No allowlist, by design.** Any sender on the channel may command the bridge, except the bridge's own node name. The channel secret is the only lock.
- The release build has no debug hooks (`src/debug/` is not compiled in) and is always real Gmail.
- Keep `SPEC.md` and `README.md` in step with behavior changes.

## Verified on hardware

Heltec T114 radios, MeshCore Companion USB v1.19.0 (build 03-Dec-2026, protocol code 14); Android 15 phone. Confirmed against the real devices:

- USB framing: `<` + little-endian uint16 length + payload to the radio; `>` + length + payload from it. The serial port needs DTR raised.
- Commands used: app start `0x01`, send channel text `0x03`, set device time `0x06`, sync next message `0x0A`, device query `0x16`, get channel `0x1F`, set channel `0x20`. Push `0x83` means "messages waiting". Dev-only: set advert name `0x08`, set radio params `0x0B` (frequency in kHz, bandwidth in Hz), set TX power `0x0C`.
- Receiving, the line cap, and the whole text round trip (command in, SMS out, reply back) work end to end.

## Pitfalls found on real hardware

- **Never block in a push handler on the serial reader thread.** A handler that sends a command waits for a reply the reader can no longer deliver. `CompanionClient` runs push handlers on a separate worker thread.
- **The radio silently cuts channel lines at 160 bytes** (sender name + `: ` + text), with no error. The bridge refuses any received line of 160 bytes or more as `too long`, because it may be truncated.
- **Identical packets are dropped.** Two identical replies in the same second (`sent mom` twice) look like one packet, and the receiving radio discards the second. `RadioLink` makes post timestamps strictly increasing.
- **Channel messages are not acknowledged.** Replies can be lost to collisions, including a reply sent while the other side is transmitting. Test scenarios must not send back-to-back commands and expect every reply.
- **Commands queued in the radio** while the bridge is down are executed after it reconnects if they are under 10 minutes old.
- **The Google authorization result carries no email** unless an `email` scope is requested. The app reads it from Gmail's own profile call instead, so it needs only the two Gmail scopes.
- **A real Google Voice copy** is: a blank line, a bare `<https://voice.google.com>` line, the message text, an optional `To respond to this text message…` line, then a footer starting with `YOUR ACCOUNT`. The body parser strips the first and last parts.
- **Foreground service rules.** The service type is `connectedDevice`, which needs a normal permission such as `CHANGE_NETWORK_STATE` to start before USB permission exists. A start from the background can throw `ForegroundServiceStartNotAllowedException`. Some phones re-send the boot event when an app leaves the stopped state, so `BootReceiver` catches it. The encrypted store is unreadable until the first unlock after a reboot.
- **`adb shell` flattens quoted arguments**, so a value containing spaces loses everything after the first word unless it is quoted for the phone's shell (see `scripts/dev-adb.sh`).
- **Airplane mode can leave Wi-Fi on** (Samsung keeps it if it was re-enabled). To test network loss, turn Wi-Fi off too.
- Injected debug mail ids must be unique across restarts, because handled message ids are remembered and a repeat is silently skipped.
- `zsh` does not split an unquoted variable into words. Use arrays or functions, and never hide grep errors when scanning for secrets (a silent failure looks like a clean result).

## Known gaps and ideas

- No CI. The unit tests need only JDK 17, but configuring the project needs the Android SDK.
- A quiet mode that ignores messages that are not commands, so the bridge can share a chatty channel.
- A daily send cap in addition to the hourly limits.
- A BLE transport behind the existing `Transport` interface (needs the BLE companion firmware).
- Release builds are signed with the debug key so they match the OAuth client's SHA-1. A real keystore would need its own client registration.
