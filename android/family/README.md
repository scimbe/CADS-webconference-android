# Familienruf

The web client of CADS-webconference-demo in an Android app for the family: it keeps the login, rings with the phone's
ringtone, and rings and shows a full-screen call even while it is closed or the device is locked.

    ./gradlew --configure-on-demand :family:testDebugUnitTest :family:assembleDebug

Needs JDK 17 or newer and SDK platform 34, no NDK. For ringing while closed, put the Firebase project's
`google-services.json` (package `org.bunsenbrenner.webconference.family`) next to this file before building. It is not in
git. The bridge needs the matching service account, see "Ringing in the Android family app" in that repository's README.

Android only starts a force-stopped app again when somebody opens it, and after a reboot only once the device has been
unlocked. Until then calls do not ring.

## Releases and updates

`./release.sh <folder>` runs the tests, builds the signed app and writes it with its `latest.json` into the folder the web
server offers as `/app/`. The app looks there when it is opened (at most every 15 minutes), on "Check for updates" in the
menu, and every six hours over Wi-Fi (`UpdateJob`, never asks). It checks the SHA-256 and lets
Android install it, never during a call; Android refuses anything not signed with the same key. Raise `versionCode` for every release.

The key is in `~/.config/familienruf/` (`familienruf-release.p12`, `signing.properties`), not in git. Back it up: without
it nobody can be updated any more, everybody would have to uninstall and sign in again.

The first update asks for permission to install. A tablet that must never ask gets the first version with
`adb install -i org.bunsenbrenner.webconference.family <apk>` (Android 12 or newer).
If Android wants a yes in kids' mode all the same, the app reports it and asks as soon as a grown-up leaves kids' mode with the PIN.

## Kids' mode with the tablet's own home page

Kids' mode is switched on in the web client. Only then another app, such as Home Assistant, can use (`KidTablet.kt`):

| Direction | Intent | Extras |
| --- | --- | --- |
| start a call | activity action `org.bunsenbrenner.webconference.family.CALL` | `contact`: the start code shown in the contact's menu |
| open the mirror | activity action `org.bunsenbrenner.webconference.family.MIRROR` | |
| send a picture or video | activity action `android.intent.action.SEND`, type `image/*` or `video/*` | `EXTRA_STREAM`: a `content://` address, with `FLAG_GRANT_READ_URI_PERMISSION`; one item, up to 60 MB. Also outside kids' mode |
| state, to `io.homeassistant.companion.android` | broadcast `org.bunsenbrenner.webconference.family.STATE` | `state`: `calling`, `ringing`, `in_call`, `mirror`, `idle`; with `idle` maybe `result`: `unanswered`, or `missed` for a call nobody took (up to about 70 s after it rang, also if the state was `idle` already) |

The state is also sent once when the app's process starts, and every minute while it is not `idle`.

In kids' mode calls always ring aloud (`KidRing.kt`): with a tone of the app's own, as an alarm, so a muted ringer does not
matter, and at full alarm volume, which is put back afterwards; 40 % with headphones on. Only Android's "total silence"
and a call channel somebody switched off keep it quiet.

Afterwards the app goes to the background again, also when the child opened it by its icon. The list of people has a
🏠 button for leaving without a call. Over another app Android shows an incoming call only as a small
notification, unless the app may appear on top. Low-memory devices offer no setting for that, only
`adb shell appops set org.bunsenbrenner.webconference.family SYSTEM_ALERT_WINDOW allow`.

Links to other websites do nothing in kids' mode. Signing in still opens the browser, after a question for grown-ups.

## Error reports

After a crash, a frozen app or page, or a call during which the app went away, the app sends technical details to the
bridge by itself (`Reports.kt`; the web client's part is `reports.js` there). Never what was said, written or shown;
addresses and keys are masked. What cannot be sent waits for the next start, ten reports at most.
