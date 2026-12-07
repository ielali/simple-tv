package com.ielali.simpletv.data

/**
 * Whether this TV has been through first run (ADR-033, M7). Decided once, at the first start of a
 * build that knows about first run, and saved as `firstRunDone` in settings.json: an install that
 * already holds any of the household's files (the ones a backup carries), or that was updated over
 * an earlier build, is an existing install and never sees first run (S8); only a new install with an
 * empty data folder gets it. Reading the TV's contents again later
 * would end a first run cut short as soon as its subscription was saved, so the saved answer wins.
 */
object FirstRun {

    /** True when any of the household's files exists; [exists] is asked by name, as `Backup.FILES` spells them. */
    fun householdFound(exists: (String) -> Boolean): Boolean = Backup.FILES.any(exists)

    /** An existing install: one with the household's files, or one updated over an earlier build, even empty. */
    fun existingInstall(householdFound: Boolean, updated: Boolean): Boolean = householdFound || updated

    /** The answer to save now, or null when one is already saved. */
    fun decide(saved: Boolean?, householdFound: Boolean): Boolean? = if (saved == null) householdFound else null

    /** settings.json as "Erase everything" leaves it: an erased TV starts as new, with first run. */
    const val ERASED_SETTINGS = """{"firstRunDone":false}"""

    /** Whether first run is over, before and after the answer is saved. */
    fun isDone(saved: Boolean?, householdFound: Boolean): Boolean = saved ?: householdFound
}
