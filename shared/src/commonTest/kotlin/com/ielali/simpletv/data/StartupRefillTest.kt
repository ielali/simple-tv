package com.ielali.simpletv.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** After a start on a rebuilt database (ADR-038): catalogs back, then the guide, then kinds that failed. */
@OptIn(ExperimentalCoroutinesApi::class)
class StartupRefillTest {

    private class Rig {
        val log = mutableListOf<String>()
        val loaded = mutableSetOf<String>()
        /** Kinds each refresh leaves with no titles, per provider, in turn; null is a failed refresh. */
        val outcomes = mutableMapOf<String, ArrayDeque<Set<CatalogType>?>>()
        var providers = listOf("m3u", "xt")

        val refill = StartupRefill(
            providers = { providers },
            loaded = { it in loaded },
            refresh = { p ->
                log += "refresh $p"
                val q = outcomes[p]
                val r = if (q != null && q.isNotEmpty()) q.removeFirst() else emptySet()
                if (r != null) loaded += p
                r
            },
            guide = { log += "guide" },
        )
    }

    @Test
    fun `the guide is read once after the lost catalogs are back - so a playlist's own guide is known`() = runTest {
        val rig = Rig()
        rig.refill.run()
        assertEquals(listOf("refresh m3u", "refresh xt", "guide"), rig.log)
    }

    @Test
    fun `nothing lost - nothing read`() = runTest {
        val rig = Rig().apply { loaded += listOf("m3u", "xt") }
        rig.refill.run()
        assertEquals(emptyList<String>(), rig.log)
    }

    @Test
    fun `a subscription whose films failed with none saved is tried again every 10 minutes - a few times`() = runTest {
        val rig = Rig().apply {
            loaded += "m3u"
            outcomes["xt"] = ArrayDeque(listOf(setOf(CatalogType.FILM), setOf(CatalogType.FILM), emptySet()))
        }
        launch { rig.refill.run() }
        runCurrent()
        assertEquals(listOf("refresh xt", "guide"), rig.log)
        advanceTimeBy(StartupRefill.RETRY_MS - 1); runCurrent()
        assertEquals(2, rig.log.size, "not before 10 minutes")
        advanceTimeBy(1); runCurrent()
        assertEquals("refresh xt", rig.log.last())
        advanceTimeBy(StartupRefill.RETRY_MS); runCurrent()
        assertEquals(4, rig.log.size)
        // The third try filled the films: no more.
        advanceTimeBy(10 * StartupRefill.RETRY_MS); runCurrent()
        assertEquals(4, rig.log.size)
    }

    @Test
    fun `the tries stop after a few - and a failed refresh counts as missing`() = runTest {
        val rig = Rig().apply {
            loaded += "m3u"
            outcomes["xt"] = ArrayDeque(List(10) { null })
        }
        launch { rig.refill.run() }
        advanceTimeBy(20 * StartupRefill.RETRY_MS); runCurrent()
        assertEquals(1 + StartupRefill.RETRIES, rig.log.count { it == "refresh xt" })
        // A refresh that loaded nothing gives the guide nothing new to read.
        assertEquals(0, rig.log.count { it == "guide" })
    }

    @Test
    fun `a subscription removed meanwhile is not tried again`() = runTest {
        val rig = Rig().apply {
            loaded += "m3u"
            outcomes["xt"] = ArrayDeque(listOf(setOf(CatalogType.SERIES), setOf(CatalogType.SERIES)))
        }
        launch { rig.refill.run() }
        runCurrent()
        rig.providers = listOf("m3u")
        advanceTimeBy(5 * StartupRefill.RETRY_MS); runCurrent()
        assertEquals(1, rig.log.count { it == "refresh xt" })
    }
}
