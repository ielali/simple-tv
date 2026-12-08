package com.ielali.simpletv.data

import kotlinx.serialization.Serializable

/**
 * Categories recognised as adult by their name (F4, plan Q4): the page's old rule (which missed "Adults"), now the one rule the
 * TV and the page share, plus Arabic. Character classes are spelled out (ASCII digits, Arabic-Indic ١٨),
 * since `\s` and `\d` differ between the TV and the JVM (CLAUDE.md).
 */
object AdultNames {
    /** Spaces as the page's `\s` sees them, so both sides agree on "18 +" with any space between. */
    private const val SP = "[ \\t\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]*"
    /** Neither a letter nor a digit next to the words, so "Sussex" and "XXXL" are not adult. */
    private const val EDGE = "a-z0-9\\u0660-\\u0669\\u06F0-\\u06F9"
    /** No digit on the number's open side of an age, so "2018+" and "+180" are not ages; "18+HD" is. */
    private const val DIGITS = "0-9\\u0660-\\u0669\\u06F0-\\u06F9"
    private val WORDS = Regex("(^|[^$EDGE])(adults?|xxx|porn|erotic|for adults)([^$EDGE]|$)")
    private val AGE = Regex("(^|[^$DIGITS])(18|١٨)$SP\\+|\\+$SP(18|١٨)([^$DIGITS]|$)")
    private val ARABIC_WORDS = listOf("للكبار", "كبار فقط") // للكبار, كبار فقط

    fun isAdult(name: String): Boolean {
        val n = name.lowercase()
        return WORDS.containsMatchIn(n) || AGE.containsMatchIn(n) || ARABIC_WORDS.any { it in n }
    }
}

/**
 * The page's choices of which categories show on the TV, per subscription and kind (`"<provider>/<TYPE>"`),
 * category name to shown. Only choices that differ from the name rule are kept. Lives in settings.json, so
 * a backup carries it; the settings PUT never writes it (SettingsMerge), only its own route.
 */
@Serializable
data class CategoryChoices(val lists: Map<String, Map<String, Boolean>> = emptyMap())

object CategoryVisibility {
    const val MAX_LISTS = 200
    const val MAX_PER_LIST = 5_000

    fun key(provider: String, type: CatalogType) = "$provider/${type.name}"

    /** Whether [group] is hidden on the TV: the page's choice, else the name rule (F4). */
    fun hidden(choices: CategoryChoices, provider: String, type: CatalogType, group: String): Boolean =
        choices.lists[key(provider, type)]?.get(group)?.let { !it } ?: AdultNames.isAdult(group)

    /**
     * Whether [choose] can keep all of this change within the caps; past them the route refuses
     * the change, so the page never confirms a choice the TV dropped.
     */
    fun fits(choices: CategoryChoices, provider: String, type: CatalogType, groups: List<String>, shown: Boolean): Boolean {
        val k = key(provider, type)
        val list = choices.lists[k].orEmpty().toMutableMap()
        for (g in groups) if (shown == AdultNames.isAdult(g)) list[g] = shown else list.remove(g)
        val lists = choices.lists.size + if (k !in choices.lists && list.isNotEmpty()) 1 else 0
        return list.size <= MAX_PER_LIST && lists <= MAX_LISTS
    }

    /** One category as the page's "Categories on the TV" lists it. */
    @Serializable
    data class Row(val id: String, val name: String, val count: Int, val adult: Boolean, val shown: Boolean)

    /** The page's view of one subscription's categories of one kind; [loaded] false before its first download. */
    @Serializable
    data class View(val type: String, val loaded: Boolean, val shown: Int, val total: Int, val categories: List<Row>)

    fun view(categories: List<CatalogQuery.Category>?, choices: CategoryChoices, provider: String, type: CatalogType): View {
        val rows = categories.orEmpty().map { c -> Row(c.id, c.name, c.count, AdultNames.isAdult(c.id), !hidden(choices, provider, type, c.id)) }
        return View(type.name.lowercase(), categories != null, rows.count { it.shown }, rows.size, rows)
    }

    /**
     * Shown of all, over every subscription's [views] ("112 of 118 shown", M7), or null while any of
     * them is still downloading: a part would read as the whole.
     */
    fun totals(views: List<View>): Pair<Int, Int>? =
        if (views.isEmpty() || views.any { !it.loaded }) null else views.sumOf { it.shown } to views.sumOf { it.total }

    /** The page shows ([shown] true) or hides these categories; a choice equal to the rule is dropped. */
    fun choose(choices: CategoryChoices, provider: String, type: CatalogType, groups: List<String>, shown: Boolean): CategoryChoices {
        val k = key(provider, type)
        val list = choices.lists[k].orEmpty().toMutableMap()
        for (g in groups) if (shown == AdultNames.isAdult(g)) list[g] = shown else list.remove(g)
        val lists = if (list.isEmpty()) choices.lists - k else choices.lists + (k to list)
        return sanitize(CategoryChoices(lists))
    }

    /**
     * The categories the TV lists, in the order given, and whether any were left out. Nothing is left
     * out once the PIN has shown hidden categories for the session ([revealed], slice 3).
     */
    fun <T> visible(categories: List<T>, name: (T) -> String, choices: CategoryChoices, provider: String, type: CatalogType, revealed: Boolean): Pair<List<T>, Boolean> {
        if (revealed) return categories to false
        val shown = categories.filterNot { hidden(choices, provider, type, name(it)) }
        return shown to (shown.size < categories.size)
    }

    /** A subscription removed: its choices go with it. */
    fun forget(choices: CategoryChoices, provider: String): CategoryChoices =
        CategoryChoices(choices.lists.filterKeys { !it.startsWith("$provider/") })

    fun sanitize(choices: CategoryChoices): CategoryChoices = CategoryChoices(
        choices.lists.entries.filter { it.key.isNotBlank() && it.value.isNotEmpty() }.take(MAX_LISTS)
            .associate { (k, v) -> k to v.entries.take(MAX_PER_LIST).associate { it.key to it.value } },
    )
}
