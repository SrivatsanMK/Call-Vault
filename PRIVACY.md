# Call Vault Privacy Policy & Data Handling

**Last Updated:** November 2026  
**Architecture:** 100% Client-Side, Direct-to-Drive, Zero Analytics

Call Vault is designed as a client-side backup utility so that your phone recordings, metadata, and Drive credentials remain under your control.

---

## 1. Zero Recording Capability
Call Vault is a **backup utility**, not a call recorder:
- Call Vault **does not declare or request the `RECORD_AUDIO` (microphone) permission**.
- Call Vault **cannot record phone calls or capture microphone audio**.
- It reads existing audio files only after they have been written to storage in the folder you select.

---

## 2. Direct-to-Drive Architecture (No Intermediary Servers)
- **Zero Developer Servers**: Call Vault operates without any developer-hosted backend, relay, or intermediary storage server.
- **HTTPS Transport**: Drive uploads and API requests go directly from your Android device to Google API endpoints (`https://www.googleapis.com`). [network_security_config.xml](app/src/main/res/xml/network_security_config.xml) disables cleartext HTTP (`cleartextTrafficPermitted="false"`) app-wide and trusts Android system root certificates.
- **Minimal OAuth Scope**: Call Vault requests only:
  `https://www.googleapis.com/auth/drive.file`
  which restricts access to files and folders created or opened by Call Vault itself (your dedicated `/Call Vault/` folder). It cannot browse, read, or delete unrelated files in your Google Drive.

---

## 3. Zero Telemetry & Local Diagnostics
- **No Analytics or Ad SDKs**: Call Vault includes no analytics, marketing, or ad tracking libraries.
- **No Crash Reporting SDKs**: No remote crash-reporting framework is included. Both the **Device Compatibility Report** and **Export Redacted Diagnostic Log** are generated strictly on-device and exported only if you explicitly choose Android's Share action.
- **Redacted Reports & Logs**: Both diagnostic exports pass through `RedactingLogger.redact()`, and omit or redact filenames, phone numbers, email addresses, folder URIs, Drive IDs, and OAuth tokens.

---

## 4. Redacting Logger (PII Filtering in Logs)
- Application logging routes through `RedactingLogger`, which automatically replaces matching URIs (`[REDACTED_URI]`), audio/temp filenames (`[REDACTED_FILENAME]`), file paths (`[REDACTED_PATH]`), OAuth tokens and Drive IDs (`[REDACTED_TOKEN]`), OAuth Web Client IDs (`[REDACTED_CLIENT_ID]`), OAuth client secrets (`[REDACTED_SECRET]`), email addresses (`[REDACTED_EMAIL]`), and phone-number digit patterns (`[REDACTED_PHONE]`) across both log messages, `Throwable` stacktraces, and collapsible technical error details.
- Verbose (`v`) and debug (`d`) log calls are compiled/gated behind `BuildConfig.DEBUG` and do not emit in release builds.

---

## 5. Local Storage, Encryption & App Lock
- **Local Database & Preferences**: Recording index metadata, SHA-256 checksums, and upload progress are stored locally in the app-private Room database (`callvault.db`), while preferences, status flags, and any user-entered Google OAuth **Web Client ID** live locally in Jetpack DataStore (`callvault_preferences`).
- **Bring-Your-Own OAuth Client Configuration**: You can configure your Google Web Client ID in-app (or optionally pre-set a build default in `local.properties` when compiling from source). Entry only validates format locally and never calls Google until you initiate sign-in. Call Vault also reads only its own package name and APK signing certificate **SHA-1** locally (`SigningInfo`) so you can register your Android OAuth client in Google Cloud Console; no certificates or client secrets are transmitted to developer servers.
- **OAuth Handling & Memory Encryption**: Account sign-in uses Android Credential Manager (`GetGoogleIdOption`) and Drive scope authorization uses Google Identity Services (`AuthorizationClient`). Short-lived access tokens cached in memory are encrypted with AES-256-GCM using an Android Keystore-backed key (`CryptoManager`) and cleared on expiry, 401 invalidation, or disconnect.
- **Excluded from Android Cloud/Device Backups**: `android:allowBackup="false"`, [backup_rules.xml](app/src/main/res/xml/backup_rules.xml), and [data_extraction_rules.xml](app/src/main/res/xml/data_extraction_rules.xml) exclude `callvault.db` (`-wal`/`-shm`), `sharedpref`, and `auth_tokens.enc` from Android cloud backups and device transfers.
- **App Lock & Screenshot Protection**: Optional Biometric/Device Credential Lock locks Call Vault on cold start and when backgrounded for more than 30 seconds, automatically activating `WindowManager.LayoutParams.FLAG_SECURE` while locked (or whenever the user enables `FLAG_SECURE` directly) to hide task-switcher previews and block screenshots.

---

## 6. Permissions & Justification

| Permission | Reason Needed |
| :--- | :--- |
| `READ_MEDIA_AUDIO` | Queries MediaStore audio files on Android 13+ (API 33+) within your selected folder. |
| `READ_EXTERNAL_STORAGE` (`maxSdkVersion="32"`) | Reads audio files within your selected folder on Android 10–12 (API 29–32). |
| `POST_NOTIFICATIONS` | Displays backup completion counts, foreground upload progress (`>= 20 MB`), and auth/folder action alerts on Android 13+. |
| `RECEIVE_BOOT_COMPLETED` | Re-verifies persisted folder access and re-schedules background WorkManager jobs after device reboot or app updates. |
| `FOREGROUND_SERVICE` & `FOREGROUND_SERVICE_DATA_SYNC` | Keeps `UploadWorker` active as a `dataSync` foreground service during uploads of files `>= 20 MB`. |
| `INTERNET` | Connects directly to Google Drive APIs and Google Identity Services over HTTPS. |
| `ACCESS_NETWORK_STATE` | Checks unmetered Wi-Fi status to enforce the "Wi-Fi Only" backup setting. |

*(AndroidX libraries also merge `USE_BIOMETRIC`, `USE_FINGERPRINT`, and WorkManager `WAKE_LOCK`.)*

---

## 7. User Control & Data Deletion
- **Disconnect Google Account**: Tapping Disconnect in Settings cancels queued WorkManager work, removes any active foreground upload notification, clears Credential Manager state, attempts `AuthorizationClient` revocation when available (or opens Google Account permissions as fallback), deletes the Keystore key, clears the linked Google email/Drive folder ID, and turns automatic backup off while retaining your local history in Room.
- **Complete Local Deletion**: Uninstalling Call Vault or clearing app storage removes the Room database, DataStore preferences, and Android Keystore keys from the device.
- **Cloud Files**: Already-uploaded recordings remain solely in your Google Drive `/Call Vault/` folder under your Google account control.
