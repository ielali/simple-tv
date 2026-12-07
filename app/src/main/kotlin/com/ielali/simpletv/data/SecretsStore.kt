package com.ielali.simpletv.data

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.io.File

/**
 * Secrets the config page sets but never reads back: the page PIN (never shown on the TV, ADR-033; it was on the settings
 * screen before M3), the optional YouTube Data API key (ADR-014) and the optional TMDB key (ADR-018). App-private storage only.
 */
class SecretsStore(context: Context) {
    @Serializable
    data class Secrets(
        val pin: String? = null,
        val youtubeApiKey: String? = null,
        val tmdbKey: String? = null,
        /** The household's OAuth client ("TVs and Limited Input devices") and the TV's sign-in (ADR-021). */
        val ytClientId: String? = null,
        val ytClientSecret: String? = null,
        val ytRefreshToken: String? = null,
    )

    private val store = JsonStore(File(context.filesDir, "secrets.json"), Secrets.serializer()) { Secrets() }
    val secrets: StateFlow<Secrets> = store.value
    fun current(): Secrets = store.current()

    /** secrets.json in a backup (ADR-037): it travels sealed with the backup's passphrase. */
    val backup: BackedUpFile = store.backup("secrets.json")

    /** Read, change and write as one step: two saves at once must never undo each other. */
    private suspend fun update(change: (Secrets) -> Secrets) = store.update(change)

    /** From M7 the PIN can be changed but not removed (ADR-033): only a valid one is ever saved. */
    suspend fun setPin(pin: String) {
        require(com.ielali.simpletv.config.PinAuth.isValidPin(pin)) { "A PIN is 4 to 6 digits" }
        update { it.copy(pin = pin) }
    }
    suspend fun setYouTubeClient(id: String?, secret: String?) = update {
        it.copy(ytClientId = id?.trim()?.takeIf { v -> v.isNotEmpty() }, ytClientSecret = secret?.trim()?.takeIf { v -> v.isNotEmpty() })
    }
    suspend fun setYouTubeRefresh(token: String?) = update { it.copy(ytRefreshToken = token?.takeIf { v -> v.isNotEmpty() }) }
    suspend fun setTmdbKey(key: String?) = update { it.copy(tmdbKey = key?.trim()?.takeIf { v -> v.isNotEmpty() }) }
    suspend fun setYoutubeKey(key: String?) = update { it.copy(youtubeApiKey = key?.trim()?.takeIf { v -> v.isNotEmpty() }) }
}
