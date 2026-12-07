package com.ielali.simpletv.tv

import com.ielali.simpletv.data.GuideMatch

/** Which guide channels a Guide row reads (M6), first with programmes wins. */
object GuideRows {
    /**
     * YouTube and film or series channels have no guide. A My channels entry reads what its banner
     * reads ([lineupKeys], by lineup id: GuidePlan.gridKeys over its match, manual choice included),
     * also where it shows in a subscription's category, so the two never disagree. A subscription's
     * own channel is matched by the name the provider sends, not the tidied one on screen; then the
     * provider's short guide for it ([short], once the Guide has fetched one: M6 slice 5), so the XMLTV
     * guides come first for it as they do for the page's catalog (ADR-020).
     */
    fun keys(
        row: LiveChannel,
        lineupKeys: (String) -> List<String>,
        scoped: GuideMatch.Scoped?,
        short: (LiveChannel) -> String? = { null },
    ): List<String> = when {
        row.youtube || row.queue -> emptyList()
        row.lineupId != null -> lineupKeys(row.lineupId)
        else -> scoped?.matches(row.epgId, row.rawName ?: row.name, row.providerId).orEmpty() + listOfNotNull(short(row))
    }
}
