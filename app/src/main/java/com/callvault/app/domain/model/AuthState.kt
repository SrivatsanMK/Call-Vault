package com.callvault.app.domain.model

/**
 * Authentication and authorization state of the user's Google Drive connection.
 * - CONNECTED: Account signed in and Drive scope authorized with valid access.
 * - EXPIRED: 401 or authorization revoked / consent required; user needs to reconnect.
 * - DISCONNECTED: No Google account connected.
 */
enum class AuthState {
    CONNECTED,
    EXPIRED,
    DISCONNECTED
}
