# Familienruf

The web client of CADS-webconference-demo in an Android app for the family: it keeps the login, rings with the phone's
ringtone, and rings and shows a full-screen call even while it is closed or the device is locked.

    ./gradlew --configure-on-demand :family:testDebugUnitTest :family:assembleDebug

Needs JDK 17 or newer and SDK platform 34, no NDK. For ringing while closed, put the Firebase project's
`google-services.json` (package `org.bunsenbrenner.webconference.family`) next to this file before building. It is not in
git. The bridge needs the matching service account, see "Ringing in the Android family app" in that repository's README.

Android only starts a force-stopped app again when somebody opens it, and after a reboot only once the device has been
unlocked. Until then calls do not ring.
