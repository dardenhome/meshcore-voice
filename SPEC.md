# meshcore-voice

Build an Android app that lets a MeshCore companion send a short text to a few named people, and lets their replies come back onto the same private channel.

This is an emergency bridge for a fixed list. It is not a general MeshCore-to-SMS gateway. A name that is not in the contact table is not sent. A phone number typed on the mesh is not sent.

## How it works

The path was confirmed by hand before anything was built. A new email from the Gmail account that owns the Voice number, sent to a saved `…@txt.voice.google.com` address, arrived on the recipient's phone as an SMS from the Voice number.

```
field companion
  → private MeshCore channel (flood)
    → repeaters
      → USB companion radio
        → this Android app
          → Gmail send to the saved Voice reply address
            → SMS on that person's phone

their reply
  → Google Voice
    → Gmail copy from @txt.voice.google.com
      → this app
        → one line back on the private channel
```

The phone is the bridge host. It has internet, the Google account that owns the Voice number, and a USB connection to a companion radio. The official MeshCore app is not installed. This app is the only client of that radio.

## Hardware and firmware

* An Android phone that supports USB host (OTG). Leave it plugged into power and on Wi-Fi.
* A MeshCore radio flashed with the **Companion USB** build, not the BLE companion, not a repeater, and not a room server. USB and BLE are different firmware builds.
* USB cable with the phone as host. The radio enumerates as a USB serial device (CDC ACM, or a common USB-UART chip).
* The radio stays on the mesh's radio preset and is placed where a flood from the field companions can reach it, directly or through repeaters. The values below are the author's mesh. They live in `Preset.kt`, and anyone else must change them to match their own mesh:

  | Setting | Value |
  |---|---|
  | Frequency | 910.525 MHz |
  | Bandwidth | 62.5 kHz |
  | Spreading factor | SF 7 |
  | Coding rate | CR 5 |

The app reads the radio's current parameters at connect. If frequency, bandwidth, spreading factor, or coding rate differ from that preset, the bridge does not start and the screen says what is wrong. The app does not retune the radio.

## Out of scope

* Public channels, hashtag channels, and room servers.
* Repeater administration.
* Texting an arbitrary number, a number pasted into a mesh message, or anyone who is not a row in the contact table.
* Pictures, MMS, group texts, and voicemail. A voicemail notice is not an SMS address. Only mail from `@txt.voice.google.com` is a text.
* Driving the Google Voice app with accessibility, notification scraping, or an unofficial Voice website client.
* Carrier SMS through the phone's SIM. The number people see is the Voice number.
* Running the MeshCore bot on the Mac. The phone is the host.
* A second client sharing the radio. One USB connection, this app only.

## Mesh protocol

Use the companion protocol documented in MeshCore:

* https://github.com/meshcore-dev/MeshCore/blob/main/docs/companion_protocol.md
* USB framing is documented in the Companion Radio Protocol wiki. The app sends a frame as `'<'` (0x3C), then a little-endian uint16 length, then the payload. The radio sends `'>'` (0x3E), then the length, then the payload. Follow the current firmware doc if those bytes ever disagree with a newer revision, and record the firmware version the app was tested against.

On connect, in order:

1. Open the USB serial port and perform the device query and app-start handshake.
2. Read self info. Show the node name, firmware version, and radio parameters.
3. Refuse to start the bridge when the preset does not match.
4. Write the private channel into one channel slot: display name, and the same 16-byte secret the field companions use. The secret is entered once in the app and stored on the phone. It is never committed to this repo.
5. Set the phone clock onto the radio when the protocol requires a timestamp on send.
6. Listen for the messages-waiting push and pull queued messages until the radio reports none left.

Channel text is capped at 160 bytes for the sender name, the colon-space, and the text together. (Measured on Companion USB v1.19.0 with two Heltec T114 radios: lines up to 160 bytes arrive whole. At 161 bytes and above the radio accepts the send without an error and the receiver gets the line cut to 160. The protocol document's "133 characters" is out of date. The firmware never refuses an over-long line, so the app must enforce the cap itself.) Keep every line this app sends under that cap. If a reply or an inbox dump does not fit, send several short lines, in order, rather than one line the firmware will cut.

Ignore any channel message whose sender name is this radio's own node name. That prevents a loop. Also ignore any channel message whose full text exactly matches a line this app posted in the last 5 minutes, so a renamed radio or a shared node name cannot cause a loop.

### Duplicate and stale channel messages

Flood routing can deliver one message more than once, and the radio can hand back old messages after a reconnect. Before acting on a channel message:

1. **Dedupe.** Key each message on `(sender name, sender timestamp, text)`. Keep keys for 10 minutes. A repeated key is dropped with no reply and no side effect.
2. **Freshness.** Drop, with no reply, any message whose sender timestamp is more than 10 minutes older than the phone clock. A stale `mom come now` must never become a text. Do not drop a message for having a timestamp in the future, because field companion clocks drift. Cap future skew at 24 hours and drop anything beyond that.

Both limits are constants in one file (see Constants). Inbox contents are not subject to freshness, because they are inbound SMS, not mesh commands.

The companion queues messages in RAM while the app is briefly disconnected. A reboot of the radio clears that queue. The app's own inbox, below, is the copy that survives.

## Who may send a command

Anyone who holds the private channel secret may send a command. The channel secret is the only boundary. There is no sender allowlist.

The sender name on a channel message is typed in by whoever owns the sending radio, and nothing authenticates it, so a list of allowed names would only stop accidents, not a person who holds the secret. It also adds a way to fail silently, since a renamed radio would stop working with no message. The operator decided to leave it out.

What follows from that:

* Treat the channel secret as the real credential. Share it only with people who may cause texts to be sent from the Voice number. If it leaks, rotate it on the bridge radio, on every field companion, and in this app. The README says so.
* The bridge answers `unknown` to a channel message whose first word is not a command or a contact. On a channel that people also use to chat, the bridge will answer `unknown` to each ordinary message. Use a channel dedicated to the bridge.
* The rate limits below, which the operator can change in Settings, cap the damage from a mistake or a misbehaving radio.

The bridge still ignores messages whose sender name is its own node name, lines it posted itself in the last few minutes, duplicates, and stale messages (see Mesh protocol).

## Commands

A channel message body, after the sender's `Name: ` prefix, is one line. The first token is the command. Matching is case-insensitive. The rest of the line is the argument.

| Command | What the app does | Reply on the channel |
|---|---|---|
| `help` | Lists the command names and the contact names | One short line, split if needed |
| `status` | Reports USB, channel, Gmail sign-in, last successful Gmail poll, last bounce, queue depth, radio firmware version, and contact count | One short line, split if needed |
| `inbox` | Sends the newest stored inbound texts, oldest first | `mom: on my way`, one text per line |
| `test mom` | Sends the SMS body `mesh test` to that contact | `sent mom` after Gmail accepts it |
| `mom need help at the gate` | Sends `need help at the gate` to the contact named `mom` | `sent mom` after Gmail accepts it |

Rules:

* Contact names are a single token: letters, digits, and hyphens. Store and match them in lowercase. `mom` and `Mom` are the same contact.
* Reserved first tokens are `help`, `status`, `inbox`, and `test`. A contact cannot use those names.
* `test` with a missing or unknown name replies `unknown`.
* An unknown first token replies `unknown`. It does not try to send.
* A known name with an empty message replies `empty`.
* The SMS body is the line after the contact name, trimmed. The app sends that body and nothing else. It does not add a mesh username or a prefix.
* The SMS body must be at most 160 GSM-7 characters of plain text. If it is longer, or if it contains characters that would split or change encoding, reply `too long` and do not send.
* Reply `sent <name>` only after the Gmail API accepts the message. On failure, reply `failed <name>` and keep the outbound in a retry queue.
* Do not send the same `failed` line more than once for the same command. Retry quietly, then report once when it succeeds (`sent <name>`) or when the queue gives up (`gave up <name>`).
* **Rate limit.** At most N outbound SMS per contact and M in total in any rolling hour. The defaults are N = 10 and M = 30, and the operator can change both in Settings (allowed ranges: 1 to 500 per contact, 1 to 1000 in total). A change applies immediately. Over the limit, reply `limit` and do not send or queue. The limit counts messages Gmail accepted. `test` counts like any other send.
* **Reply size.** One command produces at most 8 mesh lines. `help` and `status` are written to fit in that. `inbox` sends the newest 5 stored texts, oldest first. If a long text splits into several lines, the whole reply is still capped at 8 lines, and the last line ends with `…` when anything was cut.
* Replies sent on the channel are posted under this radio's own node name. They do not impersonate a contact or a sender.

## Contact table

Each row is one person the mesh is allowed to text.

| Field | Meaning |
|---|---|
| `name` | The token typed on the mesh, such as `mom` |
| `phone` | Digits of their phone number, used to match an inbound Voice copy |
| `replyAddress` | The full address, such as `15550001111.15552223333.AbCdEf1234@txt.voice.google.com` |
| `lastVerifiedAt` | When a send to this address was last confirmed by a manual test, or null |

The reply address has this shape:

```
<voice-number>.<their-number>.<token>@txt.voice.google.com
```

The token is a secret. Logs may show the contact name and the last four digits of the phone number. Logs must not show the token or the full reply address.

Creating a row is a manual setup step. The operator gets the address from a text that Gmail already received for that person (they texted the Voice number, or the operator sent the first text from the Voice app and a later reply produced the copy). The app does not invent an address and does not send to a number that has no stored address.

When a new inbound text arrives and the address contains a different token for the same phone number, replace `replyAddress` with the new one.

The operator can edit, add, and delete rows in the app. Deleting a row stops both directions for that person.

## Outbound mail

Send with the Gmail API as the signed-in account, the same account that owns the Voice number.

* To: the stored `replyAddress` exactly.
* From: that Gmail account.
* Subject: empty, or a single space if the API requires a subject.
* Body: the SMS text only, as `text/plain`. No HTML part, no images, no signature.
* Do not send to `grandcentral.bounces.google.com`. That address is the bounce path on the inbound copy and does not deliver an SMS.

**Forward messages to email** must stay on in Voice. The app cannot turn it on. The status screen says that sending and receiving both depend on it.

If Gmail is not signed in, or the send fails, do not claim success on the mesh.

## Inbound mail

Poll Gmail. Do not use Gmail push or Pub/Sub. The phone is not a public HTTPS endpoint.

* Scope the poll to mail from `@txt.voice.google.com`.
* Poll every 20 seconds while the bridge is running. Back off if the API rate-limits, and show the delay on the status line.
* Remember the Gmail message id of every copy already handled. A restart must not post the same text again.
* Parse the From address. The second number is the sender's phone. Normalize both numbers to digits before comparing.
* If the phone matches a contact row, post `<name>: <body>` on the private channel and store it in the inbox.
* If the phone matches no row, do not post it and do not create a row.
* If this inbound's token differs from the stored address, update the stored address.
* Ignore mail that is a copy of a message this app sent in the last few minutes, matched on contact and exact body, so an outbound echo is not posted back to the mesh as a new reply.
* Ignore voicemail mail and any mail that is not from `@txt.voice.google.com`.

**Bounces.** A text Voice cannot deliver can come back as a bounce from `mailer-daemon` after Gmail already accepted the send. Run a second, separate poll query for mail from `mailer-daemon` whose body mentions `txt.voice.google.com`. Do not post it on the mesh and do not store it in the inbox. Record the time and the contact name (if it can be matched) and show `last bounce` on the status screen and in the `status` reply. If a bounce arrives within 10 minutes of a send to that contact, post `bounced <name>` once on the channel.

**Sign-in expiry.** If the Gmail API returns `invalid_grant` or a 401 that a token refresh does not fix, treat Gmail as signed out: pause polling, set the notification to `Gmail sign-in needed`, and post `gmail signed out` once on the channel. Do not retry sends in a loop against a dead token. Queued outbound items stay queued until the 15-minute window closes.

The inbox holds the latest 30 inbound texts that were posted, on device, across restarts. `inbox` prints them oldest-first, one mesh line each. If the body does not fit in one line, cut it at a word boundary and mark the line with `…`.

## Gmail sign-in

Use the official Gmail API and the Google account picker. Request only:

* `https://www.googleapis.com/auth/gmail.send`
* `https://www.googleapis.com/auth/gmail.readonly`

Use the current Google Identity authorization API for the scopes. Do not use the deprecated `GoogleSignInClient`.

Both scopes are restricted. An OAuth client left in **Testing** status issues refresh tokens that expire after 7 days, so do not use Testing mode.

**Decision: Internal user type.** The Voice number's Google account is a Google Workspace account. Create the Google Cloud project inside that organization, set the OAuth consent screen's user type to **Internal**, and enable the Gmail API. This app is for the operator's own use and will not be published to Google Play. Tokens do not expire on a 7-day clock, and there is no unverified-app warning.

If sign-in is blocked, check the Workspace admin console under Security, API controls, and mark this OAuth client as trusted. If the Voice number is on a regular Google account, Internal is not available and the consent type must be External. In Testing status the grant expires after 7 days, so the operator re-signs in about weekly, and the sign-in-expiry path above handles it. Publishing the client to production without verification should remove that expiry and shows an unverified-app warning once, but Google does not always enable the Publish button for personal-use apps, and this has not been tested here. Only the Workspace (Internal) path has been tested.

The Android OAuth client needs the app's package name (`com.meshcore.voice`) and the SHA-1 of the signing key. The debug key is fine for this app.

The app must still handle token expiry or revocation cleanly, as described under Inbound mail.

Store the OAuth tokens in the Android Keystore-backed store. The channel secret and the contact table, including reply tokens, go in the same encrypted store. Nothing in that store is written into this git repo, into log files, or into a backup that leaves the phone.

The setup screen has a sign-in button, the signed-in email address, and a sign-out button. Signing out stops the bridge.

## Android app behavior

One app. Minimum SDK 26. Target the current stable SDK.

The bridge runs as a foreground service with a persistent notification: `MeshCore Voice` and a one-line state such as `bridge running` or `USB unplugged`. The service starts when the operator turns the bridge on, and it restarts if the phone reboots while the bridge was left on.

Request an exemption from battery optimization the first time the bridge is turned on. USB permission is requested once and remembered for this radio.

On USB disconnect, the notification changes to `USB unplugged` and the service keeps running. On reconnect, it repeats the handshake, checks the preset, reloads the channel, and continues. It does not send queued mesh replies until the channel write succeeds.

Outbound SMS that Gmail has not accepted stay in a queue of at most 20, oldest dropped, reported once as `gave up <name>`, if a new one would exceed 20. (Every item already produced one `failed <name>` when it first failed, so the drop is the final report.) Retry each item with backoff for up to 15 minutes.

The main screen shows:

* USB: connected radio name, or not connected
* Preset: match or the mismatched value
* Channel: configured or not
* Gmail: signed-in address, or signed out
* Bridge: on or off
* Contacts: count
* Last inbound post and last outbound accept, as local times

Editing contacts, the channel secret, the heartbeat, and the text limits is disabled while a form is half-saved. Saving writes the encrypted store, then applies the channel to the radio if the bridge is on.

### Look and feel

* Material 3, with a light theme and a dark theme. The app follows the system setting unless the operator chooses Light or Dark in Settings. The two palettes are defined side by side in the color resources.
* The main screen leads with one status headline in a colored card (green when running, amber when something needs attention, red for a real fault, gray when off) and the main action beneath it. Connections and Activity follow, one row each, with the fields listed under "The main screen shows" below.
* Status is never conveyed by color alone: every indicator sits beside a word. Text and background pairs meet WCAG AA contrast (4.5:1) in both themes. Touch targets are at least 48dp.
* The settings screen groups related fields in cards, shows validation errors on the field that has the problem, and keeps Save visible below the scrolling area. Screens clear the status bar, the navigation bar and the keyboard (Android 15 draws apps edge to edge).
* The System / Light / Dark choice takes effect the moment it is tapped, without waiting for Save. Because Android restarts the screen when the theme changes, unsaved contact edits are held in memory (a ViewModel, never saved state) and the scroll position is kept.
* The app has an adaptive launcher icon (with a themed variant for Android 13 and later) and a notification icon.

### Heartbeat and restart notice

The Known limit below says a dead bridge is silent. Make it audible:

* After a successful channel write on any connect, post `bridge online` once.
* While the bridge is running and the channel is configured, post `bridge ok` every 6 hours. The interval is a setting, and `0` turns the heartbeat off. The default is 6 hours.
* Do not post either line while the preset check is failing or the channel write has not succeeded.

### Clock

The radio's clock is set from the phone clock at connect. The phone is expected to keep network time. The main screen shows the phone's current time next to the radio's reported time. If they differ by more than 2 minutes after the set, show a warning. Do not block the bridge for it.

### Firmware version

The firmware version the app was tested against is recorded in AGENTS.md under `Verified on hardware`, with the date. The app shows the radio's firmware version at connect and in `status`. A different version is a warning on the main screen, not a refusal. A preset mismatch is still a refusal.

### Backups

Set `android:allowBackup="false"` in the manifest, and add `dataExtractionRules` and `fullBackupContent` rules that exclude everything. Nothing from the encrypted store, the inbox, or the queues may leave the phone through Auto Backup or device-to-device transfer.

## Project layout

Kotlin, three Gradle modules. The package is `com.meshcore.voice` everywhere, and the application id is `com.meshcore.voice`, as already set in `app/build.gradle.kts`.

| Module | Type | Holds |
|---|---|---|
| `:core` | Plain Kotlin/JVM library. No Android imports. | Frame codec, companion client, the `Transport` interface, all bridge rules, the `GmailClient` interface, the address parser |
| `:app` | Android application | The Android `Transport`, real Gmail, encrypted store, service, UI, debug hooks |
| `:harness` | JVM command-line tool | A JVM `Transport`, the radio probe, the field-companion simulator |

`:app` and `:harness` both depend on `:core`. Nothing in `:core` may depend on either of them. `:core` and `:harness` use `org.jetbrains.kotlin.jvm` (2.2.10, the version bundled with AGP). `:app` uses the Kotlin support built into Android Gradle Plugin 9, so do not apply `org.jetbrains.kotlin.android` there. Add `usb-serial-for-android` in `:app` only, and `jSerialComm` in `:harness` only.

```
core/src/main/kotlin/com/meshcore/voice/
  frame/          frame codec
  mesh/           Transport interface, companion client, channel slot, send and receive
  bridge/         command parser, dedupe, rate limit, contact table, inbox, queues, Limits.kt
  gmail/          GmailClient interface, address parser
core/src/test/kotlin/com/meshcore/voice/   every unit test in this spec, no phone and no radio
core/src/test/resources/                   recorded radio frames, with secrets removed

app/src/main/java/com/meshcore/voice/
  usb/            AndroidUsbTransport (usb-serial-for-android), reconnect
  gmail/          sign-in, poll, send (real GmailClient)
  store/          encrypted store
  service/        foreground service, boot receiver
  ui/             setup screen and notification
  debug/          debug-build-only hooks (see Testing)

harness/src/main/kotlin/com/meshcore/voice/harness/
  JvmSerialTransport.kt
  Probe.kt        talk to one radio and print what it says
  FieldSim.kt     act as a field companion and run scenarios
```

Inject the clock, the Gmail client, and the mesh transport as interfaces. That is what lets `:core` tests run on the JVM with no device, and lets the same companion client run on the phone and on the Mac.

The `Transport` interface is a byte pipe: `open()`, `close()`, `write(bytes)`, and a callback or flow of received bytes. The frame codec and the companion client sit above it and never see the serial library. A BLE transport could be added later behind the same interface, but BLE needs the BLE companion firmware and is out of scope here.

### Constants

Put these in one file, `core/.../bridge/Limits.kt`, and use no inline copies:

| Constant | Value |
|---|---|
| Mesh line cap (sender, `: `, text) | 160 bytes |
| SMS body cap | 160 GSM-7 characters |
| Gmail poll interval | 20 seconds |
| Outbound queue size | 20 |
| Outbound retry window | 15 minutes |
| Inbox size | 30 |
| `inbox` reply | newest 5 |
| Max mesh lines per reply | 8 |
| Channel dedupe window | 10 minutes |
| Stale command age | 10 minutes |
| Future timestamp skew cap | 24 hours |
| Own-post echo window (mesh) | 5 minutes |
| Outbound echo window (SMS) | 5 minutes |
| SMS rate limit (defaults; configurable) | 10 per contact and 30 total per rolling hour |
| Heartbeat interval | 6 hours, `0` is off |

### Suggested build order

1. Gradle setup: `:core`, `:app`, `:harness`. Confirm `./gradlew :core:test` runs.
2. Frame codec and its tests.
3. Reply-address parser and its tests.
4. Command parser, dedupe, freshness, rate limit, queues, inbox, and their tests. Run them green with `./gradlew :core:test` before touching Android APIs.
5. `Transport` interface, companion client, and `JvmSerialTransport`. Build `Probe` and run it against the field radio on the Mac. Save redacted frames as fixtures.
6. `FieldSim` with two scenarios that need nothing on the phone: it connects, writes the test channel, and sends and receives a message to itself through the repeaters or the second radio.
7. Encrypted store for secrets, contacts, text limits, and processed Gmail ids.
8. `AndroidUsbTransport`, then the companion client on the phone, with the debug hooks and the fake Gmail.
9. Run `FieldSim` against the phone: `help`, `status`, an unknown name, `test` against the fake Gmail.
10. Real Gmail sign-in, poll, send, bounce poll.
11. Foreground service, boot restart, notification.
12. Setup screen.
13. README manual checklist, run once on the real phone and radio.

## Testing without moving cables

The AI must be able to build, install, run, observe, and judge results without the operator touching a cable. The rig has two radios, the phone, and the Mac.

```
Mac ── USB ── radio B "field radio"          (runs :harness FieldSim)
                  ·· LoRa, test channel ··
phone ── OTG hub (with power) ── radio A "bridge radio"   (runs :app)
Mac ── Wi-Fi ── phone                         (adb over Wireless debugging)
```

### Rig requirements

* **Radio A** is flashed with Companion USB and is plugged into the phone through a USB-C hub that passes power through. It stays there.
* **Radio B** is flashed with Companion USB, is plugged into the Mac, and appears as `/dev/cu.usbmodem*`. It stays there. It uses the same preset as radio A and the preset above.
* Keep the two radios at least 2 metres apart, or lower the transmit power, so a close transmitter does not overload the other receiver.
* **Test channel.** Use a throwaway channel and a throwaway 16-byte secret, never the real field channel or its secret. Radio B's node name is `field-sim`. Store the test secret in an untracked file, `harness/harness.local.properties`, and add that path to `.gitignore`.
* **Phone connection.** Wireless debugging, paired once. `adb devices` must show the phone. If the connection drops after a phone reboot or a toggle of Wireless debugging, find the new port with `dns-sd -B _adb-tls-connect._tcp local.` and `dns-sd -L <instance> _adb-tls-connect._tcp local.`, then run `adb connect <ip>:<port>`. If `adb connect` says `No route to host` while `ping` works, run `adb kill-server` and connect again.
* **Java.** Gradle runs on JDK 17. The path is set in the user's `~/.gradle/gradle.properties` as `org.gradle.java.home`, not in this repo.
* **USB permission** for radio A on the phone is granted by one tap the first time ("use by default"). That tap is the only human step in the loop.
* Only one client can open a radio. Never run `FieldSim` or `Probe` against radio A while it is plugged into the phone, and never open radio B from the phone.

### Layers, in the order to use them

1. **Unit tests in `:core`**, with fake clock, fake Gmail, and a fake `Transport`. These run on every change. They are the bulk of the suite.
2. **`Probe` on the Mac against radio B.** Subcommands: `info` (handshake, node name, firmware, radio parameters, preset check), `listen` (print channel messages until stopped), and `send <text>`. This proves the protocol bytes against real firmware with no phone. Frames from these runs become fixtures for the codec and client tests, with the channel secret removed.
3. **`FieldSim` on the Mac against the phone.** It sends commands from radio B on the test channel, reads the bridge's reply lines, and checks them against expected text. It exits non-zero on the first mismatch or a timeout (30 seconds by default). Scenarios:
   * `help` returns the contact names.
   * `status` returns the status line.
   * An unknown name returns `unknown`. `mom` with no body returns `empty`. A 161-character body returns `too long`.
   * `test <name>` returns `sent <name>` with the fake Gmail set to accept, and `failed <name>` with it set to fail.
   * A duplicate flood (the same frame sent twice) produces one send.
   * Injected inbound mail (see debug hooks) appears on the channel as `<name>: <body>`.
   * `inbox` returns the stored texts, oldest first.
4. **Real Gmail and Voice**, semi-automated. The same `test <name>` scenario, with the real Gmail client, using only the contact named in `harness.local.properties` as `testRecipient`. That contact is the operator's own phone. The AI checks `sent` on the channel and the Gmail send in logcat, and the operator confirms the SMS arrived.

**Rule for automated runs:** with the real Gmail client, an automated run may only send to the `testRecipient` contact, and `FieldSim` refuses to send any other contact name in that mode. No automated run texts anyone else.

### Debug hooks

Compile these into debug builds only, guarded by `BuildConfig.DEBUG`. They must not exist in a release build. Each is an `adb shell am broadcast` to the app's `DebugReceiver`.

| Action | Effect |
|---|---|
| `…debug.PROVISION` | Reads `provision.json` from the app's external files directory, applies the test channel, contacts, and text limits to the encrypted store, then deletes the file. The AI pushes the file with `adb push` just before this call. |
| `…debug.BRIDGE` (`on` or `off`) | Starts or stops the bridge without the UI. |
| `…debug.GMAIL_MODE` (`real`, `fake_accept`, `fake_fail`, `fake_invalid_grant`) | Chooses the `GmailClient`. The default for a debug build is `fake_accept`, so nothing can text anyone until the AI or the operator asks for `real`. |
| `…debug.INJECT_MAIL` (`from`, `body`) | Feeds one fake inbound Voice copy through the real inbound pipeline: parse, match the contact, dedupe, post, store. |
| `…debug.DUMP_STATE` | Writes one log line with the status fields, with the contact table counted and not listed. |

`provision.json` holds secrets. It is never committed, and it is deleted after one read. It lives in an untracked directory, `harness/secrets/`, on the Mac, listed in `.gitignore`.

**Starting and driving the debug build** (`scripts/dev-adb.sh`): the shell cannot start the foreground service directly, because the service is not exported, so `start` opens the main screen with an `autostart` extra that only a debug build honors. `scripts/dev-provision.sh` pushes the throwaway test channel and a contact with a *fake* reply address, then calls `PROVISION`. Typical loop: `./gradlew :app:installDebug`, `scripts/dev-provision.sh`, `scripts/dev-adb.sh start`, `scripts/dev-adb.sh state`, then run `fieldsim` on the Mac and read `scripts/dev-adb.sh logs`.

**Android service details that are easy to get wrong.** The foreground service type is `connectedDevice`. Android 14 and later refuse to start that type without a USB permission already held, unless the app declares a normal permission such as `CHANGE_NETWORK_STATE`, so the manifest declares it. `connectedDevice` has no daily time limit on Android 15, unlike `dataSync`. The boot receiver may start it, but it must catch the exception Android throws when a foreground service start is refused (`ForegroundServiceStartNotAllowedException`). Some phones re-send the boot event when an app wakes from the stopped state, and an uncaught refusal crashes the app. The USB device filter (`res/xml/usb_device_filter.xml`) lists the radio's vendor and product id so Android can remember the USB permission. The radio's serial port needs DTR raised, as a PC does, before it talks.

### Logging for the AI

Log with tag `MCV`. Each log line is one event, such as `usb connected`, `preset ok`, `channel written`, `rx cmd sender=field-sim cmd=test`, `gmail send ok contact=mom`, `queue depth=2`, or `post sent mom`. Logs show the contact name and the last four digits of a phone number only. They never show the channel secret, the OAuth token, a reply token, or a full reply address. The AI reads them with `adb logcat -s MCV:*`.

### What stays manual

| Checklist item | Why |
|---|---|
| Wrong frequency refuses to start (1) | The radio must be retuned by hand. |
| Unplug and replug USB (7) | Needs a human, unless a powered USB switch is added later. |
| A real person replies from their phone (5, 6) | A human must send the text. `INJECT_MAIL` covers the code path but not the Voice delivery. |
| Revoking Google access (13) | Done in the Google account settings. |
| Wi-Fi toggle during a send (8) | May be scripted with `adb shell svc wifi disable` and `enable`. Try that first. |

Everything else in the manual checklist should be driven by the AI through `adb` and `FieldSim`, and left to the operator only if a scenario cannot run unattended.

## Tests that must pass before the app is called done

Unit tests, with no device and no network:

* Frame codec: length prefix, both directions, and a truncated frame that waits for the rest.
* Reply-address parser: accepts the proven shape, rejects a missing token, rejects `grandcentral.bounces.google.com`, and extracts the sender's phone from the second number.
* Command parser: `mom need help`, `test mom`, `inbox`, `help`, `status`, empty body, unknown name, reserved name used as a contact, and a body over 160 characters.
* Any sender name is accepted, except the bridge's own node name.
* Own-node echo is ignored.
* Inbound mail for an unknown phone does not post and does not add a row.
* A changed token updates the stored address for that phone.
* An outbound echo of a body just sent is not posted inbound.
* `sent` is not produced when the Gmail send returns an error. `failed` is.
* Inbox keeps 30 and drops the oldest.
* GSM-7 boundary: a 160-character body is accepted, a 161-character body replies `too long`. Characters in the GSM-7 extension table (`{ } [ ] ~ \ ^ € |` and form feed) count as 2, so 80 of them plus nothing else is accepted and 81 is `too long`. A character outside GSM-7 (an emoji, a curly quote) replies `too long`.
* The same channel message delivered twice (same sender, timestamp, and text) sends one SMS.
* A channel message older than 10 minutes is ignored with no reply. A message 5 minutes in the future is acted on. A message 25 hours in the future is ignored.
* Rate limit: the 11th send to one contact in an hour replies `limit` and does not call Gmail. The 31st send in total replies `limit`. After the hour rolls, sends work again. Both limits can be changed while the bridge runs, and the new value applies to the next command.
* Queue: the 21st queued item drops the oldest with exactly one `gave up <name>` for the dropped item. An item that is still failing at 15 minutes produces exactly one `gave up <name>`. A command that fails, is retried several times, and then succeeds produces one `sent <name>` and no earlier `failed` repeat.
* A bounce mail from `mailer-daemon` is not posted to the mesh, is not added to the inbox, and updates `last bounce`. Within 10 minutes of a send to that contact it posts `bounced <name>` once.
* `invalid_grant` from Gmail pauses polling, posts `gmail signed out` once, and makes no further send attempts until sign-in succeeds.
* Logs never contain a reply token or a full reply address. Feed the logger a contact with a known token, run a send and a receive, and assert the token string appears in no log line.
* Mesh posts the app makes (`sent`, `failed`, replies, heartbeat) are ignored when they come back in as channel messages.
* Heartbeat: `bridge online` posts once after a successful channel write, `bridge ok` posts at the interval, nothing posts when the interval is `0` (apart from `bridge online`), and nothing posts while the preset check fails.

Manual checklist, written in the README and executed once on the real phone and radio:

1. Radio is on the preset above. A wrong frequency refuses to start.
2. Field companion on the private channel sends `help` and sees the contact names.
3. A message from the bridge's own node name gets no reply.
4. `test mom` arrives as an SMS from the Voice number, and the channel shows `sent mom`.
5. That person replies. Within one poll the channel shows `mom: ` plus their text.
6. Turn the field companion off, have them reply again, turn it on, send `inbox`, and see the reply.
7. Unplug USB. The notification says so. Plug it back. The next command still works.
8. Airplane-toggle Wi-Fi during a send. The channel shows `failed` or a later `sent`, never a false `sent`.
9. Send one command from a field companion in an area where two repeaters both relay it. Exactly one SMS arrives.
10. Send eleven `test mom` commands in an hour. The eleventh replies `limit`.
11. Reboot the phone with the bridge left on. The service comes back, the channel is rewritten, and `bridge online` posts.
12. Leave the bridge running past one heartbeat interval. `bridge ok` posts.
13. Revoke the app's access in the Google account settings. Within one poll the notification says `Gmail sign-in needed`, the channel shows `gmail signed out` once, and no sends are attempted.
14. Run `adb backup` or inspect the backup rules. Nothing from the app's data is included.
15. Record the radio's firmware version and today's date under `Tested firmware` in the README.

## Known limit

Channel messages are flood-routed and **not acknowledged**. A reply from the bridge can be lost to a collision, to a radio that is itself transmitting, or to a weak link. The operator should treat a missing `sent <name>` as unknown, not as failed. The SMS may still have gone out. The same goes for a command that never reaches the bridge. The heartbeat and `status` command exist so the field can tell whether the bridge is alive.

This bridge runs on one phone at one house. If that phone is off, unplugged from the radio, or without internet, a mesh command does not become a text, and a reply does not reach the mesh. The spec does not add a second path.
