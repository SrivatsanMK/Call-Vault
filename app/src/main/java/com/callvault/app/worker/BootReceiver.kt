package com.callvault.app.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Re-registers the single-shot MediaStore.Audio content-trigger worker, 15-minute periodic
 * reconciliation safety net, and upload queue after device reboot or app update.
 *
 * Platform limit: On aggressive OEM skins (e.g., Xiaomi/ColorOS/One UI) with Autostart disabled,
 * BOOT_COMPLETED can be blocked until the user manually opens the app once or grants Autostart.
 * App updates still deliver MY_PACKAGE_REPLACED while unrestricted.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            RedactingLogger.i("BootReceiver", "Reboot or package replace ($action): re-registering triggers and workers")
            // Register synchronous detection worker immediately before async settings-backed schedules
            WorkScheduler.scheduleContentTriggerWorker(context)

            val pendingResult: BroadcastReceiver.PendingResult? = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val entryPoint = EntryPointAccessors.fromApplication(
                        context.applicationContext,
                        WorkerEntryPoint::class.java
                    )
                    val settingsRepository = entryPoint.settingsRepository()
                    WorkScheduler.scheduleReconciliationWorker(context, settingsRepository)
                    val settings = settingsRepository.settings.first()
                    if (settings.backupEnabled) {
                        WorkScheduler.scheduleUploadWork(context, settingsRepository, isExpedited = true)
                        entryPoint.retryScheduler().scheduleNextWakeup()
                    }
                } catch (e: Exception) {
                    RedactingLogger.w("BootReceiver", "Skipping settings-backed boot scheduling", e)
                } finally {
                    pendingResult?.finish()
                }
            }
        }
    }
}
