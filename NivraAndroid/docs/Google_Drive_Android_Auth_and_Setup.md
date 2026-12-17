# Nivra — Google Drive Android Authorization and Setup

**Status:** Integration checklist, not implemented. No OAuth client, Cloud project, Drive token or upload code has been created.  
**Purpose:** Enable direct Android-to-Google-Drive access for the user's app-owned `appDataFolder`, with the narrowest practical scope and no custom Nivra content backend.

## 1. Recommended client-side flow

1. In first-run/Settings, user can choose **Use on this device** or **Connect Google Drive**. Do not force sign-in just to create notes.
2. If profile name/email display is desired, use Android Credential Manager Sign in with Google; this is authentication and is distinct from Drive authorization.
3. Request Drive data access only when the user taps Connect/Enable sync. Use Google Identity Services `AuthorizationClient` and the `drive.appdata` / `DriveScopes.DRIVE_APPDATA` scope. Avoid broad `drive`, `drive.file`, or full Drive access if appDataFolder meets requirements.
4. On returned authorization, keep short-lived access tokens in memory where practical. Use Google's supported authorization client again for a new access token when needed; do not build a custom refresh-token vault on the device and never send tokens to Nivra servers.
5. Use Drive API v3 REST from the Android client with the access token in the HTTPS Authorization header. Avoid logging headers, response bodies with user data, OAuth result objects or note content.
6. Upload/download only Nivra's versioned encrypted random-name protocol objects under the appDataFolder. No raw note payload is ever passed to Drive.
7. Revoke/reset authorization when user chooses disconnect; stop background sync and preserve the encrypted local working set. Do not delete local notes or remote Drive objects merely because the user signs out.

Credential Manager handles user authentication; `AuthorizationClient` grants Google API scopes. Do not conflate ID tokens, OAuth access tokens and the Nivra content-encryption key.

## 2. Google Cloud Console steps (required before real auth tests)

1. Create a dedicated Google Cloud project for Nivra development; enable Google Drive API.
2. Configure OAuth consent screen/app branding and user type/test users; use accurate product name and privacy policy later.
3. Finalize a unique Android package/application ID before production. Current `app.nivra.notes` is provisional and has not been checked for ownership.
4. Generate the debug signing certificate SHA-1 from the actual build environment and register an Android OAuth client using package + SHA-1. Register separate release signing certificate SHA-1 for production/Play App Signing as applicable.
5. Add the Android client configuration to the app's OAuth setup as required by the chosen Google Identity Services version. Do not commit service-account keys, client secrets, downloaded credential JSON, or signing keys.
6. Add test users and a dedicated Drive account. Verify consent UI says only the requested app-specific Drive access.
7. Test connect, repeat authorization without re-prompt, revoke access in Google settings, multiple Google accounts, cancel/back, no network, and OAuth error recovery.

Do not use a service account to access a personal user's Drive. Do not request server-side/offline access or create a backend solely to receive refresh tokens; the product does not need a custom notes server.

## 3. Android project additions after identity is frozen

- Add `INTERNET` permission only when Drive sync is implemented; no network permission is currently needed for the local-only shell.
- Pin current stable Google Identity Services dependencies after checking official release notes and app's AGP/Kotlin compatibility.
- Add a clear Connect Drive action and separate status states: `LOCAL_ONLY`, `NEEDS_AUTH`, `QUEUED`, `SYNCING`, `SYNCED`, `CONFLICT`, `ERROR`.
- Persist only the minimum non-secret account reference and granted-scope state required by Google's APIs; protect it with Android platform mechanisms. Do not persist note content in preferences.
- Use unique WorkManager reconciliation work with network constraints; auth is obtained through supported Google authorization APIs, not an app-maintained refresh token.
- Offer a user-selectable Wi-Fi-only condition. Default to any usable network only after user has enabled sync.

## 4. Local prerequisites / blocking decisions

- Confirm final application ID and the display name after ownership/store checks.
- Choose the Google Cloud project owner/admin and create OAuth consent configuration.
- Confirm if upload may use cellular by default or should be Wi-Fi-only; current design proposal defaults to any connected network with a Wi-Fi-only option.
- Implement/review the encrypted Nivra Drive object protocol and account recovery key flow before uploading user notes.

## Sources

- [Authorize access to Google user data on Android](https://developers.google.com/identity/sign-in/android/authorize-access)
- [Google Identity / Credential Manager](https://developers.google.com/identity/android-credential-manager)
- [Google Drive appDataFolder guide](https://developers.google.com/workspace/drive/api/guides/appdata)
- [Google Drive API-specific OAuth scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth)
- [Drive upload guide](https://developers.google.com/workspace/drive/api/guides/manage-uploads)

The starter now includes a user-triggered AuthorizationClient flow requesting only `drive.appdata`; it reports permission status but performs no Drive API requests and stores no access token itself. The flow has not been built or tested, and matching Cloud Console configuration is still absent. This guide is a setup plan, not a statement that Google Drive is connected.
