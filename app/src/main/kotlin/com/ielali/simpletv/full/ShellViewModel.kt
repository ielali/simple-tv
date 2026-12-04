package com.ielali.simpletv.full

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ielali.simpletv.SimpleTvApp
import com.ielali.simpletv.data.Channel
import com.ielali.simpletv.data.NowNext
import com.ielali.simpletv.tv.LiveChannel
import com.ielali.simpletv.tv.LiveController
import com.ielali.simpletv.tv.ShellController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps Full mode's shell (the open tab, focus, the TV mode dialog) and Live TV across a language
 * change's recreation.
 */
class ShellViewModel(app: Application) : AndroidViewModel(app) {
    private val tv = app as SimpleTvApp

    val catalog = LiveCatalog(
        lineup = { tv.channels.current().channels },
        save = tv.channels::update,
        providers = tv.providers,
        catalogs = tv.catalogs,
        logo = { ch -> tv.logos.found.value[ch.id]?.takeIf { !it.off }?.url },
        choices = { tv.settings.current().categoryChoices },
    )
    val live = LiveController(viewModelScope, catalog)
    val shell = ShellController(live)

    /** The key of a channel Live TV was asked to play but cannot (gone from the catalog, no address). */
    val unplayable = MutableStateFlow<String?>(null)

    /** Bumped when the guide changes, so now and next are read again. */
    val guideVersion: StateFlow<Int> = tv.guide.version

    init {
        // Full mode starts on the channel Simple mode was on.
        live.startOn(tv.tv.current.value?.id)
        viewModelScope.launch {
            tv.channels.channels.map { it.channels }.distinctUntilChanged().collect { live.refreshMine() }
        }
        viewModelScope.launch {
            // The page shows or hides a category (F4): the TV's lists follow without a restart.
            tv.settings.settings.map { it.categoryChoices }.distinctUntilChanged().drop(1).collect { live.refreshCategories() }
        }
    }

    /** Now and next for a My channels entry; other channels have none in M3 (the guide grid is M6). */
    fun nowNext(ch: LiveChannel?): NowNext? {
        val id = ch?.lineupId ?: return null
        val lineup: Channel = tv.channels.current().channels.firstOrNull { it.id == id } ?: return null
        return tv.guide.nowNext(lineup)
    }

    /** Asks the provider for a lineup channel's now and next when what the TV has is old. */
    fun touchGuide(ch: LiveChannel?) {
        val id = ch?.lineupId ?: return
        val lineup = tv.channels.current().channels.firstOrNull { it.id == id } ?: return
        viewModelScope.launch { runCatching { tv.guide.touch(lineup) } }
    }
}
