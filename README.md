# meshcore-voice

An Android app that lets a [MeshCore](https://meshcore.co.uk) radio send short text messages to a few named people, and brings their replies back onto the same private channel.

```
field radio ── private MeshCore channel ──▶ radio on the phone (USB) ──▶ this app ──▶ Gmail ──▶ Google Voice ──▶ SMS
field radio ◀── private MeshCore channel ◀── radio on the phone (USB) ◀── this app ◀── Gmail ◀── Google Voice ◀── their reply
```

Someone in the field types `mom need help at the gate` on the mesh. A phone at home, plugged into a radio, texts `need help at the gate` to Mom from your Google Voice number. When Mom replies, the channel shows `mom: on my way`.

It is an emergency bridge for a fixed list of people, not a general SMS gateway. A name that is not in the contact table is never texted, and a phone number typed on the mesh is never texted.

> This is a personal-use project, shared as is. It is not published on Google Play and is not affiliated with MeshCore or Google. Google Voice may restrict numbers that send texts in bursts, so read [Limits](#limits-and-things-to-know) before relying on it.

## The hardware

<p align="center">
  <img src="docs/hardware.jpg" width="440" alt="A MeshCore radio with an antenna, connected by a USB-C cable to an Android phone that shows the app's status screen with the bridge running.">
</p>

<sub>A MeshCore radio plugged straight into the phone that runs the bridge. Private details on the phone screen are blacked out.</sub>

## Screenshots

<p align="center">
  <img src="docs/screenshots/main-light.png" width="230" alt="Main screen in the light theme. A green card says the bridge is running. Below it are the radio, radio settings, channel, Gmail and contacts, each with a status dot and a label.">
  <img src="docs/screenshots/main-dark.png" width="230" alt="The same main screen in the dark theme.">
  <img src="docs/screenshots/settings-light.png" width="230" alt="Settings in the light theme: channel name and secret, and the text limits and heartbeat, with a Save button pinned at the bottom.">
  <img src="docs/screenshots/settings-dark.png" width="230" alt="Settings in the dark theme: the contact list, the Add contact button, and the System, Light and Dark choice.">
</p>

<sub>Taken from the demo build, which uses made-up data and a simulated radio.</sub>

## What you need

- An Android phone (8.0 or newer) with USB host support, left plugged into power and Wi-Fi.
- A MeshCore radio flashed with the **Companion USB** firmware. The BLE companion, repeater and room-server builds do not work, because they are different builds. Tested with Heltec T114 radios on firmware v1.19.0.
- A USB cable that carries data. If the phone shows no sign of the radio, try another cable.
- A Google Voice number, with **Forward messages to email** turned on in Voice settings. The bridge reads and sends texts through that Gmail account. Sending and receiving both depend on this setting.
- A Google account for the Gmail API. Using an organization (Workspace) account lets you use the **Internal** OAuth type described below.
- JDK 17 and the Android SDK, to build it yourself.

## Setup

### 1. Google Cloud OAuth client

The app signs in with Google and asks for two Gmail permissions: `gmail.send` and `gmail.readonly`. Nothing else.

1. In the [Google Cloud console](https://console.cloud.google.com), create a project inside your organization and enable the **Gmail API**.
2. Configure the OAuth consent screen and add the two scopes above. With a Workspace organization, choose user type **Internal**. It avoids both the "unverified app" warning and the 7-day expiry that **Testing** mode has. With a regular Google account, choose **External** and add yourself as a test user. In **Testing** mode Google expires the grant after 7 days, so you tap **Sign in with Google** again about once a week. Until you do, the bridge posts `gmail signed out` on the channel. You can try publishing the app to production without verification, which should remove the expiry and show an "unverified app" warning once, but Google does not always allow it for personal-use apps.
3. Create an **OAuth client ID** of type **Android**, with package name `com.meshcore.voice` and the SHA-1 of the key you sign the app with. For the debug key, build once (`./gradlew :app:assembleDebug`) and then run:

   ```bash
   keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android | grep SHA1
   ```

   The release build is signed with the debug key so it matches this client. Use your own keystore for anything you distribute, and register its SHA-1 as well.

If sign-in is blocked, check the admin console under Security, API controls, and mark the client as trusted.

### 2. Build and install

```bash
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Gradle needs JDK 17. If your default `java` is newer, set `org.gradle.java.home` in `~/.gradle/gradle.properties`.

The radio settings the bridge insists on are in `core/src/main/kotlin/com/meshcore/voice/mesh/Preset.kt` (910.525 MHz, 62.5 kHz bandwidth, SF7, CR5). **Change them to match your mesh** before building. The app never retunes a radio. If the radio is on a different preset, the bridge refuses to start and says what is wrong.

### 3. Configure the app

1. Plug the radio into the phone. If Android asks, allow USB access and choose "Use by default".
2. Open the app and tap **Sign in with Google**.
3. Open **Settings**:
   - **Channel name and secret.** The secret is 32 hex characters, for example from `openssl rand -hex 16`. Put the same private channel on every field radio. Use a channel dedicated to the bridge.
   - **Contacts.** Have each person text your Voice number once from their phone. Then tap **Add contact → Choose from recent texts** and pick them. The app copies their reply address from that email, so you never handle it. Names are lowercase letters, digits and hyphens, and `help`, `status`, `inbox` and `test` are reserved.
   - **Text limits and heartbeat.** See below.
   - **Appearance.** Follows your phone's light or dark setting, or choose one.
4. Tap **Turn bridge on**, and accept the battery-optimization prompt so Android doesn't stop it.

After the phone restarts, unlock it once so the bridge can start. Its settings are encrypted and unreadable before the first unlock.

## Using it from the field

Type these on the private channel:

| You send | What happens | Reply on the channel |
|---|---|---|
| `mom need help at the gate` | Texts `need help at the gate` to the contact `mom` | `sent mom` once Gmail accepts it |
| `test mom` | Texts `mesh test` to `mom` | `sent mom` |
| `inbox` | Lists the newest stored replies, oldest first | `mom: on my way`, one per line |
| `status` | USB, channel, Gmail, last poll, last bounce, queue, firmware, contacts | one short line |
| `help` | Lists the commands and contact names | one short line |

Replies from people arrive as `name: text`. Other replies:

| Reply | Meaning |
|---|---|
| `unknown` | The first word is not a command or a contact |
| `empty` | A contact name with no message |
| `too long` | Over 160 characters, or a character SMS can't carry in one part (emoji, curly quotes) |
| `failed mom` | Gmail did not accept it. The bridge keeps retrying quietly for 15 minutes |
| `gave up mom` | It never went through |
| `limit` | Over the hourly text limit |
| `bridge online` / `bridge ok` | Announced on connect, and every 6 hours by default (a heartbeat) |

## Limits and things to know

- **No acknowledgements.** MeshCore channel messages are not acknowledged. A reply can be lost to a collision or a weak link, so a missing `sent` means "unknown", not "failed".
- **160-byte lines.** The radio silently cuts a channel line at 160 bytes, counting the sender name. If a line reaches that length the bridge refuses it with `too long`, rather than text half a message.
- **Text limits.** Per contact and in total, per rolling hour. They default to 10 and 30 and you can change them in Settings. Google publishes no daily cap for Voice texts, but it blocks bursts, repeated identical messages, and links, and can suspend a number that looks like spam. Gmail also limits how many messages an account may send each day (about 2,000 on Workspace).
- **Anyone with the channel secret can send commands.** There is no list of allowed senders: node names are typed in by whoever owns a radio and can't be verified. The secret is the only lock. If it leaks, change it on every radio and in the app. The bridge answers `unknown` to ordinary chat, so don't share the channel with conversation.
- **One phone, one house.** If the phone is off, offline, or unplugged from the radio, nothing is sent and no replies come back.
- Only one program can use the radio at a time.

## Privacy and security

- Settings, the channel secret, contacts (with their reply tokens), and the message inbox are stored in one file, encrypted with a key held in the Android Keystore.
- Android backups and device-to-device transfer are turned off for the app.
- Logs show contact names and the last four digits of a phone number. They never show the secret, tokens, or reply addresses.
- A reply address contains a secret token. Treat it like a password.

## Development

- [`AGENTS.md`](AGENTS.md) is the working guide for developers and AI assistants: layout, commands, the test rig, and the pitfalls found on real hardware.
- [`SPEC.md`](SPEC.md) is the full specification, including the radio protocol details and the test plan.
- `./gradlew :core:test :harness:test :app:testDebugUnitTest` runs every unit test with no phone and no radio.

## License

[MIT](LICENSE)
