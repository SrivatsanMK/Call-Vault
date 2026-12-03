package com.callvault.app.domain.source

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AccessStateTransitionTest {

    @Test
    fun `isUsable is true exclusively for OK access state`() {
        assertThat(AccessState.OK.isUsable).isTrue()
        assertThat(AccessState.PERMISSION_REVOKED.isUsable).isFalse()
        assertThat(AccessState.FOLDER_MISSING.isUsable).isFalse()
        assertThat(AccessState.NO_PERMISSION.isUsable).isFalse()
    }

    @Test
    fun `evaluates state transitions correctly`() {
        // Simulated transition: Start with NO_PERMISSION -> Grant -> OK
        var state = AccessState.NO_PERMISSION
        assertThat(state.isUsable).isFalse()

        // Grant permission
        state = AccessState.OK
        assertThat(state.isUsable).isTrue()

        // System revokes permission (e.g. app settings or storage unmount)
        state = AccessState.PERMISSION_REVOKED
        assertThat(state.isUsable).isFalse()
        assertThat(state.displayName).isEqualTo("Permission Revoked")

        // Folder deleted on device
        state = AccessState.FOLDER_MISSING
        assertThat(state.isUsable).isFalse()
        assertThat(state.displayName).isEqualTo("Folder Missing or Deleted")
    }
}
