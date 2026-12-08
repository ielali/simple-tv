package com.ielali.simpletv.tv

import com.ielali.simpletv.data.MyChannelsEdit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A choice in a channel's options, or one of Home's hero buttons. [GUIDE]: "Open in guide" (M6, Q7). */
enum class ChannelOption { WATCH, ADD, MOVE, REMOVE, GUIDE, LIST }

/**
 * Board Options (a subscription's channel: Watch, Add to My channels) or Mine-options (a My channels
 * entry: Watch, Move, Remove). [nextNumber]: what an added channel becomes; [number]: a My channels
 * entry's own number, which rows outside My channels do not show (F3).
 */
data class OptionsDialog(
    val channel: LiveChannel,
    val items: List<ChannelOption>,
    val focus: Int,
    val nextNumber: Int,
    val number: Int? = null,
) {
    val focused: ChannelOption get() = items[focus]
}

/**
 * Board Mine-reorder: My channels in their new order, [numbers] the slots they take (the numbers stay
 * where they are; the channels move through them, plan Q2), [moving] the row being moved and [first]
 * the top row drawn.
 */
data class Reorder(val rows: List<LiveChannel>, val numbers: List<Int>, val moving: Int, val first: Int = 0, val from: Int = moving)

data class MineEditState(val options: OptionsDialog? = null, val reorder: Reorder? = null)

/**
 * Editing My channels with the remote (M4 slice 1). MENU on a channel opens its options; Move opens
 * the reorder list, where up and down move the row, OK keeps the order and BACK puts it back. Nothing
 * is saved before OK. Pure: [data] saves, and [changed] tells Live TV to read My channels again with
 * focus on the channel the key names (null: where it was).
 */
class MineEditor(
    private val scope: CoroutineScope,
    private val data: LiveData,
    private val mine: () -> List<LiveChannel>,
    private val watch: (LiveChannel) -> Unit,
    private val changed: suspend (focusKey: String?) -> Unit,
) {
    private val _state = MutableStateFlow(MineEditState())
    val state: StateFlow<MineEditState> = _state.asStateFlow()

    val isOpen: Boolean get() = _state.value.options != null || _state.value.reorder != null

    /**
     * Opens [ch]'s options; false when it has none (not a lineup entry, nor a subscription's channel).
     * [inMine]: chosen in My channels (Home's cards, its category, YouTube's), so Mine-options with Move.
     * A lineup entry met in a subscription's category gets the Options board instead, on Watch, with no
     * number (F3) and Remove in place of Add. Add is left out once the next number would pass 9999.
     * [watch]: where this dialog's Watch plays from (the Guide, M6); by default Live TV's.
     * [guide]: given (from Live TV), the dialog offers "Open in guide" just after Watch (M6, Q7); focus
     * stays on the choice it had without it.
     * [list]: given, the channel plays full screen (M7b, board Options over the video): no Watch, then
     * Open in guide (where given), Channel list, and Remove last; focus on the first choice.
     */
    fun open(
        ch: LiveChannel,
        inMine: Boolean = true,
        watch: ((LiveChannel) -> Unit)? = null,
        guide: ((LiveChannel) -> Unit)? = null,
        list: ((LiveChannel) -> Unit)? = null,
    ): Boolean {
        val numbers = mine().mapNotNull { it.number }
        val next = MyChannelsEdit.next(numbers)
        val dialog = when {
            ch.lineupId != null && inMine -> OptionsDialog(
                ch, listOf(ChannelOption.WATCH, ChannelOption.MOVE, ChannelOption.REMOVE), focus = 1, nextNumber = next,
                number = ch.number ?: mine().firstOrNull { it.lineupId == ch.lineupId }?.number,
            )
            ch.lineupId != null -> OptionsDialog(ch, listOf(ChannelOption.WATCH, ChannelOption.REMOVE), focus = 0, nextNumber = next)
            ch.providerId != null && ch.itemId != null -> {
                val items = listOf(ChannelOption.WATCH) + listOfNotNull(ChannelOption.ADD.takeIf { MyChannelsEdit.canAdd(numbers) })
                OptionsDialog(ch, items, focus = items.lastIndex, nextNumber = next)
            }
            else -> return false
        }
        val shown = if (list != null) {
            val own = dialog.items.filter { it == ChannelOption.ADD || it == ChannelOption.MOVE }
            val items = own + listOfNotNull(ChannelOption.GUIDE.takeIf { guide != null }, ChannelOption.LIST) +
                dialog.items.filter { it == ChannelOption.REMOVE }
            dialog.copy(items = items, focus = 0)
        } else if (guide == null) dialog else {
            val items = dialog.items.toMutableList().apply { add(1, ChannelOption.GUIDE) }
            dialog.copy(items = items, focus = items.indexOf(dialog.focused))
        }
        _state.value = MineEditState(options = shown)
        watchHere = watch
        guideHere = guide
        listHere = list
        return true
    }

    /** Where Watch plays from for the dialog open now: the Guide's own list (M6), else Live TV's. */
    private var watchHere: ((LiveChannel) -> Unit)? = null

    /** What "Open in guide" does for the dialog open now; null where it is not offered. */
    private var guideHere: ((LiveChannel) -> Unit)? = null

    /** Channel list, over full screen (M7b). */
    private var listHere: ((LiveChannel) -> Unit)? = null

    /** Adds [ch] to My channels (the hero's Add, the Options' Add). */
    fun add(ch: LiveChannel) {
        scope.launch {
            if (runCatching { data.add(ch) }.getOrNull() != null) changed(null)
        }
    }

    /**
     * A key while the options or the reorder list is open; they take every key but a number, which
     * closes them (a move not yet kept is dropped) and is left to tune My channels (F3, ADR-036).
     */
    fun onKey(key: RemoteKey, repeat: Boolean): Boolean {
        if (key.digit != null) { close(); return false }
        _state.value.reorder?.let { reorderKey(key, it, repeat); return true }
        val o = _state.value.options ?: return false
        when (key) {
            RemoteKey.UP -> _state.value = MineEditState(options = o.copy(focus = (o.focus - 1).coerceAtLeast(0)))
            RemoteKey.DOWN -> _state.value = MineEditState(options = o.copy(focus = (o.focus + 1).coerceAtMost(o.items.lastIndex)))
            RemoteKey.OK -> if (!repeat) choose(o)
            RemoteKey.BACK, RemoteKey.ESCAPE -> if (!repeat) close()
            else -> Unit
        }
        return true
    }

    fun close() { _state.value = MineEditState() }

    /** A tap or TalkBack's activate on an option. */
    fun chooseAt(i: Int) {
        val o = _state.value.options ?: return
        if (i in o.items.indices) choose(o.copy(focus = i))
    }

    private fun choose(o: OptionsDialog) {
        close()
        val ch = o.channel
        when (o.focused) {
            ChannelOption.WATCH -> (watchHere ?: watch)(ch)
            ChannelOption.GUIDE -> guideHere?.invoke(ch)
            ChannelOption.LIST -> listHere?.invoke(ch)
            ChannelOption.ADD -> add(ch)
            ChannelOption.REMOVE -> scope.launch { if (runCatching { data.remove(ch) }.isSuccess) changed(null) }
            ChannelOption.MOVE -> {
                val rows = mine()
                val at = rows.indexOfFirst { it.lineupId == ch.lineupId }
                if (at < 0) return
                val numbers = rows.mapNotNull { it.number }.sorted()
                _state.value = MineEditState(reorder = Reorder(rows, numbers, at, LiveController.window(at, 0, rows.size, VISIBLE_ROWS)))
            }
        }
    }

    private fun reorderKey(key: RemoteKey, r: Reorder, repeat: Boolean) {
        when (key) {
            RemoteKey.UP, RemoteKey.DOWN -> {
                val to = (r.moving + if (key == RemoteKey.DOWN) 1 else -1).coerceIn(0, r.rows.lastIndex)
                if (to == r.moving) return
                val rows = MyChannelsEdit.move(r.rows, r.moving, to)
                _state.value = MineEditState(reorder = r.copy(rows = rows, moving = to, first = LiveController.window(to, r.first, rows.size, VISIBLE_ROWS)))
            }
            RemoteKey.OK -> {
                if (repeat) return
                close()
                if (r.moving == r.from) return
                val moved = r.rows[r.moving]
                scope.launch {
                    if (runCatching { data.move(moved, r.rows.getOrNull(r.moving - 1)) }.isSuccess) changed(moved.key)
                }
            }
            RemoteKey.BACK, RemoteKey.ESCAPE -> if (!repeat) close()
            else -> Unit
        }
    }

    companion object {
        /** Rows the reorder list draws at once. */
        const val VISIBLE_ROWS = 6
    }
}
