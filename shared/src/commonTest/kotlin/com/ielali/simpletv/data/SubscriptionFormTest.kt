package com.ielali.simpletv.data

import com.ielali.simpletv.tv.FormProblem
import kotlin.test.Test
import kotlin.test.assertEquals

class SubscriptionFormTest {

    private fun ok(address: String, user: String = "", pass: String = "") =
        SubscriptionForm.check(address, user, pass) as SubscriptionForm.Check.Ok

    private fun problem(address: String, user: String = "", pass: String = "") =
        (SubscriptionForm.check(address, user, pass) as SubscriptionForm.Check.Problem).problem

    @Test fun `a server with a login is Xtream Codes named after its host`() {
        val d = ok("http://tv.harbour.example:8080", "household", "secret").details
        assertEquals(ProviderKind.XTREAM, d.kind)
        assertEquals("tv.harbour.example", d.name)
        assertEquals("http://tv.harbour.example:8080", d.url)
        assertEquals("household", d.username)
        assertEquals("secret", d.password)
    }

    @Test fun `an address alone is a playlist link`() {
        val d = ok("https://www.example.com/get.php?x=1").details
        assertEquals(ProviderKind.M3U, d.kind)
        assertEquals("example.com", d.name)
        assertEquals(null, d.username)
    }

    @Test fun `an address typed without http gets it`() {
        assertEquals("http://tv.example", ok("tv.example", "u", "p").details.url)
        assertEquals("http://tv.example", ok("  tv.example  ", "u", "p").details.url)
    }

    @Test fun `the username is trimmed and the password kept as typed`() {
        val d = ok("http://tv.example", " u ", " p ").details
        assertEquals("u", d.username)
        assertEquals(" p ", d.password)
    }

    @Test fun `what cannot be used is named`() {
        assertEquals(FormProblem.ADDRESS_MISSING, problem("  "))
        assertEquals(FormProblem.ADDRESS_BAD, problem("http://"))
        assertEquals(FormProblem.ADDRESS_BAD, problem("tv example"))
        assertEquals(FormProblem.ADDRESS_BAD, problem("ftp://tv.example"))
        assertEquals(FormProblem.LOGIN_MISSING, problem("http://tv.example", "u", ""))
        assertEquals(FormProblem.LOGIN_MISSING, problem("http://tv.example", "", "p"))
    }

    @Test fun `the loader's messages become a problem the TV can translate`() {
        assertEquals(FormProblem.LOGIN, SubscriptionForm.problemOf(FetchErrors.forHttp(401)))
        assertEquals(FormProblem.LOGIN, SubscriptionForm.problemOf(FetchErrors.forHttp(403)))
        assertEquals(FormProblem.ADDRESS, SubscriptionForm.problemOf(FetchErrors.forHttp(404)))
        assertEquals(FormProblem.UNREACHABLE, SubscriptionForm.problemOf(FetchErrors.forHttp(503)))
        assertEquals(FormProblem.ADDRESS, SubscriptionForm.problemOf(FetchErrors.forNetwork(HostNotFoundException("x"))))
        assertEquals(FormProblem.UNREACHABLE, SubscriptionForm.problemOf(FetchErrors.forNetwork(TimedOutException("x"))))
        assertEquals(FormProblem.UNREACHABLE, SubscriptionForm.problemOf(FetchErrors.forNetwork(okio.IOException("x"))))
        val refused = ProviderLoader.accountProblem(XtreamApi.Account(authenticated = false, status = null, expiresAt = null, maxConnections = null, activeConnections = null, formats = emptyList()))
        assertEquals(FormProblem.LOGIN, SubscriptionForm.problemOf(refused!!))
        val expired = ProviderLoader.accountProblem(XtreamApi.Account(authenticated = true, status = "Active", expiresAt = 1, maxConnections = null, activeConnections = null, formats = emptyList()), nowEpochSeconds = 100)
        assertEquals(FormProblem.EXPIRED, SubscriptionForm.problemOf(expired!!))
        val banned = ProviderLoader.accountProblem(XtreamApi.Account(authenticated = true, status = "Banned", expiresAt = null, maxConnections = null, activeConnections = null, formats = emptyList()))
        assertEquals(FormProblem.ACCOUNT, SubscriptionForm.problemOf(banned!!))
        assertEquals(FormProblem.OTHER, SubscriptionForm.problemOf("The channel list could not be downloaded."))
    }
}
