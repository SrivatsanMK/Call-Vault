package com.callvault.app.domain.auth

import com.callvault.app.BuildConfig
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Origin of the active Google Web Client ID used for Credential Manager sign-in.
 */
enum class ClientIdSource {
    USER_ENTERED,
    BUILD_DEFAULT,
    NONE
}

/**
 * Validates OAuth 2.0 Google Web Client IDs of the form `<digits>-<lowercase-alnum_or_dash_underscore>.apps.googleusercontent.com`.
 */
object GoogleClientIdValidator {
    private val CLIENT_ID_REGEX = Regex("^[0-9]+-[a-z0-9_-]+\\.apps\\.googleusercontent\\.com$")

    fun isValid(id: String): Boolean = CLIENT_ID_REGEX.matches(id.trim())

    /**
     * Masks a Web Client ID for compact display (e.g., `1234…com`).
     */
    fun mask(id: String): String {
        val trimmed = id.trim()
        if (trimmed.length <= 8) return "••••"
        return "${trimmed.take(4)}…${trimmed.takeLast(3)}"
    }
}

/**
 * Resolves the Google Web Client ID from runtime DataStore settings with an optional BuildConfig fallback.
 */
interface GoogleClientConfigProvider {
    suspend fun getWebClientId(): String?
    val webClientIdFlow: Flow<String?>
    fun source(): ClientIdSource
    suspend fun resolveSource(): ClientIdSource = sourceFlow.first()
    val sourceFlow: Flow<ClientIdSource>
        get() = webClientIdFlow.map { source() }
}

@Singleton
class GoogleClientConfigProviderImpl internal constructor(
    private val settingsRepository: SettingsRepository,
    private val buildDefaultClientId: String
) : GoogleClientConfigProvider {

    @Inject
    constructor(settingsRepository: SettingsRepository) : this(
        settingsRepository = settingsRepository,
        buildDefaultClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID
    )

    private data class Resolution(val clientId: String?, val source: ClientIdSource)

    @Volatile
    private var cachedUserClientId: String? = null
    private val observerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    init {
        val settingsFlow = settingsRepository.settings
        if (settingsFlow !is StateFlow<AppSettings>) {
            observerScope.launch {
                runCatching {
                    settingsFlow.collect { cachedUserClientId = it.googleWebClientId }
                }
            }
        }
    }

    override val webClientIdFlow: Flow<String?> = settingsRepository.settings
        .map { settings ->
            cachedUserClientId = settings.googleWebClientId
            resolve(settings.googleWebClientId).clientId
        }
        .distinctUntilChanged()

    override val sourceFlow: Flow<ClientIdSource> = settingsRepository.settings
        .map { settings ->
            cachedUserClientId = settings.googleWebClientId
            resolve(settings.googleWebClientId).source
        }
        .distinctUntilChanged()

    override suspend fun getWebClientId(): String? {
        val userClientId = settingsRepository.settings.first().googleWebClientId
        cachedUserClientId = userClientId
        return resolve(userClientId).clientId
    }

    override suspend fun resolveSource(): ClientIdSource {
        val userClientId = settingsRepository.settings.first().googleWebClientId
        cachedUserClientId = userClientId
        return resolve(userClientId).source
    }

    override fun source(): ClientIdSource {
        val settingsFlow = settingsRepository.settings
        val userEntered = if (settingsFlow is StateFlow<AppSettings>) {
            settingsFlow.value.googleWebClientId
        } else {
            cachedUserClientId
        }
        return resolve(userEntered).source
    }

    private fun resolve(userEntered: String?): Resolution {
        val trimmedUser = userEntered?.trim()
        if (!trimmedUser.isNullOrEmpty() && GoogleClientIdValidator.isValid(trimmedUser)) {
            return Resolution(trimmedUser, ClientIdSource.USER_ENTERED)
        }
        val trimmedBuild = buildDefaultClientId.trim()
        if (trimmedBuild.isNotEmpty()) {
            return Resolution(trimmedBuild, ClientIdSource.BUILD_DEFAULT)
        }
        return Resolution(null, ClientIdSource.NONE)
    }
}
