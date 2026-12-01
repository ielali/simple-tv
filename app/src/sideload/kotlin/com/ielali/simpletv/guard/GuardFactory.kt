package com.ielali.simpletv.guard

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** The sideload build carries the home guard (ADR-033, S7). */
object GuardFactory {
    fun create(context: Context): Guard = HomeGuard(context.applicationContext)
}

/** The accessibility-service guard: [HomeGuardService], switched on through [GuardSetup]. */
class HomeGuard(private val context: Context) : Guard {

    /** The remembered look of YouTube's account screen; the service compares the screen with it. */
    val pickerReference = PickerReferenceStore(context)

    override val available = true
    override fun isServiceEnabled() = GuardSetup.isServiceEnabled(context)
    override fun canSelfManage() = GuardSetup.canSelfManage(context)
    override fun apply(enabled: Boolean) = GuardSetup.apply(context, enabled)
    override fun ensureEnabledIfWanted(wanted: Boolean) = GuardSetup.ensureEnabledIfWanted(context, wanted)

    override fun picker() = PickerStatus(
        lastActionAt = YouTubeScreenLog.snapshot.lastActionAt,
        lastAction = YouTubeScreenLog.snapshot.lastAction,
        learnedAt = pickerReference.current().savedAt,
        supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
    )

    override suspend fun rememberPicker(): RememberResult {
        val service = GuardBridge.service
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return RememberResult.NEEDS_ANDROID_13
        if (service == null) return RememberResult.NOT_RUNNING
        val shot = withContext(Dispatchers.Main) { service.captureFingerprint() }
        return when {
            shot == null -> RememberResult.NO_CAPTURE
            ScreenFingerprint.isBlank(shot) -> RememberResult.BLANK
            else -> {
                pickerReference.save(shot, System.currentTimeMillis())
                RememberResult.SAVED
            }
        }
    }

    override suspend fun forgetPicker() { pickerReference.clear() }

    override fun youtubeScreen(): JsonElement = json.encodeToJsonElement(YouTubeScreenLog.Snapshot.serializer(), YouTubeScreenLog.snapshot)

    private companion object {
        /** As the config server writes its answers. */
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    }
}
