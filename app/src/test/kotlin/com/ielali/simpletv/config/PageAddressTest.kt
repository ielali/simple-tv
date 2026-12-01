package com.ielali.simpletv.config

import com.ielali.simpletv.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class PageAddressTest {

    @Test
    fun `the page url carries the build's port`() {
        assertEquals("http://192.168.1.50:8081", PageAddress(8081, "telly-debug").url("192.168.1.50"))
        assertEquals("http://telly.local:8080", PageAddress(8080, "telly").url("telly.local"))
    }

    @Test
    fun `the name claim starts from the build's base and falls back to numbered names`() {
        val claim = PageAddress(8081, "telly-debug").claim()
        assertEquals("telly-debug.local", claim.name)
        claim.taken()
        assertEquals("telly-debug-2.local", claim.name)
        assertEquals("http://telly-debug-2.local:8081", PageAddress(8081, "telly-debug").url(claim.name!!))
    }

    @Test
    fun `debug and release builds serve the page on different ports and names (plan Q2)`() {
        // The move build is debuggable but stands in for the release app, so it keeps 8080 and telly.
        val expected = if (BuildConfig.BUILD_TYPE == "debug") PageAddress(8081, "telly-debug") else PageAddress(8080, "telly")
        assertEquals(expected, PageAddress.BUILD)
    }
}
