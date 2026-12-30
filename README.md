# R34V

R34V is an independent Android client for adult users of Rule34Video. The interface uses Jetpack Compose, Media3, OkHttp and Jsoup.

## Run the app

Use Android Studio with JDK 21, Android SDK 36 and a device running Android 8.0 or newer. Set ANDROID_HOME or configure the SDK location in Android Studio.

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Choose Rule34Video to browse online or My videos to use a local library. Home, Explore and Search have independent scrolling feeds. Open a video to select stream quality, read comments or save it. Downloads use app-private storage by default. Settings → Storage & network lets you choose a folder and a limit of 10, 25 or 50 GB or No Limit. External files can be visible outside R34V. Removing the download also deletes its exported copy. Only save media you have permission to keep.

## Shortcuts

- Tap a credited artist or uploader on a video card to browse their work. Use Search to go straight to artists, uploaders, tags or categories. Change video type beside the sort control.
- In the player, use the action row for comments, download and share. Once playback has started, Share offers a link from the beginning or the current time. The receiving player must support timestamp links.
- When signed in, use the heart or clock to change website favorites or Watch later. Open account playlists from the same row or under More on smaller screens. More also has bookmarks, the queue, playback settings and hide or report actions.
- On supported website lists, use Play all, Shuffle or Queue directly. Copy to device saves links without downloading media. Keep the list open while copying additional pages. Muted items are excluded.

## Following

- Tap Follow beside a credit, or Follow on device on an artist, uploader or tag page. Device follows load videos from the live site and stay on this device. The website action appears separately on supported profiles and public playlists when signed in.
- Following → All combines device follows and website subscriptions. A video appears once with its matching sources. Loaded videos with a publication date are sorted newest first. Relative dates are approximate and undated entries follow. Use the filter to narrow the list to a group or individual source. Refresh to pick up changes from other devices. Failed sources can be retried separately.
- Mark read and Unread only use local marks. Clear them from Manage. Clearing watch history leaves these marks intact. These marks are independent of the website and are hidden in private sessions.
- Saved matches uses the local library. Older name-only follows stay here because the same name can belong to multiple artists, uploaders or tags. Visit the matching page and use Link old follow, or create a device follow and remove the old name in Manage.
- The release build excludes sample videos. They are available in debug builds for offline testing.

## Accounts and privacy

- Open Account to sign in, create an account, request a password reset or resend a confirmation email. Verification codes must be entered by the user.
- Account saves and device lists are separate. The app checks the site after changing a save. When the website session expires, sign back in and review the current state before retrying a change.
- Sign-in requests go directly to the site. R34V requests a remembered session and stores cookies encrypted with an Android Keystore key in the app's no-backup directory. The app never saves the password.
- Closing R34V keeps the session. The server can expire or revoke it. Sign out removes the local session and attempts to end the server session. Downloads and device lists remain.
- Private sessions pause local history and hide account pages. Browsing uses guest requests. The website and network may still observe activity. Explicit saves, device follows and downloads persist. Requests for artwork and media use separate clients without the account cookie jar.
- Settings → Privacy & safety → Require unlock uses the Android screen lock when you reopen or unhide the app. Signing out is separate.

## Compatibility

The client reads website markup and server-provided forms. Site changes, account permissions and extra verification may limit individual features. The account, publishing and review tools are experimental. Some controls appear only when a compatible form or role is available. An upload needs an accessible local file with a known length and a first-party upload endpoint. Stay on the form during the upload. Replies use mentions when the server has no thread field. Sorting applies to loaded comments. Hiding a comment is local. Delete and report require compatible site controls. Activity refreshes on demand.

## Playback and discovery

- Explore starts with the most viewed videos this week. Switch to today, this month, all time, newest, top rated or random. Open the artist, tag, category, character, playlist or community directories from the top row. My videos in Explore is a separate local view.
- Live video cards load credits from the site’s public video preview as you browse. Open the actions menu or player to see all artists and the uploader. Tap a name to open that profile. A missing artist is shown as unlisted when the site supplies no credit. Credits for saved videos are kept on the device when available. Older entries can refresh as you browse.

- Saved website searches keep the query, filters and sort order on this device. Open Saved searches to rename, rerun or delete them. Search supports suggestions, included and excluded tags, categories and artists, duration, date and quality filters. Lists load more results as you scroll.
- Related videos come from the current watch page. Open a tag in Details to see its entry and browse its live videos. Tap the video to show compact controls. Double-tap the left or right side to seek five seconds. Choose a preferred resolution in Storage & network.
- Select videos from a feed or list for a batch download. Signed download links can be renewed from the original video page when the transfer is still authorized. The app needs room to stage a file even with No Limit selected.
- Starting in 0.5.5, unfinished account downloads require the account that queued them. Remove and re-add any unfinished signed-in transfers from earlier versions, which have no stored owner. Completed downloads and guest transfers are unaffected.

## Connection and updates

Use Settings → Connection → Test connection to check DNS, the homepage and sign-in form without sending login credentials. Encrypted DNS is optional. Choose Cloudflare or Google to enable encrypted lookups for the site and its media hosts. The default uses Android’s resolver. Site restrictions still apply.

Settings → Updates reads the latest stable release from joy-arz/R34V on GitHub. Daily checks are optional. Installation needs user approval. The app checks the APK size, SHA-256 digest, package, version and signing certificate before opening the Android installer. Install the signed release to receive future production updates.

### Mobile data

R34V uses native OkHttp networking. The client negotiates HTTP/2 or HTTP/1.1, follows the configured resolver’s address order and can try both address families without waiting for the first route to time out. A failed site read can get one additional attempt with a fresh connection. Selected protocol failures use HTTP/1.1 on that attempt. Form submissions stay single-attempt.

If only mobile data fails, run the connection test once on mobile data and once on Wi-Fi. Each result identifies the transport, stage and failure type. For example, `stage=TLS` with `reset` means the socket was reset during the secure handshake. The report cannot identify which party reset it. A successful sign-in test checks the public form only.

### Video artwork

Site listings use the poster selected by the website, including its lazy-loaded images. Saved items retain eligible poster links. Opening a video can fill in a missing poster from its video page. New site downloads try to keep a small copy of the poster in private storage. The app can still display a local frame when no poster is available. Blur artwork applies to these images as well.

## Temporary diagnostics

Reporting is off by default. The repository owner can connect in Settings → Diagnostics using a short-lived fine-grained GitHub token limited to Issues read and write for the private joy-arz/R34V-diagnostics repository. Never put a token in the source, an issue or a message. The token stays in memory. The app checks that the destination is private before each batch.

A session sends app and Android versions, request categories and methods, network type, DNS mode, IP family, protocol, connection stage, elapsed time, retries, HTTP status codes and error classes. It never sends IP addresses or network names. It excludes free-form logs, content, search terms, identifiers, cookies and passwords. Sending pauses during private sessions. Reports are batched about once a minute. Choose Send now in Diagnostics to request an earlier upload. Disconnect to clear pending events. Sessions expire after 30 minutes or on process exit. Uploaded reports remain in private issues until the owner deletes them.

## Tests

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug
./gradlew :app:connectedDebugAndroidTest
```

JVM tests exercise parsing, request construction, error handling, session isolation and download rules. The device test checks encrypted session storage using a separate test file. Tests do not need a live account. Pass the instrumentation argument live=true for public read checks. The optional samples=true player test requires an emulator with onboarding complete.

Figtree is distributed under the [SIL Open Font License](app/src/main/assets/OFL.txt).
