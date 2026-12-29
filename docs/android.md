# Android app

`apps/android` is Sprout as an Android app, for Android 8 and newer. It shows your server's own web app, so it always has the features of the server and only changes when the shell around it does. What it adds:

- **Notifications.** Every 15 minutes or so, which is the shortest that Android allows, it looks for news in the inbox of the workspace that is open and shows it, also while the app is closed. The next look removes the notifications of what was read in Sprout meanwhile.
- **An icon and a full screen**, attachments from the phone, and downloads.
- **Updates of itself**, for builds that say where to look for them.

It needs nothing from Google Play. The app itself only talks to your server and, if its build has one, to the address with its updates. There is no push service in between, which is why news can take a few minutes.

## Using it

On the first start, enter the address of your server. If it is only reachable at home or through a VPN, the phone has to be connected to that. It has to have `https`: the app opens plain `http` too, with a warning, but [signing in](../README.md#deployment) only works there with the [development setup](development.md). Certificates have to be valid for the phone: the app has no way around an invalid one.

To change the server later, hold the app's icon and choose **Settings**.

Sign in as in a browser, also with single sign-on. As there, a sign-in lasts 30 days, and the app says when it is over.

## Building it

You need Java 21 and the Android SDK with platform 36. Its path goes into `ANDROID_HOME`.

```sh
cd apps/android
./gradlew installDebug     # builds it and installs it on a connected phone or emulator
./gradlew lintDebug testDebugUnitTest assembleRelease    # what CI checks
```

The emulator reaches your computer as `10.0.2.2`, so with the [development setup](development.md) the server's address is `http://10.0.2.2:5173`.

`assembleRelease` makes `app/build/outputs/apk/release/app-release-unsigned.apk`, which has to be signed before a phone takes it:

```sh
keytool -genkeypair -keystore sprout.p12 -storetype PKCS12 -alias sprout -keyalg RSA -keysize 4096 -validity 18250   # once
$ANDROID_HOME/build-tools/36.0.0/apksigner sign --ks sprout.p12 --out sprout.apk app/build/outputs/apk/release/app-release-unsigned.apk
```

Keep the key. Android only installs an update that is signed with the same one.

| Option | What it sets | Default |
|---|---|---|
| `-PversionCode=12` | The version that Android compares. Every release needs a higher one | `1` |
| `-PversionName=0.3.0` | The version that people see | `0.1.0` |
| `-PapplicationId=com.example.sprout` | The app's identity. With your own, it can be installed next to someone else's build | `me.zephrynis.sprout` |
| `-PupdateUrl=https://…/sprout.json` | Where it looks for newer versions | none, and it never looks |

## Publishing updates

With an `updateUrl`, the app looks there every six hours and shortly after it is opened. The file describes the newest version:

```json
{ "versionCode": 12, "versionName": "0.3.0", "apk": "sprout-0.3.0.apk", "sha256": "…", "size": 412345 }
```

`apk` is relative to the file and has to be on the same server. Put the app there first, and the file last.

The app downloads a newer version, checks its size, its hash and that it is the same app with the same signer, and hands it to Android. The first time, people have to allow Sprout to install apps. From Android 12 on, later updates install without a question, while the app is not on the screen. Before that, a notification asks for a tap.

From 2027 on, Google wants the maker of an app to be [registered](https://developer.android.com/developer-verification), also for apps from outside its store. This applies to whoever signs the build.

## How it is made

Kotlin, without any libraries, in one small module. `MainActivity` holds the web view and decides which addresses stay in the app, `SetupActivity` asks for the server, `InboxJob` looks for news with the web view's session, and `UpdateJob` keeps the app up to date.
