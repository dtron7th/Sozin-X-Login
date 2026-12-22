# Sozin-X Login

A small Android window for logging in to Sozin-X.

1. Tap **Connect to device**. The app finds this device's ID and the button is replaced by a green dot and **Connected**.
2. The ID is turned into a SHA-256 value while the loader runs.
3. At 100%, the SHA-256 fades in as a QR code.

Android 10 and newer block normal apps from reading the IMEI, so the app uses Android's own device ID (`ANDROID_ID`).

**Install:** open `Sozin-X Login.apk` on the tablet.

**Updates are automatic.** The app reads `version.json` from the `main` branch when it opens and every 10 minutes while it is open. If there is a newer version, the QR code hides, the loader shows the download, and the QR code fades back in at 100%. The new version installs when the window closes. The first time, Android asks the user to allow this app to install updates. Android 11 and older show an install prompt each time.

**To publish an update:** raise `versionCode` and `versionName` in `app/AndroidManifest.xml`, run `build.sh`, then push `Sozin-X Login.apk` and `version.json` together. The repo has to be public.

**Build:** run `build.sh` on Ubuntu (the packages it needs are listed at the top).

**Keep the `signing` folder private and backed up.** Updates need the same key, and the device ID changes if the key changes. Git ignores this folder.

QR codes use ZXing (Apache 2.0). The font is Geist (OFL, in `app/assets/fonts`).
