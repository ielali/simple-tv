package com.ielali.simpletv.data

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertTrue

/** The JVM exceptions Android's HTTP stack throws read as before (FetchErrors). */
class FetchErrorsJvmTest {

    @Test
    fun `jvm network exceptions read as before`() {
        assertTrue(FetchErrors.forNetwork(UnknownHostException("x")).contains("could not be found"))
        assertTrue(FetchErrors.forNetwork(SocketTimeoutException("x")).contains("did not answer in time"))
        assertTrue(FetchErrors.forNetwork(java.net.ConnectException("x")).contains("(ConnectException)"))
    }
}
