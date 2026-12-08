package com.ielali.simpletv.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * The TV's mode (ADR-033). Simple is the original product and what every existing install opens in
 * (S8); Full is the household player.
 */
@Serializable(with = TvModeSerializer::class)
enum class TvMode { SIMPLE, FULL }

/**
 * Reads a mode it does not know (a newer Telly's, a damaged file) as Simple. A plain enum would fail
 * the whole settings file, and settings.json would fall back to every default.
 */
object TvModeSerializer : KSerializer<TvMode> {
    override val descriptor = PrimitiveSerialDescriptor("com.ielali.simpletv.data.TvMode", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: TvMode) = encoder.encodeString(value.name)
    override fun deserialize(decoder: Decoder): TvMode {
        // In JSON, read the whole value whatever it is (null, a number, an object), so nothing is left
        // half-read to fail the rest of the file.
        val name = if (decoder is JsonDecoder) {
            (decoder.decodeJsonElement() as? JsonPrimitive)?.takeIf { it.isString }?.content
        } else runCatching { decoder.decodeString() }.getOrNull()
        return TvMode.entries.firstOrNull { it.name == name } ?: TvMode.SIMPLE
    }
}

/** What each mode means for the rest of the TV (S6, S7, F5). */
object ModeRules {
    /** The home guard runs only in Simple mode, and only when the household wants it (S7, F5). */
    fun guardWanted(s: AppSettings): Boolean = s.mode == TvMode.SIMPLE && s.guardEnabled

    /** Telly offers itself as the home screen only in Simple mode (F5). */
    fun offersHome(mode: TvMode): Boolean = mode == TvMode.SIMPLE

    /** Only Simple mode brings Telly up at boot: in Full mode it is an ordinary app (F5). */
    fun startsAtBoot(mode: TvMode): Boolean = mode == TvMode.SIMPLE

    /**
     * The settings a switch to [mode] saves. Entering Simple mode turns the setup page back on in the
     * same write (ADR-033): it is how a Simple mode TV is set up, and two writes could leave it off.
     */
    fun withMode(s: AppSettings, mode: TvMode): AppSettings =
        if (mode == TvMode.SIMPLE) s.copy(mode = mode, pageServer = true) else s.copy(mode = mode)

    /** Whether the setup page runs: always in Simple mode, in Full mode as the household chose (M7). */
    fun pageRuns(s: AppSettings): Boolean = s.mode == TvMode.SIMPLE || s.pageServer

    /**
     * Why the page cannot be turned [on] or off now, or null when it can. Off only in Full mode: in
     * Simple mode it is the only way to set the TV up. Not while a restore waits either way: its
     * progress and Cancel are on the page, and the restore turns it on itself (Q6).
     */
    fun pageSwitch(mode: TvMode, on: Boolean, restorePending: Boolean): PageRefusal? = when {
        restorePending -> PageRefusal.RESTORING
        !on && mode == TvMode.SIMPLE -> PageRefusal.SIMPLE
        else -> null
    }
}

/** Why the setup page's switch was refused. */
/** Why the page was not turned on or off: Simple mode keeps it, a restore waits, or it failed (a full disk, a port taken). */
enum class PageRefusal { SIMPLE, RESTORING, FAILED }

/** The platform's side of a mode switch. Each step reports whether it worked; none throws but [save]. */
interface ModeEffects {
    /** The settings as saved now. */
    fun current(): AppSettings

    /** Writes the mode to settings.json, as [ModeRules.withMode] says, and returns the saved settings. */
    suspend fun save(mode: TvMode): AppSettings

    /** Turns the setup page's server on (S6); a switch to Simple mode has saved it on ([ModeRules.withMode]). */
    fun serverOn(): Boolean

    /** Offers Telly as a home screen, or stops offering it (F5). */
    fun offerHome(offered: Boolean): Boolean

    /** Switches the home guard to [wanted]; true when Android now matches, or when there is no guard. */
    fun applyGuard(wanted: Boolean): Boolean

    /** At start: turns a wanted guard back on, leaves an unwanted one as it is. */
    fun ensureGuard(wanted: Boolean)

    /** Puts Telly's screen in front of whatever app is showing. */
    fun bringForward()
}

/** How a switch went. [mode] is the mode the TV is in afterwards. */
data class ModeResult(
    val mode: TvMode,
    val saved: Boolean,
    val homeOk: Boolean = false,
    val guardOk: Boolean = false,
    val serverOk: Boolean = false,
)

/**
 * Switches the TV between modes, one switch at a time (ADR-033).
 *
 * The mode is saved first, so a step that fails leaves the TV in the new mode with that step to put
 * right at the next start ([reconcile]), never half in the old one. To Full: Telly comes to the front
 * (a channel may be playing in the YouTube app, where without the guard BACK would browse YouTube
 * itself), while the guard can still start it; then the guard goes off and Telly stops offering itself
 * as the home screen. To Simple: the page's server comes on (it is how
 * Simple mode is set up), Telly offers itself as the home screen again, the guard goes back to the
 * household's choice, and Telly comes to the front so the viewer sees their channel.
 */
class ModeSwitcher(private val effects: ModeEffects) {
    private val lock = Mutex()

    suspend fun switchTo(target: TvMode): ModeResult = lock.withLock {
        val current = effects.current()
        val saved = runCatching { effects.save(target) }.getOrNull()
            ?: return@withLock ModeResult(current.mode, saved = false)
        when (target) {
            TvMode.FULL -> {
                if (current.mode != TvMode.FULL) effects.bringForward()
                val guardOk = effects.applyGuard(false)
                val homeOk = effects.offerHome(false)
                ModeResult(TvMode.FULL, saved = true, homeOk = homeOk, guardOk = guardOk, serverOk = true)
            }
            TvMode.SIMPLE -> {
                val serverOk = effects.serverOn()
                val homeOk = effects.offerHome(true)
                val guardOk = effects.applyGuard(ModeRules.guardWanted(saved))
                if (current.mode != TvMode.SIMPLE) effects.bringForward()
                ModeResult(TvMode.SIMPLE, saved = true, homeOk = homeOk, guardOk = guardOk, serverOk = serverOk)
            }
        }
    }

    /**
     * After the household turns the guard on or off on the page: the guard follows the saved choice
     * and mode, under the same lock as a switch, so the two cannot leave it in the other's state.
     */
    suspend fun syncGuard(): Boolean = lock.withLock { effects.applyGuard(ModeRules.guardWanted(effects.current())) }

    /**
     * At start: the home screen and the guard follow the saved mode, whatever put it there (a switch
     * cut short, a restored backup). Simple mode only repairs a wanted guard, as before M3 (S8).
     */
    fun reconcile(s: AppSettings) {
        effects.offerHome(ModeRules.offersHome(s.mode))
        if (s.mode == TvMode.SIMPLE) effects.ensureGuard(s.guardEnabled) else effects.applyGuard(false)
    }
}
