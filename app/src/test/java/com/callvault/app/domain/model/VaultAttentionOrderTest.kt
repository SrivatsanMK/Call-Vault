package com.callvault.app.domain.model

import com.callvault.app.ui.screens.dashboard.SetupChecklistState
import com.callvault.app.ui.screens.dashboard.VaultAttentionIssue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultAttentionOrderTest {

    @Test
    fun `attention issues respect strict priority ordering`() {
        // Auth expired (1) > Folder lost (2) > Drive full (3) > Battery (4) > Worker stopped (5) > Notifications (6)
        val sortedIssues = VaultAttentionIssue.entries.sortedBy { it.priority }

        assertEquals(6, sortedIssues.size)
        assertEquals(VaultAttentionIssue.AUTH_EXPIRED, sortedIssues[0])
        assertEquals(VaultAttentionIssue.FOLDER_PERMISSION_LOST, sortedIssues[1])
        assertEquals(VaultAttentionIssue.DRIVE_FULL, sortedIssues[2])
        assertEquals(VaultAttentionIssue.BATTERY_RESTRICTION, sortedIssues[3])
        assertEquals(VaultAttentionIssue.WORKER_STOPPED, sortedIssues[4])
        assertEquals(VaultAttentionIssue.NOTIFICATIONS_OFF, sortedIssues[5])
    }

    @Test
    fun `setup checklist is incomplete when any item is missing`() {
        val state1 = SetupChecklistState(
            isDriveConnected = true,
            isFolderSelected = true,
            isMediaPermissionGranted = true,
            areNotificationsAllowed = true,
            isBackgroundActivityAllowed = false
        )
        assertFalse(state1.isComplete)
        assertEquals(4, state1.completedStepsCount)
        assertEquals(5, state1.totalStepsCount)

        val state2 = SetupChecklistState(
            isDriveConnected = false,
            isFolderSelected = false,
            isMediaPermissionGranted = false,
            areNotificationsAllowed = false,
            isBackgroundActivityAllowed = false
        )
        assertFalse(state2.isComplete)
        assertEquals(0, state2.completedStepsCount)
    }

    @Test
    fun `setup checklist is complete only when all 5 steps are satisfied`() {
        val state = SetupChecklistState(
            isDriveConnected = true,
            isFolderSelected = true,
            isMediaPermissionGranted = true,
            areNotificationsAllowed = true,
            isBackgroundActivityAllowed = true
        )
        assertTrue(state.isComplete)
        assertEquals(5, state.completedStepsCount)
        assertEquals(5, state.totalStepsCount)
    }

    @Test
    fun `canEnableBackup is true only when both Drive is connected and folder is selected`() {
        assertFalse(
            SetupChecklistState(
                isDriveConnected = false,
                isFolderSelected = true,
                isMediaPermissionGranted = true,
                areNotificationsAllowed = true,
                isBackgroundActivityAllowed = true
            ).canEnableBackup
        )
        assertFalse(
            SetupChecklistState(
                isDriveConnected = true,
                isFolderSelected = false,
                isMediaPermissionGranted = true,
                areNotificationsAllowed = true,
                isBackgroundActivityAllowed = true
            ).canEnableBackup
        )
        assertTrue(
            SetupChecklistState(
                isDriveConnected = true,
                isFolderSelected = true,
                isMediaPermissionGranted = false,
                areNotificationsAllowed = false,
                isBackgroundActivityAllowed = false
            ).canEnableBackup
        )
    }
}
