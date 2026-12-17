# Nivra Android: build guide

## What is included

This archive contains the complete current Android Studio project: app source, Gradle wrapper, dependencies, tests, and implementation/design notes. The source archive does not include an APK; successful GitHub Actions runs provide a debug APK artifact. The project is an early prototype; review the limitations in `README.md` before using it with private notes.

## Build with Android Studio

1. Install a current Android Studio release with Android SDK Platform 36 and Build Tools 36.0.0 (or a compatible newer SDK).
2. Open the extracted `NivraAndroid` folder as a project. Let Gradle sync and download the declared dependencies.
3. Use JDK 17 for Gradle (Android Studio: **Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK**).
4. In Android Studio's Terminal, run:

   ```sh
   ./gradlew testDebugUnitTest assembleDebug
   ```

   On Windows PowerShell, run `./gradlew.bat testDebugUnitTest assembleDebug`.

5. If successful, the debug APK will be at `app/build/outputs/apk/debug/app-debug.apk`; unit-test reports are under `app/build/reports/tests/testDebugUnitTest/`.
6. Install the APK on a test device and exercise first-use passphrase setup, offline edits, Drive sign-in/upload, and restore on a second test device. Do not rely on it for real data until all those checks pass.

## Google Drive setup needed for a live test

The app uses Google Sign-In authorization for the Drive `appDataFolder` scope. Configure a Google Cloud project, enable Google Drive API, configure the OAuth consent screen and Android OAuth client for application ID `app.nivra.notes`, and register the SHA-1 certificate fingerprint of the signing key used to install the app. A debug key and a release key have different fingerprints. Test with a dedicated account and non-sensitive notes. The connector or a file in Drive is not a substitute for configuring Android OAuth inside the app.

## GitHub Actions debug APK

Open a successful **Android debug APK** run in GitHub Actions and download the `Nivra-debug-apk` artifact. Extract the ZIP to get `app-debug.apk`. This build is for testing and requires Android 8.0 or later. The workflow generates its own debug signing key on each runner, so future builds may not update an installed build and each key needs its own OAuth fingerprint. Uninstalling an old build can delete local-only notes; back up or test only with disposable data. A stable release requires a securely managed signing key and additional testing.
