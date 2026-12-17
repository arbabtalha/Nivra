# Nivra

The Android prototype is in `NivraAndroid/`. See its README and build guide for setup, limitations, and Google Drive OAuth configuration. It is not yet production-ready; do not rely on it for private or irreplaceable notes.

The Android debug APK workflow builds and tests the app and uploads the APK as a GitHub Actions artifact. Debug builds are for testing, not Play Store release. Google Drive sign-in requires an Android OAuth client configured with `app.nivra.notes` and the SHA-1 fingerprint of the signing certificate used for the APK.
