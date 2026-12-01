package com.ielali.simpletv.config

import com.ielali.simpletv.BuildConfig

/**
 * Where this build serves the config page: its port, and the base of its .local name (ADR-032).
 * Release uses 8080 and telly.local; debug uses 8081 and telly-debug.local, so a debug install
 * beside the release one on the same TV (issue #4, Q2) fights it for neither.
 */
data class PageAddress(val port: Int, val nameBase: String) {

    /** The page at [host], an IP address or a .local name. */
    fun url(host: String): String = "http://$host:$port"

    /** Picks this build's .local name, numbered when another device has it. */
    fun claim(): MdnsClaim = MdnsClaim(nameBase)

    companion object {
        /** This build's address, from the build type's BuildConfig fields. */
        val BUILD = PageAddress(BuildConfig.CONFIG_PORT, BuildConfig.PAGE_NAME)
    }
}
