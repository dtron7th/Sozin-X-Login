# Sozin-X Login

A small Android window for logging in to Sozin-X.

1. Tap **Scan ID**. A small camera window opens.
2. Point it at the PDF417 barcode on the back of the ID. It uses Android's own barcode reader when the device has it, plus zxing-cpp. Two pictures have to give the same 3 values before an ID is accepted.
3. The title fades out, and the DN, DOB and Full Name fade in one by one.
4. The loader runs. For the first half it shows the 3 values; then they fade out and the SHA-256 fades in and is filled in from left to right.
5. At 100%, the SHA-256 fades out and the QR code made from it fades in, followed by "Tap the QR code to login".
6. Tapping the QR code closes the app and opens `https://sozin-x.com/#login=<SHA-256>`, where the website finishes the login.

The 3 values are joined as `DN|DOB|Full Name` before hashing, for example `12345678|07/04/1990|Jordan Lee Sample`. The ID is read on the device. The 3 values are not saved or sent anywhere; only the SHA-256 goes to the website.

**Install:** open `Sozin-X Login.apk` on the tablet.

**Updates are automatic.** The app reads `version.json` from the `main` branch when it opens and every 10 minutes while it is open. If there is a newer version, the QR code hides, the loader shows the download, and the QR code fades back in at 100%. The new version installs when the window closes. The first time, Android asks the user to allow this app to install updates. Android 11 and older show an install prompt each time.

**To publish an update:** raise `versionCode` and `versionName` in `app/AndroidManifest.xml`, run `build.sh`, then push `Sozin-X Login.apk` and `version.json` together. The repo has to be public.

**Build:** run `build.sh` on Ubuntu (the packages it needs are listed at the top).

**Keep the `signing` folder private and backed up.** Updates need the same key. Git ignores this folder.

QR codes use ZXing and the ID scanner uses zxing-cpp (both Apache 2.0). The font is Geist (OFL, in `app/assets/fonts`).

## Accounts

`server` holds the account server for sozin-x.com. It runs on Neon Functions, next to the Sozin-X Neon database.

- **Set up or update it:** double-click `Set Up Accounts.bat`, then push the DaryleCoin folder. It is safe to run again.
- **What is saved:** user name, male/female, country, profile picture, and a scrambled version of the login code. The DN, DOB and full name are never sent to the server.
- **Counts on the website:** all accounts, and how many are online. Someone is online while they are logged in and have the page showing; they drop off about 2 to 3 minutes after leaving.
- **Back up `server/private/login-secret.txt`** somewhere safe. Neon needs it to match people to their accounts. Git ignores it.
- **After changing `server/src/index.js`:** run `npm install` and `npm run build` in `server`, then run the setup again.
