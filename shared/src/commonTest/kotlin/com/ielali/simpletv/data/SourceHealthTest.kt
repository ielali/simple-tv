package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** How a subscription's last refresh went, as Live TV, Films and Series show it (M7b slice 2). */
class SourceHealthTest {

    private val ended = XtreamApi.Account(true, "Expired", 1_000L, null, null, emptyList())
    private val renewed = XtreamApi.Account(true, "Active", null, null, null, emptyList())

    @Test
    fun `a first failure that ends the subscription keeps its date`() {
        val s = CatalogStatus().record(RefreshRun(5_000_000, ok = false, message = "x"), null, ended, failure = RefreshFailure.ENDED)
        assertEquals(RefreshFailure.ENDED, s.failure)
        assertEquals(1_000L, s.expiresAt)
        assertEquals(SourceProblem(RefreshFailure.ENDED, lastGood = 0L, endedOn = 1_000_000L), s.problem())
    }

    @Test
    fun `an end by the provider's word with no date says no date`() {
        val banned = XtreamApi.Account(true, "Banned", null, null, null, emptyList())
        val s = CatalogStatus(expiresAt = 9_999_999_999L).record(RefreshRun(5_000, false), null, banned, failure = RefreshFailure.ENDED)
        assertNull(s.expiresAt)
        assertEquals(SourceProblem(RefreshFailure.ENDED, 0L, endedOn = null), s.problem())
    }

    @Test
    fun `an expiry date still to come is not an end date`() {
        val later = XtreamApi.Account(true, "Disabled", 9_000L, null, null, emptyList())
        val s = CatalogStatus().record(RefreshRun(1_000_000, false), null, later, failure = RefreshFailure.ENDED)
        assertNull(s.problem()?.endedOn)
    }

    @Test
    fun `renewed with no expiry clears the old date`() {
        val before = CatalogStatus().record(RefreshRun(5_000_000, false), null, ended, failure = RefreshFailure.ENDED)
        val after = before.record(RefreshRun(6_000_000, ok = true), null, renewed)
        assertNull(after.expiresAt)
        assertNull(after.failure)
        assertNull(after.problem())
    }

    @Test
    fun `a failure without an account keeps the date known`() {
        val before = CatalogStatus().record(RefreshRun(1, ok = true), null, ended.copy(status = "Active", expiresAt = 4_000_000_000L))
        val s = before.record(RefreshRun(2, false), null, null, failure = RefreshFailure.UNREACHABLE)
        assertEquals(4_000_000_000L, s.expiresAt)
        assertEquals(SourceProblem(RefreshFailure.UNREACHABLE, lastGood = 1, endedOn = null), s.problem())
    }

    @Test
    fun `refused and unreachable keep the last good update`() {
        val good = CatalogStatus().record(RefreshRun(100, ok = true), null, null)
        val refused = good.record(RefreshRun(200, false), null, null, failure = RefreshFailure.REFUSED)
        assertEquals(SourceProblem(RefreshFailure.REFUSED, lastGood = 100, endedOn = null), refused.problem())
    }

    @Test
    fun `a status written before the kinds counts as unreachable - never tried is no problem`() {
        assertEquals(RefreshFailure.UNREACHABLE, CatalogStatus(lastRefresh = 5, ok = false).problem()?.kind)
        assertNull(CatalogStatus().problem())
        assertNull(CatalogStatus(lastRefresh = 5, lastGood = 5).problem())
    }

    // Review fix 1: an end the provider confirmed holds through an outage; only an account in use lifts it.

    @Test
    fun `an outage after an end keeps it ended - with its date`() {
        val before = CatalogStatus().record(RefreshRun(5_000_000, false), null, ended, failure = RefreshFailure.ENDED)
        val s = before.record(RefreshRun(6_000_000, false), null, null, failure = RefreshFailure.UNREACHABLE)
        assertEquals(SourceProblem(RefreshFailure.ENDED, lastGood = 0L, endedOn = 1_000_000L), s.problem())
    }

    @Test
    fun `a refusal after an end does not lift it`() {
        val before = CatalogStatus().record(RefreshRun(5_000_000, false), null, ended, failure = RefreshFailure.ENDED)
        val refused = XtreamApi.Account(false, null, null, null, null, emptyList())
        val s = before.record(RefreshRun(6_000_000, false), null, refused, failure = RefreshFailure.REFUSED)
        assertEquals(RefreshFailure.ENDED, s.problem()?.kind)
    }

    @Test
    fun `an account in use lifts the end even when the channels then fail`() {
        val before = CatalogStatus().record(RefreshRun(5_000_000, false), null, ended, failure = RefreshFailure.ENDED)
        val s = before.record(RefreshRun(6_000_000, false), null, renewed, failure = RefreshFailure.UNREACHABLE)
        assertEquals(SourceProblem(RefreshFailure.UNREACHABLE, lastGood = 0L, endedOn = null), s.problem())
        assertNull(s.expiresAt)
    }

    @Test
    fun `an end written before the flag still holds through an outage`() {
        val old = CatalogStatus(lastRefresh = 5_000_000, ok = false, failure = RefreshFailure.ENDED)
        assertEquals(RefreshFailure.ENDED, old.record(RefreshRun(6_000_000, false), null, null).problem()?.kind)
    }
}
