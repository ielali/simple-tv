package com.ielali.simpletv.data

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID

/** IPTV subscriptions. Passwords live only in this file inside app-private storage. */
class ProviderRepository(context: Context) {
    private val store = JsonStore(File(context.filesDir, "providers.json"), ProviderList.serializer()) { ProviderList() }
    val providers: StateFlow<ProviderList> = store.value
    fun current(): ProviderList = store.current()
    fun find(id: String): Provider? = current().providers.firstOrNull { it.id == id }

    /** providers.json in a backup (ADR-037), passwords and all. */
    val backup: BackedUpFile = store.backup("providers.json")

    /**
     * Replace the list. A provider whose password is null or blank keeps the password already stored
     * for that id, so the config page can round-trip providers without ever seeing the secret.
     */
    suspend fun replaceAll(list: ProviderList): ProviderList = store.update { stored ->
        val existing = stored.providers.associateBy { it.id }
        val merged = list.providers.map { p ->
            val id = p.id.ifBlank { UUID.randomUUID().toString() }
            val password = p.password?.takeIf { it.isNotEmpty() } ?: existing[id]?.password
            tidy(p.copy(id = id, password = password))
        }
        ProviderList(version = 1, providers = merged)
    }

    /** Adds one subscription to the list as it is then (the TV's Add subscription, M7). */
    suspend fun add(p: Provider): ProviderList = store.update { stored -> stored.copy(providers = stored.providers + tidy(p)) }

    companion object {
        /** A subscription as it is saved: an id, a trimmed name (never blank) and address. Imports use it too. */
        fun tidy(p: Provider): Provider =
            p.copy(id = p.id.ifBlank { UUID.randomUUID().toString() }, name = p.name.trim().ifBlank { "Provider" }, url = p.url.trim())
    }
}
