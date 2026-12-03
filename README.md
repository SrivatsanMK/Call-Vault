# Call Vault

> **Record Locally. Back Up Automatically.**  
> A privacy-first Android application that backs up local call recordings from device storage directly to your personal Google Drive.

[![Android](https://img.shields.io/badge/Platform-Android%2010%20to%2016%20(API%2029--36)-green.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-purple.svg)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/UI-Jetpack%20Compose%20%2F%20Material%203-blue.svg)](https://developer.android.com/jetpack/compose)
[![Architecture](https://img.shields.io/badge/Architecture-Clean%20%2B%20MVVM%20%2B%20MVI-orange.svg)](https://developer.android.com/topic/architecture)
![License: Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-lightgrey.svg)

---

## Table of Contents
- [Overview](#overview)
- [Key Features](#key-features)
- [Architecture & Data Pipeline](#architecture--data-pipeline)
- [Prerequisites & Development Setup](#prerequisites--development-setup)
- [Google Cloud OAuth Configuration Guide](#google-cloud-oauth-configuration-guide)
- [Release Build & Signing Guide](#release-build--signing-guide)
- [Permissions Audit](#permissions-audit)
- [Security & Background Execution](#security--background-execution)
- [Error Handling & Reliability](#error-handling--reliability)
- [Known Limitations & OEM Quirks](#known-limitations--oem-quirks)
- [Privacy Policy](#privacy-policy)

---

## Overview

Many Android phone dialers save call recordings to device storage without built-in cloud backup. **Call Vault** monitors a folder you select and backs up newly stabilized recordings to your personal Google Drive:

1. **Zero Recording Capability**: Call Vault **never records calls itself** and does not declare or request `RECORD_AUDIO`. It only reads existing audio files saved to storage.
2. **Direct-to-Drive**: Recordings stream over HTTPS (`https://www.googleapis.com`) directly from your device to your Google Drive. There are no developer-hosted servers, proxies, or relays.
3. **100% Client-Side & Zero Analytics**: No analytics SDKs, ad networks, or third-party crash reporters are included.

---

## Key Features

- **Dual Storage Pipeline (MediaStore + SAF)**: Uses scoped media queries (`READ_MEDIA_AUDIO` on Android 13+, `READ_EXTERNAL_STORAGE` `maxSdkVersion="32"` on Android 10–12) together with a Storage Access Framework (SAF) `ACTION_OPEN_DOCUMENT_TREE` picker. If MediaStore returns zero files for a SAF-selected directory, `FolderAccessManager` automatically switches to SAF scanning.
- **Only New Recordings After Enable**: `EnableBackupUseCase` records `backupFirstEnabledTimestamp` when automatic backup is enabled (and requires both Google Drive connection and an accessible folder). Older pre-existing recordings are marked `IGNORED` unless **Back up existing recordings** is enabled in Settings.
- **Delta Scanning**: Queries filter by `DATE_MODIFIED >= (lastScanTimestamp - 60_000L)` (60-second overlap window), and `lastScanTimestamp` advances only when storage access succeeds (`AccessState.OK`).
- **Multi-Pass File Stabilization**: Ignores zero-byte and temporary files (`.tmp`, `.temp`, `.crdownload`, `.part`, `.filepart`, `.pending`, `.recording`, `.download`), waits via WorkManager (`20s` initial delay, linear backoff up to `30` attempts), checks file size stability and `MediaMetadataRetriever` readability where supported, and deduplicates via SHA-256 checksum before queuing uploads.
- **Resumable Chunked Drive Uploads**: Streams files via OkHttp in `5 MiB` chunks (`5 * 1024 * 1024` bytes, a multiple of 256 KiB) using the Google Drive REST API v3 Resumable Upload protocol. Files `>= 20 MB` run with `FOREGROUND_SERVICE_TYPE_DATA_SYNC`, persisting session URIs and byte offsets in Room.
- **Cross-OEM Hardening**: `device_profiles.json` includes profiles for 8 manufacturer families (Samsung, Xiaomi/Redmi/POCO, OnePlus, Oppo/Realme, Vivo/iQOO, Google Pixel, Motorola/Lenovo, Tecno/Infinix/itel) plus a generic fallback, supporting 18 audio extensions via `FolderMatcher.SUPPORTED_EXTENSIONS`.
- **Privacy & Security**: `RedactingLogger` masks filenames, URIs, paths, emails, tokens/Drive IDs, and phone numbers (and disables verbose/debug output in release builds), `BiometricLock` (`BIOMETRIC_STRONG` or `DEVICE_CREDENTIAL`) locks on cold start and after `> 30s` in background with automatic `FLAG_SECURE`, and release builds run full R8 shrinking/obfuscation.

---

## Architecture & Data Pipeline

Call Vault uses Clean Architecture layers with MVVM/MVI state flows and Hilt dependency injection:

```mermaid
flowchart TD
    subgraph OEM["1. Device Storage"]
        Dialer["Device Dialer / Recorder"] -->|"Saves audio recording"| Storage[("Local Storage\n(MediaStore / SAF Directory)")]
    end

    subgraph Detection["2. Detection Pipeline"]
        Storage -.->|"ContentUriTriggerWorker\n(Audio URI, 5s-30s delay)"| Trigger["Event-Driven Trigger"]
        ReconTimer["15-Min Periodic\nReconciliationWorker"] --> Scanner["RecordingScanner\n(Delta scan + 60s window)"]
        Trigger --> Scanner

        Scanner -->|"Skip 0-byte / temp files"| CheckNew{"New after\nfirst-enabled ts?"}
        CheckNew -->|Yes| StabilityWorker["StabilityCheckWorker\n(20s delay, max 30 checks)"]
    end

    subgraph Stabilization["3. File Stabilization"]
        StabilityWorker -->|"Check size, metadata,\nSHA-256 dedup"| Ready{"Stable & Not\nDuplicate?"}
        Ready -->|No| StabilityWorker
        Ready -->|Yes| QueueDB[("Room DB (callvault.db)\nREADY + WAITING")]
    end

    subgraph Upload["4. Direct-to-Drive Transfer"]
        QueueDB --> UploadWorker["UploadWorker\n(Single-run queue drain, dataSync FGS >= 20 MB)"]
        UploadWorker -->|"Google Identity Services\n(drive.file scope)"| Auth["OAuth 2.0 Token\n(In-memory Keystore cache)"]
        Auth -->|"5 MiB Resumable Chunks\n(Direct HTTPS)"| GoogleDrive[("User's Google Drive\n(/Call Vault/)")]
    end
```

---

## Prerequisites & Development Setup

### Toolchain & SDK Versions
- **JDK**: Java 21
- **Gradle Wrapper**: `9.9.2`
- **Android Gradle Plugin (AGP)**: `9.5.2`
- **Kotlin**: `2.3.21` (with AGP built-in Kotlin + KSP `2.3.14`)
- **Compile / Target / Min SDK**: `compileSdk = 36`, `targetSdk = 36`, `minSdk = 29` (Android 10 through Android 16)
- **Core Libraries**: Jetpack Compose BOM `2026.06.01`, Dagger Hilt `2.60.1`, Room `2.8.5`, WorkManager `2.12.0`, `play-services-auth` `22.0.0`, AndroidX Credentials `1.6.0`

### Setup
```bash
git clone <repository-url>
cd CallVault
```

Configure `local.properties` in the project root (excluded by `.gitignore`):
```properties
sdk.dir=C\:\\Users\\your-username\\AppData\\Local\\Android\\Sdk
# Optional build-time default; if omitted, configure your Web Client ID inside the app:
# GOOGLE_WEB_CLIENT_ID=your-google-web-client-id.apps.googleusercontent.com
```

Run tests and build the debug APK:
```bash
./gradlew test assembleDebug
```

---

## Google Cloud OAuth Configuration Guide

Call Vault supports two OAuth deployment modes using **only** the non-sensitive `https://www.googleapis.com/auth/drive.file` scope (each phone backs up exclusively to its own Google Drive):

### Mode 1: Sharing One APK Across Unlimited Phones & Accounts (Recommended)

Because Google Cloud enforces **global uniqueness** on every `(package name + SHA-1)` pair across all projects, only **one** Google Cloud project can own the Android OAuth client for your signed release APK. To let anyone install the APK and connect their own Google Drive with zero Cloud Console setup:

1. **Create One Project & Enable API**:
   - In [Google Cloud Console](https://console.cloud.google.com/), create one project (e.g., `Call Vault`) and enable **Google Drive API**.
2. **Configure OAuth Consent Screen & Publish to Production**:
   - Choose **External**, fill in app name/support/contact email, and add only the non-sensitive scope `https://www.googleapis.com/auth/drive.file`.
   - Switch Publishing Status from **Testing** (which caps users at 100 and expires grants after 7 days) to **In Production** so any Google user on any phone can authorize.
   - *(Optional, recommended for public sharing)*: Add a live Privacy Policy URL (based on [PRIVACY.md](PRIVACY.md)) and submit lightweight **Brand Verification** so users do not see an unverified-app prompt.
3. **Create Two OAuth 2.0 Client IDs in That Project**:
   - **Web application Client ID** (used by Credential Manager `GetGoogleIdOption` — no Client Secret `GOCSPX-...` is ever used).
   - **Android Client ID** with package name `com.callvault.app` and your release keystore's **SHA-1 fingerprint**:
     ```bash
     keytool -list -v -keystore path/to/your/callvault-release.jks -alias callvault
     ```
4. **Bundle the Web Client ID into the Release APK**:
   - Set `GOOGLE_WEB_CLIENT_ID=<your-web-client-id>.apps.googleusercontent.com` in `local.properties` (or `CALLVAULT_GOOGLE_WEB_CLIENT_ID` env var).
   - Release builds validate `GOOGLE_WEB_CLIENT_ID` by default and hide developer setup cards during onboarding so recipients only tap **Connect Google Drive**.

### Mode 2: Self-Hosted BYO-Cloud Build (Open Source / Personal Fork)

If you compile an unconfigured build for self-setup (debug builds, or release builds with `-PallowMissingWebClientId=true`):
- Leave `GOOGLE_WEB_CLIENT_ID` unset in `local.properties`.
- Call Vault automatically displays **Set up Google Cloud** on **Connect Google Drive** and **Settings**, including **Your app details** (`com.callvault.app` and the installed build's **SHA-1** with Copy buttons) so you can paste your own Web Client ID into Jetpack DataStore at runtime.

---

## Release Build & Signing Guide

Release builds run with R8 minification, obfuscation, and resource shrinking enabled (`isMinifyEnabled = true`, `isShrinkResources = true`).

> [!IMPORTANT]
> Release builds **never fall back to the debug keystore**. If any release signing property is missing or the keystore file does not exist, Gradle fails immediately with a configuration error.

### Step 1: Generate a Release Keystore (Once)
```bash
keytool -genkeypair -v -keystore callvault-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias callvault
```

### Step 2: Configure Signing Credentials
Add these to `local.properties` (excluded from Git):
```properties
KEYSTORE_PATH=D\:\\Keystores\\callvault-release.jks
KEYSTORE_PASSWORD=your_keystore_password
KEY_ALIAS=callvault
KEY_PASSWORD=your_key_password
```
Or supply them via environment variables:
- `CALLVAULT_KEYSTORE_PATH`
- `CALLVAULT_KEYSTORE_PASSWORD`
- `CALLVAULT_KEY_ALIAS`
- `CALLVAULT_KEY_PASSWORD`

### Step 3: Build & Install Signed Release APK
```bash
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```
Output APK path: `app/build/outputs/apk/release/app-release.apk`.

> [!WARNING]
> Do not forget to register your release keystore's **SHA-1 certificate fingerprint** in your Google Cloud Console Android OAuth 2.0 client (`com.callvault.app`), or Google Drive authorization will fail in the signed release build.

---

## Permissions Audit

Call Vault declares these permissions in [AndroidManifest.xml](app/src/main/AndroidManifest.xml):

| Permission | Scope | Justification |
| :--- | :--- | :--- |
| `READ_MEDIA_AUDIO` | Android 13+ | Required to query MediaStore audio recordings and detect new audio files in the selected folder. |
| `READ_EXTERNAL_STORAGE` | `maxSdkVersion="32"` | Required on Android 10–12 (API 29–32) before granular media permissions existed. |
| `POST_NOTIFICATIONS` | Android 13+ | Shows backup completion counts, active foreground upload status, auth-expired alerts, and folder-permission alerts. |
| `RECEIVE_BOOT_COMPLETED` | All supported APIs | Lets `BootReceiver` verify persisted folder permissions and re-schedule WorkManager workers after device reboot or app update. |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC` | Android 14+ (WorkManager FGS) | Required for `UploadWorker` (`dataSync` foreground service) when backing up recordings `>= 20 MB`. |
| `INTERNET` | All supported APIs | Communicates with Google Drive REST API v3 and Google Play Services authentication over HTTPS. |
| `ACCESS_NETWORK_STATE` | All supported APIs | Allows WorkManager constraints and `UploadWorker` runtime checks to enforce the Wi-Fi-only (`UNMETERED`) setting. |

*(Jetpack libraries also merge `USE_BIOMETRIC` / `USE_FINGERPRINT` via AndroidX Biometric and `WAKE_LOCK` / dynamic receiver signature permission via AndroidX Work/Core.)*

---

## Security & Background Execution

- **HTTPS Enforced**: [network_security_config.xml](app/src/main/res/xml/network_security_config.xml) sets `cleartextTrafficPermitted="false"` globally and uses system trust anchors for HTTPS connections (including Google API endpoints).
- **Backup Exclusion**: `android:allowBackup="false"`, [backup_rules.xml](app/src/main/res/xml/backup_rules.xml), and [data_extraction_rules.xml](app/src/main/res/xml/data_extraction_rules.xml) exclude `callvault.db` (`-wal`/`-shm`), `sharedpref`, and `auth_tokens.enc` from cloud backup and device transfer.
- **Exported Component Surface**: Only `MainActivity` is `android:exported="true"`; `BootReceiver` and `InitializationProvider` are `android:exported="false"` (with `WorkManagerInitializer` removed so `CallVaultApp` supplies `HiltWorkerFactory`).
- **Privacy Controls**: `MainActivity` applies `FLAG_SECURE` whenever `FLAG_SECURE` is enabled or biometric lock is active (`MainViewModel` locks on cold start and after `> 30s` in background via `ProcessLifecycleOwner`). `SettingsViewModel.setBiometricLockEnabled` checks `BiometricManager.canAuthenticate(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)` before enabling.
- **Release Hardening**: Debug-only tools (`TroubleshootingScreen` "Upload Test File", `ComponentPreviewScreen`, `UploadRepositoryImpl.seedFakeData`, `RedactingLogger.v`/`d`, `StrictMode`) are disabled or no-op when `BuildConfig.DEBUG` is `false`.
- **Background Scheduling**: Uses WorkManager (`15-minute` periodic `ReconciliationWorker`, single-shot `ContentUriTriggerWorker` observing `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI` with `5s` update delay and `30s` max delay, and `UploadWorker`) rather than custom polling loops or app-managed wake locks.

---

## Error Handling & Reliability

| Scenario | Verified Code Path & Behavior |
| :--- | :--- |
| **Network loss mid-upload** | `DriveRepositoryImpl` checkpoints chunk offsets (`bytesUploaded`) and `resumableSessionUri` in Room; `UploadWorker` moves the item to `RETRY_PENDING` and returns `Result.retry()`. |
| **OAuth token expired / 401** | `UploadWorker` calls `GoogleAuthManager.invalidateCachedToken()` and retries once; repeated 401 or `NeedsConsent` sets `AuthState.EXPIRED`, notifies at most once per episode, and pauses without incrementing `retryCount`. Transient network errors during silent token refresh return `NetworkError` and retry without marking auth expired. |
| **Drive quota exceeded (403)** | Mapped to `DriveError.QuotaExceeded`; pauses upload in `WAITING` without incrementing `retryCount` and shows storage-full attention notification/banner. |
| **Folder permission lost / missing** | `FolderAccessManager` updates `accessState` (`PERMISSION_REVOKED`, `FOLDER_MISSING`, `NO_PERMISSION`), sends at most one folder-permission notification per outage episode, shows the Dashboard banner, and `RecordingScanner` skips scans without advancing `lastScanTimestamp`. |
| **In-progress / corrupt recording** | `RecordingScanner` skips `IS_PENDING = 1` rows, zero-byte files, and temporary filenames; `StabilityChecker` waits via WorkManager and marks files remaining unreadable or exceeding `30` checks as `IGNORED`. |
| **Deleted file before upload** | `UploadWorker` handles terminal missing/unreadable errors (`MAX_RETRIES = 8` on retryable errors, immediate fail on missing DB entity/unrecoverable error) without stalling subsequent items in the queue loop. |
| **Duplicate detection** | `recordings.sourceKey` (`ms_<_ID>` or `saf_<documentId>`) and `uploads.recordingId` both enforce unique Room indices with `insertIgnore`; `StabilityChecker` also deduplicates completed uploads by SHA-256 checksum. |
| **Process death or Android 15+ timeout** | `CallVaultApp.onCreate()` calls `WorkScheduler.resetStuckUploads()` (15-minute cutoff) resetting stuck `UPLOADING` rows to `RETRY_PENDING`. `UploadWorker` catches worker stop/timeout, saves progress, and schedules continuation (`APPEND_OR_REPLACE`); `DriveRepositoryImpl` queries HTTP `308` `Range` before resuming. |
| **Rate limits / 5xx server errors** | `DriveRepositoryImpl` parses `Retry-After` headers into `DriveError.RateLimited`; `UploadWorker` uses WorkManager exponential backoff starting at `30s` up to `8` retries (`MAX_RETRIES = 8`). |

---

## Known Limitations & OEM Quirks

1. **Private Dialer Storage on Some Pixel / Stock Devices**: Built-in dialers that save recordings inside app-private internal storage do not expose files via MediaStore or SAF; Call Vault detects the `PROTECTED_APP_DIALER` quirk and surfaces compatibility guidance in Troubleshooting without requiring root.
2. **Nested Recorder Folders**: `SafRecordingSource` traverses selected SAF directories up to 3 subdirectory levels deep (`maxDepth = 3`) to handle SIM/date subfolders.
3. **OEM Background Killers**: Custom Android skins (OxygenOS, HyperOS/MIUI, One UI, ColorOS/FuntouchOS) may kill background workers unless unrestricted battery/autostart is allowed; Call Vault provides OEM-specific setup instructions in Troubleshooting plus a direct battery exemption action.
4. **Testing-Mode OAuth Expiration**: Google Cloud projects left in **Testing** mode expire authorization grants after 7 days.

---

## Privacy Policy

See [PRIVACY.md](PRIVACY.md) for the full client-side data handling and permissions documentation.

---

## License

Licensed under the Apache License, Version 2.0.
