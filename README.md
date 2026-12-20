# R34V

R34V is an independent Android client for adult users of Rule34Video. The interface uses Jetpack Compose, Media3, OkHttp and Jsoup.

## Run the app

Use Android Studio with JDK 21, Android SDK 36 and a device running Android 8.0 or newer. Set ANDROID_HOME or configure the SDK location in Android Studio.

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Choose Rule34Video to browse online or My videos to use a local library. Home and search have separate scrolling feeds. Open a video to select stream quality, read comments or save it. Downloads use app-private storage by default. Settings → Storage & network lets you choose a folder and a limit of 10, 25 or 50 GB or No Limit. External files can be visible outside R34V. Removing the download also deletes its exported copy. Only save media you have permission to keep.

## Accounts and privacy

- Open Account to sign in, create an account, request a password reset or resend a confirmation email. Verification codes must be entered by the user.
- Account saves and device lists are separate. Use Account saves on the player to change online favorites, watch later or playlist membership.
- Sign-in requests go directly to the site. R34V requests a remembered session and stores cookies encrypted with an Android Keystore key in the app's no-backup directory. The app never saves the password.
- Closing R34V keeps the session. The server can expire or revoke it. Sign out removes the local session and attempts to end the server session. Downloads and device lists remain.
- Private viewing pauses device history. A signed-in website can still record activity. Requests for artwork and media use separate clients without the account cookie jar.

## Compatibility

The client reads website markup and server-provided forms. Site changes, account permissions and extra verification may limit individual features. The account, publishing and review tools are experimental. Some controls appear only when a compatible form or role is available. An upload needs an accessible local file with a known length and a first-party upload endpoint. Stay on the form during the upload. Replies use mentions when the server has no thread field. Activity refreshes on demand.

## Playback and discovery

- Search supports suggestions, included and excluded tags, categories and artists, duration, date and quality filters. Lists load more results as you scroll.
- Tap the video to show compact controls. Double-tap the left or right side to seek five seconds. Choose a preferred resolution in Storage & network.
- Select videos from a feed or list for a batch download. Signed download links can be renewed from the original video page when the transfer is still authorized. The app needs room to stage a file even with No Limit selected.

## Connection and updates

Use Settings → Connection → Test connection to check DNS, the homepage and sign-in form without sending login credentials. Encrypted DNS is optional. When enabled, site and media host lookups go to Cloudflare. Site restrictions still apply.

Settings → Updates reads the latest stable release from joy-arz/R34V on GitHub. Daily checks are optional. Installation needs user approval. The app checks the APK size, SHA-256 digest, package, version and signing certificate before opening the Android installer. Install the signed release to receive future production updates.

## Temporary diagnostics

Reporting is off by default. The repository owner can connect in Settings → Diagnostics using a short-lived fine-grained GitHub token limited to Issues read and write for the private joy-arz/R34V-diagnostics repository. Never put a token in the source, an issue or a message. The token stays in memory. The app checks that the destination is private before each batch.

A session sends Android and app versions, event categories, HTTP status codes and error classes. It excludes free-form logs, content, search terms, identifiers, cookies and passwords. Sending pauses during private sessions. Disconnect to clear pending events. Sessions expire after 30 minutes or on process exit. Uploaded reports remain in private issues until the owner deletes them.

## Tests

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug
./gradlew :app:connectedDebugAndroidTest
```

JVM tests exercise parsing, request construction, error handling, session isolation and download rules. The device test checks encrypted session storage using a separate test file. Tests do not need a live account. Pass the instrumentation argument live=true for public read checks. The optional samples=true player test requires an emulator with onboarding complete.

Figtree is distributed under the [SIL Open Font License](app/src/main/assets/OFL.txt).
