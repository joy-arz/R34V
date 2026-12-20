# R34V

R34V is an independent Android client for adult users of Rule34Video. The interface uses Jetpack Compose, Media3, OkHttp and Jsoup.

## Run the app

Use Android Studio with JDK 21, Android SDK 36 and a device running Android 8.0 or newer. Set ANDROID_HOME or configure the SDK location in Android Studio.

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Choose Rule34Video to browse online or My videos to use a local library. Home and search have separate scrolling feeds. Open a video to select stream quality, read comments or save it. Downloads are kept in app-private storage. Only save media you have permission to keep.

## Accounts and privacy

- Open Account to sign in, create an account, request a password reset or resend a confirmation email. Verification codes must be entered by the user.
- Account saves and device lists are separate. Use Account saves on the player to change online favorites, watch later or playlist membership.
- Sign-in requests go directly to the site. R34V requests a remembered session and stores cookies encrypted with an Android Keystore key in the app's no-backup directory. The app never saves the password.
- Closing R34V keeps the session. The server can expire or revoke it. Sign out removes the local session and attempts to end the server session. Downloads and device lists remain.
- Private viewing pauses device history. A signed-in website can still record activity. Requests for artwork and media use separate clients without the account cookie jar.

## Compatibility

The client reads website markup and server-provided forms. Site changes, account permissions and extra verification may limit individual features. Member-only forms require testing with an authorized account before release. Publishing, account deletion and the moderation workspace are outside this build.

## Tests

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug
./gradlew :app:connectedDebugAndroidTest
```

JVM tests exercise parsing, request construction, error handling, session isolation and download rules. The device test checks encrypted session storage using a separate test file. Tests do not need a live account.

Figtree is distributed under the [SIL Open Font License](app/src/main/assets/OFL.txt).
