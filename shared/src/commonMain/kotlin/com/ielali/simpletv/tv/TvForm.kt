package com.ielali.simpletv.tv

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A field typed on the TV (F1). [secret]: shown as dots, and never read back by the phone. */
enum class FormField {
    ADDRESS, USERNAME, PASSWORD, FILTER;

    val secret: Boolean get() = this == PASSWORD

    /** The field's name in the page's API. */
    val key: String get() = name.lowercase()
}

/** The forms the TV types into (M7). Filter's keys stay Live TV's: only its phone half is here. */
enum class FormKind(val fields: List<FormField>) {
    ADD_SUBSCRIPTION(listOf(FormField.ADDRESS, FormField.USERNAME, FormField.PASSWORD)),
    FILTER(listOf(FormField.FILTER)),
}

/** Why what was typed could not be used, for the screen to say in the TV's language (board Run-wrong). */
enum class FormProblem(val field: FormField?) {
    ADDRESS_MISSING(FormField.ADDRESS),
    /** Not an address: no server name, spaces, or a scheme other than http(s). */
    ADDRESS_BAD(FormField.ADDRESS),
    /** A username without a password, or the other way round. */
    LOGIN_MISSING(FormField.USERNAME),
    /** The provider refused the username and password: the password is the one to type again (board Run-wrong). */
    LOGIN(FormField.PASSWORD),
    /** No server by that name, or nothing at that address. */
    ADDRESS(FormField.ADDRESS),
    UNREACHABLE(null),
    EXPIRED(null),
    /** The provider says the account is not active (banned, disabled). */
    ACCOUNT(null),
    /** A restore waits on the TV: nothing is added until it is done. */
    RESTORING(null),
    OTHER(null),
}

/**
 * The form on screen (boards Typing, Typing-filled, Run-wrong). [focus] is a field's index in
 * [FormKind.fields], or its size for Connect. [token] is the QR code's: it lets a phone fill this
 * form once, then a new one replaces it.
 */
data class TvFormState(
    val kind: FormKind,
    val token: String,
    val values: Map<FormField, String> = emptyMap(),
    val focus: Int = 0,
    val editing: Boolean = false,
    /** The phone filled it in, and nothing has been typed on the TV since. */
    val fromPhone: Boolean = false,
    /** Connect was chosen and the TV is trying what was typed. */
    val busy: Boolean = false,
    val problem: FormProblem? = null,
) {
    val onConnect: Boolean get() = focus == kind.fields.size
    fun value(f: FormField): String = values[f].orEmpty()
}

/**
 * One field as the phone sees it. A [secret] one's value is never sent, only whether it is [set]: the
 * password, and an address that carries more than its server (a playlist link's login, ADR-024).
 */
data class PhoneField(val field: FormField, val secret: Boolean, val value: String?, val set: Boolean)

data class PhoneForm(val kind: FormKind, val fields: List<PhoneField>)

enum class FillResult { FILLED, REFUSED, BUSY }

/**
 * Typing on the TV (M7, F1): the one form open on the TV, and its phone half. The remote moves
 * between the fields and Connect; OK on a field hands the keys to the system keyboard until Done or
 * BACK. A phone that scanned the QR code holds [TvFormState.token] and may read the form ([view],
 * secrets left out) and fill it once ([fill]); no token, no form. App-scoped: the setup page's
 * server and the screen share it. [submit] answers null when what was typed worked.
 */
class TvForm(
    private val scope: CoroutineScope,
    /** A new unguessable token (the app's secure random). */
    private val newToken: () -> String,
    private val submit: suspend (FormKind, Map<FormField, String>) -> FormProblem?,
) {
    private val _state = MutableStateFlow<TvFormState?>(null)
    val state: StateFlow<TvFormState?> = _state.asStateFlow()

    /** The phone filled a form: its owner applies the values (Filter's sets the filter). On [scope]. */
    var filled: ((FormKind, Map<FormField, String>) -> Unit)? = null

    /** Connect worked and the form closed. */
    var done: ((FormKind) -> Unit)? = null

    /** Counts openings: an answer to a form that has since closed, or opened again, is dropped. */
    private var session = 0

    /** Connect's try: BACK cancels it, so nothing is saved for a form already closed. */
    private var trying: Job? = null

    val isOpen: Boolean get() = _state.value != null

    /** Whether the form's screen has the remote: open and not Live TV's filter. */
    val hasKeys: Boolean get() = _state.value?.kind?.let { it != FormKind.FILTER } == true

    /** Whether the system keyboard has the keys: OK is the field's then, not the shell's. */
    val typing: Boolean get() = _state.value?.let { it.editing && it.kind != FormKind.FILTER } == true

    fun open(kind: FormKind, values: Map<FormField, String> = emptyMap()) {
        session++
        _state.value = TvFormState(kind, newToken(), values.filterKeys { it in kind.fields })
    }

    fun close() {
        session++
        trying?.cancel()
        trying = null
        _state.value = null
    }

    /** A remote key while [hasKeys]: true when the form took it. Keys Telly has no name for go on (A1). */
    fun onKey(key: RemoteKey?, repeat: Boolean = false): Boolean {
        val s = _state.value ?: return false
        if (s.kind == FormKind.FILTER || key == null) return false
        // Every change below is made on the state as it is then, not on [s]: a phone's fill landing
        // meanwhile (another thread) is kept, and its used token never comes back.
        if (s.editing) {
            // The system keyboard and the field have every key but BACK, which ends the typing.
            if (key != RemoteKey.BACK && key != RemoteKey.ESCAPE) return false
            if (!repeat) _state.update { c -> c?.copy(editing = false) }
            return true
        }
        if (repeat && key != RemoteKey.UP && key != RemoteKey.DOWN) return true
        when (key) {
            RemoteKey.UP -> _state.update { c -> if (c == null || c.busy) c else c.copy(focus = (c.focus - 1).coerceAtLeast(0)) }
            RemoteKey.DOWN -> _state.update { c -> if (c == null || c.busy) c else c.copy(focus = (c.focus + 1).coerceAtMost(c.kind.fields.size)) }
            RemoteKey.OK -> if (s.onConnect) connect() else _state.update { c -> if (c == null || c.busy || c.onConnect) c else c.copy(editing = true) }
            // BACK also stops a Connect being tried: nothing is saved for a form that closed.
            RemoteKey.BACK, RemoteKey.ESCAPE -> close()
            // Number keys and the rest tune or open nothing while the form is open.
            else -> Unit
        }
        return true
    }

    /** The system keyboard's text for the field being typed. */
    fun type(text: String) {
        _state.update { s ->
            if (s == null || !s.editing || s.onConnect) s
            else s.copy(values = s.values + (s.kind.fields[s.focus] to text.take(MAX_LENGTH)), fromPhone = false, problem = null)
        }
    }

    /** The keyboard's Done: typing ends and focus moves to the next field, or Connect after the last. */
    fun doneTyping() {
        _state.update { s -> if (s == null || !s.editing) s else s.copy(editing = false, focus = (s.focus + 1).coerceAtMost(s.kind.fields.size)) }
    }

    /** A touch on field [i] (or TalkBack's activate): focus there, typing. */
    fun tapField(i: Int) {
        _state.update { s -> if (s == null || s.busy || i !in s.kind.fields.indices) s else s.copy(focus = i, editing = true) }
    }

    /** A touch on Connect. */
    fun tapConnect() {
        _state.update { c -> if (c == null || c.busy) c else c.copy(focus = c.kind.fields.size, editing = false) }
        connect()
    }

    private fun connect() {
        // What is tried is what the form holds as Connect is chosen, taken in the same change that
        // marks it busy: a phone's fill either lands before (and is tried) or is refused as BUSY.
        var started: TvFormState? = null
        _state.update { c ->
            started = null
            when {
                c == null || c.busy -> c
                missing(c) != null -> missing(c)!!.let { m -> c.copy(problem = m, focus = c.kind.fields.indexOf(m.field).coerceAtLeast(0)) }
                else -> c.copy(busy = true, problem = null).also { started = it }
            }
        }
        val s = started ?: return
        val asked = session
        trying = scope.launch {
            val problem = try {
                submit(s.kind, s.values)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FormProblem.OTHER
            }
            if (asked != session) return@launch
            trying = null
            if (problem == null) {
                close()
                done?.invoke(s.kind)
            } else {
                _state.update { c ->
                    c?.copy(busy = false, problem = problem, fromPhone = false, focus = problem.field?.let { s.kind.fields.indexOf(it) }?.takeIf { it >= 0 } ?: c.focus)
                }
            }
        }
    }

    /** What must be there before anything is tried. */
    private fun missing(s: TvFormState): FormProblem? = when (s.kind) {
        FormKind.ADD_SUBSCRIPTION -> if (s.value(FormField.ADDRESS).isBlank()) FormProblem.ADDRESS_MISSING else null
        FormKind.FILTER -> null
    }

    /** The open form as the phone holding [token] may see it; null for any other token. */
    fun view(token: String): PhoneForm? {
        val s = _state.value?.takeIf { sameToken(it.token, token) } ?: return null
        return PhoneForm(
            s.kind,
            s.kind.fields.map { f ->
                val hidden = hidden(f, s.value(f))
                PhoneField(f, hidden, if (hidden) null else s.value(f), s.value(f).isNotEmpty())
            },
        )
    }

    /**
     * The phone sends the form (Typing-filled). Only the open form's own fields are taken, each cut to
     * [MAX_LENGTH]; a blank secret (one the phone was not shown) keeps what the TV has. The token is
     * used up: a new one replaces it.
     */
    fun fill(token: String, values: Map<String, String>): FillResult {
        val fresh = newToken()
        var result = FillResult.REFUSED
        var applied: Pair<FormKind, Map<FormField, String>>? = null
        _state.update { s ->
            // The change may be tried again (another change landed first): nothing from a try that lost stays.
            applied = null
            when {
                s == null || !sameToken(s.token, token) -> { result = FillResult.REFUSED; s }
                s.busy -> { result = FillResult.BUSY; s }
                else -> {
                    val got = s.kind.fields.mapNotNull { f ->
                        val v = values[f.key] ?: return@mapNotNull null
                        val clean = (if (f.secret) v else v.trim()).take(MAX_LENGTH)
                        if (clean.isEmpty() && hidden(f, s.value(f))) null else f to clean
                    }.toMap()
                    result = FillResult.FILLED
                    applied = s.kind to (s.values + got)
                    s.copy(
                        values = s.values + got, token = fresh, fromPhone = true, editing = false,
                        focus = s.kind.fields.size, problem = null,
                    )
                }
            }
        }
        applied?.let { (kind, v) -> scope.launch { filled?.invoke(kind, v) } }
        return result
    }

    private fun sameToken(a: String, b: String): Boolean {
        if (a.isEmpty() || a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    companion object {
        /** The longest value a field keeps: room for any playlist link. */
        const val MAX_LENGTH = 2048

        /**
         * Whether the phone may not be shown [value] of [f]: a password, or an address with more than
         * its scheme, server and port (a login before the server, a path, a query), since a playlist
         * link carries the account's password (ADR-024: the page never gets one back).
         */
        fun hidden(f: FormField, value: String): Boolean = when (f) {
            FormField.PASSWORD -> true
            FormField.ADDRESS -> {
                val rest = value.trim().substringAfter("://", value.trim()).removeSuffix("/")
                rest.any { it == '/' || it == '@' || it == '?' || it == '#' || it == '\\' }
            }
            else -> false
        }
    }
}
