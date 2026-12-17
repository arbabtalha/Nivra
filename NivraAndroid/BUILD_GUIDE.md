# Nivra Android: build guide

## What is included

This archive contains the complete current Android Studio project: app source, Gradle wrapper, dependencies, tests, and implementation/design notes. It does not include an APK. The project is an early prototype; review the limitations in `README.md` before using it with private notes.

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

## Why no APK is supplied

The previous build attempts in the development workspace were terminated by the environment's out-of-memory handler during Android resource processing / Kotlin compilation. The SDK and JDK installed for that attempt were temporary and are no longer present. A later build could not start because that temporary JDK path had disappeared. There is therefore no successful build or test result to claim. Building this project on a machine with Android Studio, SDK Platform 36, JDK 17, and sufficient free memory is the next practical way to obtain an APK.
