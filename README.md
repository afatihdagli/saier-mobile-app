# SAIER mobile app (concept) — Android

The SAIER mobile app concept as an Android app, built with Capacitor 9.

- `www/index.html` — the app itself (one file, built from the prototype sources).
- `android/` — the Android project.
- `.github/workflows/android.yml` — GitHub builds the APK on every push to `main`. The APK appears on the **Releases** page (`latest-apk`) and as an Actions artifact.

## Install on an Android phone

1. Open the repository's Releases page on the phone and download `SAIER-app-v….apk`.
2. Open the file. Android asks to allow installing from this source (Chrome or Files): allow it once.
3. Install. The next build installs over this one, because every build is signed with the same prototype key.

## What runs live

- **Documents:** the 113 SAIER data sheets from saier.eu; a tap opens the PDF in the phone's browser.
- **My systems → SDDB live:** signs in to `https://sddb.eu/api/<tenant>` with the user's own account. In the app, requests go through Android's own network stack (CapacitorHttp), so the browser's CORS rule does not apply. The password is never stored; the token lives in memory for 58 minutes.
- **My systems → SDDB export file** and **Sample data** work as in the web prototype.
- **Service** is still simulated.

## Build it yourself (optional)

Node 24, JDK 21 and Android Studio (or the Android SDK):

```
npm ci
npx cap sync android
cd android && ./gradlew assembleDebug
```

The APK is then in `android/app/build/outputs/apk/debug/`.

## Signing

`android/app/saier-prototype.keystore` is a prototype key so test builds can update each other. A Play Store release needs SAIER's own release key, kept out of the repository.
