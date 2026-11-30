# App Blocker

An Android app that locks other apps behind a PIN or pattern. Built for a
personal phone: if someone gets hold of it unlocked, they still can't open your
messages, banking or email apps, read their notifications, or remove the
blocker.

## Features

**Blocking**
- Pick apps to block from a list, or turn on **Block all** (every app with a
  launcher icon, including ones installed later) without losing your list.
- Opening a blocked app shows a block screen. Unlocking it lasts only for that
  visit: leaving the app or turning the screen off locks it again.
- The system uninstall screen is blocked while anything is blocked, so App
  Blocker can't be removed from the home screen.
- Works alongside banking apps such as Nubank, which refuse to run while an
  app has accessibility enabled: App Blocker doesn't use accessibility.
- Notifications from blocked apps are removed as they arrive, so message
  previews and SMS codes can't be read from the shade or lock screen. Calls,
  alarms and ongoing notifications are never touched.

**Access**
- A PIN (6–12 digits) or pattern (6+ dots) is required on first launch.
  Easy-to-guess PINs (sequences, repeated digits, dates, common picks) are
  rejected.
- Wrong attempts are rate-limited in cycles: every 3rd wrong attempt in a row
  starts a 1-minute wait. The counter survives restarts and clock changes.
  Waits are kept short on purpose: an intruder who keeps trying keeps producing
  photos and locations, while a 6+ digit PIN still takes months to guess.
- One-time **recovery code** (`XXXX-XXXX-XXXX`) to reset a forgotten PIN
  without losing settings.
- **Intruder detection** (optional): every 3 wrong attempts in a row, takes a
  front-camera photo and records the location. Records stay on the device,
  behind the PIN, and are deleted after 30 days. They can be saved to the
  gallery or shared on demand.
- **Telegram alerts** (optional): intruder photos and locations are sent to
  your own Telegram bot. Without internet they're queued and sent as soon as
  it's back, even after the app is closed or the phone restarts.
  You're also told when blocking is turned off, and when App Blocker was
  force-stopped and restarted itself.

**Discretion**
- Launcher icon and name can be disguised as Calculator, Notes or Weather
  (localized).
- The app's screens are hidden from the recent apps preview.
- Quick Settings tile and a long-press on the block screen's lock badge open
  the app (still behind the PIN).

English and Portuguese, following the device language.

## How it works

| Component | Role |
|---|---|
| `AppWatchService` | Foreground service. Every 0.3 s while the screen is on, reads which app is in front (usage access) and shows `BlockActivity` over blocked ones. Never reads screen content. |
| `StartReceiver` | Starts blocking after a reboot and after updates. |
| `BlockActivity` | The block screen, with the PIN/pattern to unlock the app for one visit. |
| `NotificationGuardService` | Notification listener. Dismisses notifications from blocked apps, and notices when blocking is turned off. |
| `BlockPolicy` | Single source of truth for "is this app blocked right now?", shared by `AppWatchService` and `NotificationGuardService`. |
| `BlockingWatch` | Keeps `AppWatchService` running (restarts it after a force-stop) and reports blocking going off or back on. |
| `MainActivity` | Settings screen, lock screen and first-run setup. |
| `Prefs` | Settings, PIN/pattern hash, attempt counter and lockouts. |
| `PinRules` / `RecoveryCode` | Weak-PIN rules and recovery codes (unit-tested). |
| `IntruderCapture` / `IntruderLog` | Intruder photos and locations. |
| `Telegram` / `TelegramAlertWorker` / `TelegramOutbox` | Telegram Bot API client, the queued sender (WorkManager) and pending status messages. |
| `SecretBox` | Encrypts the bot token with an Android Keystore key. |

The only network traffic is to the Telegram Bot API, and only when Telegram
alerts are set up. Without them, nothing leaves the device.

## Requirements

- JDK 17
- Android SDK with platform 35 and build-tools 35
- A device running Android 8.0 (API 26) or newer

On macOS with Homebrew:

```sh
brew install openjdk@17 gradle
brew install --cask android-commandlinetools android-platform-tools
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
sdkmanager --sdk_root=$ANDROID_HOME "platforms;android-35" "build-tools;35.0.0"
echo "sdk.dir=$ANDROID_HOME" > local.properties
```

## Build and install

The `build.sh` script sets up the toolchain paths and runs the right Gradle
tasks:

```sh
./build.sh            # unit tests + debug APK
./build.sh release    # unit tests + lint + signed release APK, verified, with its SHA-256
./build.sh install    # build and install the debug APK on a connected phone
```

Or call Gradle directly:

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug         # build and install on a USB-connected device
./gradlew testDebugUnitTest    # unit tests
./gradlew lintDebug            # Android lint (report in app/build/reports/)
```

The device needs USB debugging on. On Samsung phones, **Auto Blocker** must be
off to install apps and use USB debugging.

### After installing

1. Open App Blocker and create a PIN or pattern, then save the recovery code
   it shows.
2. Grant **usage access** and **display over other apps** (buttons in the app)
   so blocking works. Usage access tells App Blocker which app is in front;
   display over other apps lets it show the block screen.
3. Optional, from the ⋮ menu:
   - *Hide notifications from blocked apps*: grant notification access.
   - *Intruder detection*: grant camera and location.
   - *Telegram alerts*: create a bot with [@BotFather](https://t.me/BotFather)
     (`/newbot`), paste its token, send the bot any message and tap Connect.
     A test message confirms it works. Records from before connecting aren't
     sent.

**Recommended**, so App Blocker itself can't be turned off:
- Block **Settings** (or use *Block all*). From Settings anyone could revoke
  App Blocker's usage access, overlay or notification access.
- On Samsung phones, turn on locking network and security settings while the
  phone is locked (*Lock screen* settings), so airplane mode and mobile data
  can't be switched off from the lock screen.
- Turn off pop-up notifications for messaging apps you block, so previews
  don't flash before they're dismissed.

Intruder detection can turn location on briefly when it's off, which needs a
permission only adb can grant:

```sh
adb shell pm grant com.yamadayoshi.appblocker android.permission.WRITE_SECURE_SETTINGS
```

Re-run it after reinstalling the app. Without it, records just note that
location was off.

### Installing from the APK file (no computer)

The APK can also be copied to the phone and opened from a file manager or
browser. A few things differ from installing with adb:

1. **Allow the install.** Android asks to allow installing apps from that
   source (file manager or browser). On Samsung phones, **Auto Blocker** must
   be off.
2. **Allow restricted settings (Android 13+).** Apps installed this way may not
   be given notification access (and, on some phones, other special
   permissions) until you allow it: *Settings → Apps → App Blocker → ⋮ → Allow
   restricted settings*. On some phones the ⋮ option only appears after trying
   to grant the permission once.
3. **Location can't be turned on automatically.** `WRITE_SECURE_SETTINGS` can
   only be granted through adb. Everything else works without it; intruder
   records just won't have a location while location is off. Either keep
   location on, or grant the permission once without a computer: turn on
   *Wireless debugging* in Developer options and run the `pm grant` command
   above from an on-device adb app (such as LADB).

## Release build

Release APKs are signed with your own key, which never goes into git.

1. Create the key (once). The `.android/` folder is git-ignored:

   ```sh
   mkdir -p .android && chmod 700 .android
   keytool -genkeypair -v -keystore .android/appblocker-release.jks \
     -alias appblocker -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Configure signing from the template (also git-ignored):

   ```sh
   cp keystore.properties.example keystore.properties
   chmod 600 keystore.properties   # then fill in the passwords
   ```

   Alternatively, set `APPBLOCKER_STORE_FILE`, `APPBLOCKER_STORE_PASSWORD`,
   `APPBLOCKER_KEY_ALIAS` and `APPBLOCKER_KEY_PASSWORD`.

3. Build:

   ```sh
   ./gradlew assembleRelease
   shasum -a 256 app/build/outputs/apk/release/app-release.apk
   ```

Without signing settings the release APK is built unsigned
(`app-release-unsigned.apk`), which Android won't install.

**Back up the key and its password outside this machine.** Every update must
be signed with the same key; without it, users have to uninstall (losing their
settings) to install a new version.

A release build can't be installed over a debug build (different signatures):
uninstall the debug build first.

## Limitations

- **Safe mode** disables all third-party apps, App Blocker included. It's an
  Android feature no app can prevent.
- With the phone **locked**, App Blocker isn't reachable at all; use Android's
  Theft Detection Lock and Find My Device / SmartThings Find for theft.
- Heads-up notifications from blocked apps can flash for a split second before
  being dismissed. Turning off pop-up alerts for those apps avoids it.
- Android shows a green dot while the camera takes an intruder photo.
- A blocked app can show for a fraction of a second (about 0.1–0.3 s) before
  the block screen covers it, since Android only lets regular apps check the
  app in front periodically.
- **Force-stopping** App Blocker stops blocking for a moment; it restarts by
  itself within seconds (and tells you on Telegram) as long as notification
  access is on.
- Google Discover (the feed left of the Samsung home screen) isn't blocked:
  it's part of the launcher, not a separate app screen.
- **Location turned off:** intruder detection can only switch it on with a
  permission granted once through adb (any install method; see *After
  installing*). Without it, keep location on or records won't have one.
- **Airplane mode** can't be turned off by an app. Alerts wait in the queue
  until there's internet again.
- **Location** is only read while App Blocker's PIN screen is open (Android
  only allows it while the app is in use). Without internet only GPS works,
  which rarely gets a fix indoors.
- Debug builds let anyone with USB debugging access read the app's data via
  `adb run-as`; release builds don't.

## Project layout

```
app/src/main/java/com/yamadayoshi/appblocker/   Kotlin sources
app/src/main/res/                                Layouts, strings (values/, values-pt/), icons
app/src/test/                                    Unit tests (PIN rules, recovery codes)
keystore.properties.example                      Release signing template
```
