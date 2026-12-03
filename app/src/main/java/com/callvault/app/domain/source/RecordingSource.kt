package com.callvault.app.domain.source

/**
 * Common abstraction for accessing call recording audio files across storage frameworks.
 */
interface RecordingSource {
    /**
     * Scans the configured folder source and returns all discovered call audio recordings.
     */
    suspend fun scan(config: FolderConfig, sinceTimestamp: Long = 0L): List<DiscoveredRecording>

    /**
     * Checks current permission validity and folder availability for the given configuration.
     */
    fun isAccessible(config: FolderConfig): AccessState

    /**
     * Retrieves up to [limit] newest audio files to verify readability without loading all records.
     */
    suspend fun testAccess(config: FolderConfig, limit: Int = 5): List<DiscoveredRecording>

    /**
     * Retrieves up to [sampleLimit] newest recordings for preview alongside the total count of
     * matching recordings in this source.
     */
    suspend fun testAccessWithTotal(
        config: FolderConfig,
        sampleLimit: Int = 5
    ): Pair<List<DiscoveredRecording>, Int> {
        val all = testAccess(config, limit = Int.MAX_VALUE)
        return all.take(sampleLimit) to all.size
    }

    /**
     * Queries currently pending (`IS_PENDING = 1`) media IDs in the target folder so they
     * can be remembered in `pending_seen` and re-queried once published (`IS_PENDING = 0`).
     */
    suspend fun scanPendingMediaIds(config: FolderConfig): List<Long> = emptyList()

    // Convenience overloads defaulting to FolderConfig() for backward compatibility
    suspend fun scan(): List<DiscoveredRecording> = scan(FolderConfig(), 0L)
    suspend fun scan(sinceTimestamp: Long): List<DiscoveredRecording> = scan(FolderConfig(), sinceTimestamp)
    fun isAccessible(): AccessState = isAccessible(FolderConfig())
    suspend fun testAccess(limit: Int = 5): List<DiscoveredRecording> = testAccess(FolderConfig(), limit)
}
