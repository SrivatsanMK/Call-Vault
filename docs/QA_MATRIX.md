# Call Vault Multi-OEM & Cross-Version Quality Assurance Matrix

> **Application:** Call Vault ("Record Locally. Back Up Automatically.")  
> **Target Android Versions:** Android 10 (API 29) through Android 16 (API 36)  
> **Privacy Mandate:** Zero Analytics • Zero Crash Reporting SDKs • Zero PII in Logs/UI/Reports • Direct Drive Uploads Only

---

## 1. Primary QA Compatibility Matrix

The matrix below defines validation requirements across the 7 major Android manufacturers and the 12 mandatory lifecycle scenarios.

| # | Mandatory Test Scenario | OnePlus (OxygenOS) | Samsung (One UI) | Xiaomi (HyperOS/MIUI) | Vivo (Funtouch/Origin) | Oppo (ColorOS) | Motorola (MyUX/Stock) | Google Pixel (Stock Android) |
|---|-------------------------|--------------------|------------------|-----------------------|------------------------|----------------|-----------------------|------------------------------|
| **1** | **Fresh Install & Onboarding Flow** | ✅ Pass (Grant notif + media) | ✅ Pass | ✅ Pass (Prompt autostart) | ✅ Pass | ✅ Pass | ✅ Pass | ✅ Pass |
| **2** | **Folder Auto-Detection (OEM Paths)** | ✅ `Recordings/Call Recordings` | ✅ `Recordings/Call`, `Sounds/CallRecordings` | ✅ `MIUI/sound_recorder/call_rec` | ✅ `Record/Call` | ✅ `Recordings/Phone`, `Record/Call` | ✅ `Recordings/Call` | ℹ️ Detects public folders; warns if protected |
| **3** | **Manual SAF Tree Selection & Reboot** | ✅ Persistable URI survives reboot | ✅ Persistable URI survives reboot | ✅ Persistable URI survives reboot | ✅ Persistable URI survives reboot | ✅ Persistable URI survives reboot | ✅ Persistable URI survives reboot | ✅ Persistable URI survives reboot |
| **4** | **Immediate Post-Call Detection** | ✅ MediaStore trigger fires within 3s | ✅ MediaStore trigger fires | ⚠️ Slight index delay (Reconciliation catches) | ✅ MediaStore trigger fires | ✅ MediaStore trigger fires | ✅ MediaStore trigger fires | ℹ️ Works on public folders |
| **5** | **Periodic Reconciliation Scan (15m)** | ✅ Executes without battery throttle | ✅ Executes on schedule | ✅ Requires Autostart enabled | ✅ Requires High Background usage | ✅ Executes on schedule | ✅ Executes on schedule | ✅ Executes on schedule |
| **6** | **File Stabilization (`.tmp` & 20s)** | ✅ Ignores `.tmp`; verifies size delta = 0 | ✅ Handles `.tmp` rename; waits 20s | ✅ Ignores `.tmp`; stabilizes final `.m4a` | ✅ Verifies 20s interval | ✅ Ignores `.tmp` | ✅ Stabilizes cleanly | ✅ Stabilizes cleanly |
| **7** | **Wi-Fi Only Restriction** | ✅ Pauses on LTE/5G; resumes on Wi-Fi | ✅ Pauses on cellular | ✅ Pauses on cellular | ✅ Pauses on cellular | ✅ Pauses on cellular | ✅ Pauses on cellular | ✅ Pauses on cellular |
| **8** | **Large File Upload (> 500 MB)** | ✅ 5MB chunked upload; single-stream FileChannel position | ✅ Resumable upload completes | ✅ No OOM memory spike | ✅ Resumable upload completes | ✅ 5MB chunked upload | ✅ Resumable upload completes | ✅ Resumable upload completes |
| **9** | **Network Drop & Session Resumption** | ✅ Resumes from HTTP 308 Range header | ✅ No duplicate file created | ✅ Resumes partial session | ✅ Resumes partial session | ✅ Resumes partial session | ✅ Resumes partial session | ✅ Resumes partial session |
| **10** | **OEM Battery Killer Survival** | ⚠️ Needs "Allow background activity" & Lock in Recents | ⚠️ Needs "Never sleeping apps" whitelist | ⚠️ Must toggle "No restrictions" & "Autostart" | ⚠️ Must enable "High background power consumption" | ⚠️ Must enable "Auto-start management" | ✅ Stock battery management; harmless | ✅ Stock Doze management; harmless |
| **11** | **Protected Dialer Diagnostic** | ℹ️ Detects third-party / system dialer | ℹ️ Detects CSC-enabled dialer | ℹ️ Detects MIUI recorder | ℹ️ Detects Vivo recorder | ℹ️ Detects Oppo recorder | ⚠️ Identifies Google Phone app sandbox | ⚠️ Identifies Google Phone app sandbox; shows 3 options |
| **12** | **Biometric Lock & `FLAG_SECURE`** | ✅ BiometricPrompt + screen masked | ✅ Screen masked in One UI Recents | ✅ Screen masked in MIUI Recents | ✅ Screen masked | ✅ Screen masked in ColorOS | ✅ Screen masked | ✅ Screen masked in Android Recents |

---

## 2. Detailed Scenario Specifications & Acceptance Criteria

### Scenario 1: Fresh Install & Onboarding Flow
- **Goal:** Verify that a first-time user can connect Google Drive, pick an audio folder, grant notification and background execution permissions, and complete setup.
- **Pass Criteria:**
  - 4 checklist steps display appropriate uncompleted checkboxes.
  - Tapping each step navigates directly to the corresponding screen or system permission prompt.
  - Upon 4/4 completion, the celebration animation triggers and `isFirstRunSetupCompleted` is set to `true`.

### Scenario 2: Folder Auto-Detection with OEM Candidate Paths
- **Goal:** Verify that `FolderAccessManager.autoDetectFolders()` leverages the `DeviceProfile` registry to prioritize manufacturer-specific candidate folders.
- **Pass Criteria:**
  - On Samsung devices, `Recordings/Call` and `Sounds/CallRecordings` are prioritized.
  - On Xiaomi devices, `MIUI/sound_recorder/call_rec` is prioritized.
  - On OnePlus/Oppo, `Recordings/Call Recordings` and `Record/Call` are prioritized.
  - Up to 5 candidate folders are returned with correct audio file counts and latest file timestamps.

### Scenario 3: Manual SAF Tree Selection & Persisted URI Permission
- **Goal:** Verify that when a user selects a folder via Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`), the permission persists across device reboot.
- **Pass Criteria:**
  - `ContentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)` succeeds.
  - Device reboot triggers `BootReceiver`, which verifies `persistedUriPermissions.any { it.uri == selectedFolderUri }`.
  - Folder access status remains `AccessState.OK` without prompting the user again.

### Scenario 4: Immediate Post-Call Recording Detection
- **Goal:** Verify event-driven detection via `addContentUriTrigger` on `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI`.
- **Pass Criteria:**
  - Placing an audio file in the monitored directory immediately triggers `MediaUriTriggerWorker`.
  - The trigger worker executes `RecordingScanner.scanNow()` and re-enqueues itself for future triggers.

### Scenario 5: Periodic Reconciliation Scan (15-Minute Safety Net)
- **Goal:** Verify safety net scan for SAF folders or OEM recorders that bypass immediate MediaStore indexing.
- **Pass Criteria:**
  - `PeriodicWorkRequest` configured with 15-minute interval runs in background.
  - Discovers newly added audio files even if no URI trigger was fired by the dialer.

### Scenario 6: File Stabilization (Handling `.tmp` & 20-Second Verification)
- **Goal:** Verify Call Vault never uploads partial, unfinalized, or corrupted in-progress call recordings.
- **Pass Criteria:**
  - Files with extensions `.tmp`, `.temp`, `.part`, or `.pending` are skipped immediately by `FolderMatcher.isTemporaryFile()`.
  - Newly created audio files enter `FileStatus.STABILIZING`.
  - `StabilityCheckWorker` executes with an initial delay of 20 seconds.
  - Verifies file size is unchanged across checks, duration is readable via `MediaMetadataRetriever`, and streaming SHA-256 checksum is calculated.

### Scenario 7: Wi-Fi Only Restriction & Cellular Queue Pausing
- **Goal:** Verify network constraints prevent cellular data usage when `wifiOnly = true`.
- **Pass Criteria:**
  - Disabling Wi-Fi and enabling LTE/5G causes `UploadWorker` to remain in `WAITING` or `RETRY_PENDING` without failure.
  - Reconnecting to an unmetered Wi-Fi network immediately activates `UploadWorker`.

### Scenario 8: Large File Upload (> 500 MB Resumable Transfer)
- **Goal:** Verify robust chunked streaming for large recordings without OutOfMemoryError.
- **Pass Criteria:**
  - Uploads in discrete 5 MiB chunks.
  - File stream is opened once per upload attempt with FileChannel positioning for initial session resumption and sequential chunk reads without repeated stream reopening.
  - Upload completes successfully with verified MD5 checksum.

### Scenario 9: Network Drop & Session Resumption
- **Goal:** Verify that a mid-upload network drop resumes from the exact byte offset without restarting from byte 0.
- **Pass Criteria:**
  - Stored `resumableSessionUri` in Room `UploadEntity` is re-queried with `Content-Range: bytes */[fileSize]`.
  - Google Drive returns HTTP 308 with `Range: bytes=0-[N]`.
  - Upload continues from byte $N+1$ without duplicate file creation.

### Scenario 10: OEM Battery Killer Survival
- **Goal:** Verify Call Vault survives aggressive vendor process termination on Chinese and customized Android skins.
- **Pass Criteria:**
  - Troubleshooting screen displays exact step-by-step instructions for the detected device OEM.
  - With autostart and unrestricted battery enabled, Call Vault executes scheduled background work reliably.

### Scenario 11: Protected Dialer Diagnostic ("Recordings Not Exposed")
- **Goal:** Gracefully handle devices where dialer sandboxing isolates recordings from third-party apps (e.g. Google Phone dialer).
- **Pass Criteria:**
  - Detected device profile flags `DeviceQuirk.PROTECTED_APP_DIALER`.
  - If 0 audio files are found in the configured folder, a warning card explains the app-internal sandbox restriction.
  - The UI presents 3 sanctioned resolution options (check dialer settings, pick another folder, or share recording manually).
  - **Zero mentions of rooting.**

### Scenario 12: Biometric App Lock & `FLAG_SECURE`
- **Goal:** Verify user privacy against local unauthorized access and shoulder-surfing.
- **Pass Criteria:**
  - Enabling `FLAG_SECURE` obscures the app in Android's Recent Apps / Overview screen and blocks screenshot capture.
  - Enabling biometric lock requires biometric prompt authentication before any recording data is displayed.

---

## 3. Remote Triage & Compatibility Reporting
When users report that call recordings are not uploading, direct them to:
**Settings → About → Device Compatibility Report** or **Settings → Troubleshooting → View Device Compatibility Report**.

The shareable Markdown report provides:
1. Hardware brand, model, SoC, and board.
2. Android OS version, SDK level, and security patch date.
3. Media, notification, and battery exemption permission states.
4. Active storage mode (MediaStore or SAF tree) and folder accessibility.
5. Detected audio file count and last scan timestamp.
6. Identified OEM quirks and protected dialer storage alerts.
7. **Zero PII assurance:** No phone numbers, filenames, or Google account tokens are contained in the report.
