package com.ielali.simpletv.config

import com.ielali.simpletv.data.AppSettings
import com.ielali.simpletv.data.CatalogType
import com.ielali.simpletv.data.ChannelList
import com.ielali.simpletv.data.ChannelRepository
import com.ielali.simpletv.data.ProviderList
import com.ielali.simpletv.data.ProviderRepository
import com.ielali.simpletv.data.QueuePlayback
import com.ielali.simpletv.data.SecretsStore
import com.ielali.simpletv.data.SettingsMerge
import com.ielali.simpletv.data.SourceType
import com.ielali.simpletv.data.WatchFile
import com.ielali.simpletv.data.WatchProgress
import com.ielali.simpletv.data.YouTubeProgress
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * What the household's files in a backup must be (ADR-037). A store falls back to empty on a file it
 * cannot read, so a damaged file in a backup would silently wipe that part of the TV: export and
 * inspect refuse one. And an import keeps the rules an edit on the page keeps: each file is read by
 * its store's serializer, put through the same clean-up as a normal save (lineup numbers, settings'
 * ranges, a PIN of 4 to 6 digits), and staged as written again by Telly, not as it came.
 * Pure, so the rules are tested on the JVM.
 */
object BackupContents {

    private val read = Json { ignoreUnknownKeys = true }

    /** As the stores write their files (JsonStore, ChannelRepository). */
    private val write = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    /**
     * One file's rules. [noun]: what it is, for the export's message; [damaged]: the import's words.
     * [clean] returns null when the content breaks a rule no clean-up can mend.
     */
    private class Kind<T>(val noun: String, val damaged: String, val serializer: KSerializer<T>, val clean: (T) -> T? = { it }) {
        fun prepare(bytes: ByteArray): ByteArray? {
            val value = runCatching { read.decodeFromString(serializer, bytes.decodeToString()) }.getOrNull() ?: return null
            val cleaned = clean(value) ?: return null
            return write.encodeToString(serializer, cleaned).toByteArray()
        }
    }

    private val spots = MapSerializer(String.serializer(), YouTubeProgress.Spot.serializer())
    private val matches = MapSerializer(String.serializer(), String.serializer())

    private val kinds: Map<String, Kind<*>> = mapOf(
        "channels.json" to Kind("channel list", "a damaged channel list", ChannelList.serializer()) { ChannelRepository.normalise(it) },
        "providers.json" to Kind("subscription list", "a damaged subscription list", ProviderList.serializer()) { l ->
            ProviderList(version = 1, providers = l.providers.map(ProviderRepository::tidy))
        },
        // A pause is a moment's state on the TV it was taken on: a restored TV starts with its guard on.
        // A restore ends first run (M7): a backup taken mid-way must not reopen the page without a PIN.
        "settings.json" to Kind("settings", "damaged settings", AppSettings.serializer()) {
            // And the setup page comes back on: a restore is finished from the page (ADR-037, M7).
            SettingsMerge.sanitize(it).copy(guardPausedUntil = 0L, firstRunDone = true, firstRunStep = null, firstRunMode = null, pageServer = true)
        },
        "queue_progress.json" to Kind("film and series places", "damaged film and series places", QueuePlayback.ProgressFile.serializer()),
        "watch_progress.json" to Kind("places where films and episodes stopped", "damaged places where films and episodes stopped", WatchFile.serializer()) { WatchProgress.clean(it, System.currentTimeMillis()) },
        "youtube_playlists.json" to Kind("YouTube playlist places", "damaged YouTube playlist places", spots),
        "secrets.json" to Kind("keys", "damaged keys", SecretsStore.Secrets.serializer()) { s ->
            val pin = s.pin?.takeIf { it.isNotEmpty() }
            if (pin != null && !PinAuth.isValidPin(pin)) null else s.copy(pin = pin)
        },
        "guide/overrides.json" to Kind("guide matches", "damaged guide matches", matches),
    )

    /** The backup's files ready to stage, or what is damaged in them. */
    sealed interface Prepared {
        class Ready(val files: Map<String, ByteArray>) : Prepared
        class Damaged(val message: String) : Prepared
    }

    /**
     * The PIN a restore leaves (M7, ADR-037 as amended): the TV's own when it has one, so a restore can
     * neither remove the PIN nor bring back an old one; otherwise the backup's. Every other key in the
     * backup's secrets.json is restored as it is. [files] are already prepared.
     */
    fun keepPin(files: Map<String, ByteArray>, currentPin: String?): Map<String, ByteArray> {
        val pin = currentPin?.takeIf { it.isNotEmpty() } ?: return files
        val secrets = files["secrets.json"] ?: return files
        val s = read.decodeFromString(SecretsStore.Secrets.serializer(), secrets.decodeToString())
        return files + ("secrets.json" to write.encodeToString(SecretsStore.Secrets.serializer(), s.copy(pin = pin)).toByteArray())
    }

    /**
     * A backup without settings.json still ends first run and leaves the page on (M7): the TV's own
     * [current] settings are staged with them, cleaned as a backup's would be, or the defaults when the
     * TV's cannot be read.
     */
    fun withSettings(files: Map<String, ByteArray>, current: ByteArray?): Map<String, ByteArray> {
        if ("settings.json" in files) return files
        val settings = kinds.getValue("settings.json")
        val own = current?.let(settings::prepare) ?: settings.prepare(write.encodeToString(AppSettings.serializer(), AppSettings()).toByteArray())!!
        return files + ("settings.json" to own)
    }

    /** Reads, checks and cleans each of [files] as its store would; the first that fails names the damage. */
    fun prepare(files: Map<String, ByteArray>): Prepared {
        val out = LinkedHashMap<String, ByteArray>()
        for ((name, bytes) in files) {
            val kind = kinds[name] ?: continue
            out[name] = kind.prepare(bytes) ?: return Prepared.Damaged("This backup contains ${kind.damaged}.")
        }
        return Prepared.Ready(out)
    }

    /** What, among the TV's own [files], its store could not read; null when all read. For export. */
    fun unreadable(files: Map<String, ByteArray>): String? =
        files.entries.firstNotNullOfOrNull { (name, bytes) -> kinds[name]?.takeIf { it.prepare(bytes) == null }?.noun }

    /** Counts of what [files] hold, for the page's summary. Only counts: never a password, key or address. */
    class Counts(
        val channels: Int,
        val filmChannels: Int,
        val subscriptions: Int,
        val filmResumePoints: Int,
        /** Films to resume in Full mode (watch_progress.json). */
        val filmPlaces: Int,
        /** Series to resume there: each once, on the episode it is on. */
        val seriesPlaces: Int,
        val youtubeResumePoints: Int,
        val guideMatches: Int,
        val hasPin: Boolean,
    )

    fun counts(files: Map<String, ByteArray>): Counts {
        fun <T> of(name: String, serializer: KSerializer<T>): T? =
            files[name]?.let { runCatching { read.decodeFromString(serializer, it.decodeToString()) }.getOrNull() }
        val lineup = of("channels.json", ChannelList.serializer())?.channels.orEmpty()
        return Counts(
            channels = lineup.size,
            filmChannels = lineup.count { it.type == SourceType.FILMS || it.type == SourceType.SERIES },
            subscriptions = of("providers.json", ProviderList.serializer())?.providers?.size ?: 0,
            filmResumePoints = of("queue_progress.json", QueuePlayback.ProgressFile.serializer())?.byChannel?.size ?: 0,
            filmPlaces = of("watch_progress.json", WatchFile.serializer())?.let { WatchProgress.resumable(it, CatalogType.FILM).count() } ?: 0,
            seriesPlaces = of("watch_progress.json", WatchFile.serializer())?.let { WatchProgress.resumable(it, CatalogType.SERIES).count() } ?: 0,
            youtubeResumePoints = of("youtube_playlists.json", spots)?.size ?: 0,
            guideMatches = of("guide/overrides.json", matches)?.size ?: 0,
            hasPin = !of("secrets.json", SecretsStore.Secrets.serializer())?.pin.isNullOrEmpty(),
        )
    }
}
