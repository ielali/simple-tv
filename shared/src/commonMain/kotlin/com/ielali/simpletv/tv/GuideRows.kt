package com.ielali.simpletv.tv

import com.ielali.simpletv.data.GuideMatch

/** Which guide channels a Guide row reads (M6), first with programmes wins. */
object GuideRows {
    /**
     * YouTube and film or series channels have no guide. A My channels entry reads what its banner
     * reads ([lineupKeys], by lineup id: GuidePlan.gridKeys over its match, manual choice included),
     * also where it shows in a subscription's category, so the two never disagree. A subscription's
     * own channel is matched by the name the provider sends, not the tidied one on screen.
     */
    fun keys(row: LiveChannel, lineupKeys: (String) -> List<String>, scoped: GuideMatch.Scoped?): List<String> = when {
        row.youtube || row.queue -> emptyList()
        row.lineupId != null -> lineupKeys(row.lineupId)
        else -> listOfNotNull(scoped?.match(row.epgId, row.rawName ?: row.name, row.providerId))
    }
}
