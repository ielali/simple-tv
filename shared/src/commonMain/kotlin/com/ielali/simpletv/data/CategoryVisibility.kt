package com.ielali.simpletv.data

import kotlinx.serialization.Serializable

/**
 * Categories recognised as adult by their name (F4, plan Q4): the page's old rule (which missed "Adults"), now the one rule the
 * TV and the page share, plus Arabic. Character classes are spelled out (ASCII digits, Arabic-Indic ١٨),
 * since `\s` and `\d` differ between the TV and the JVM (CLAUDE.md).
 */
object AdultNames {
    private val LATIN = Regex("(^|[^a-z])(adults?|xxx|porn|erotic|18[ \t\u00A0]*\\+|\\+[ \t\u00A0]*18|for adults)([^a-z]|$)")
    private val ARABIC_AGE = Regex("١٨[ \t\u00A0]*\\+|\\+[ \t\u00A0]*١٨")
    private val ARABIC_WORDS = listOf("للكبار", "كبار فقط") // للكبار, كبار فقط

    fun isAdult(name: String): Boolean {
        val n = name.lowercase()
        return LATIN.containsMatchIn(n) || ARABIC_AGE.containsMatchIn(n) || ARABIC_WORDS.any { it in n }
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
