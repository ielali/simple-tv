package com.ielali.simpletv.data

import com.ielali.simpletv.tv.FormProblem

/**
 * Add subscription typed on the TV (M7, boards Typing and Run-wrong), pure: what was typed becomes a
 * subscription's details, and the loader's answers become problems the TV says in its language.
 * A server with a username and password is Xtream Codes; an address alone is a playlist link.
 */
object SubscriptionForm {

    data class Details(val name: String, val kind: ProviderKind, val url: String, val username: String?, val password: String?)

    sealed interface Check {
        data class Ok(val details: Details) : Check
        data class Problem(val problem: FormProblem) : Check
    }

    fun check(address: String, username: String, password: String): Check {
        val typed = address.trim()
        if (typed.isEmpty()) return Check.Problem(FormProblem.ADDRESS_MISSING)
        // Typed with a remote, "http://" is the part most often left out.
        val url = if (SCHEME.containsMatchIn(typed)) typed else "http://$typed"
        val parts = if (url.any { it.isWhitespace() }) null else UriParts.parse(url)
        val host = parts?.host
        if (parts == null || host.isNullOrEmpty() || parts.scheme?.lowercase() !in setOf("http", "https")) {
            return Check.Problem(FormProblem.ADDRESS_BAD)
        }
        val user = username.trim()
        if (user.isEmpty() != password.isEmpty()) return Check.Problem(FormProblem.LOGIN_MISSING)
        val name = host.removePrefix("www.")
        return Check.Ok(
            if (user.isEmpty()) Details(name, ProviderKind.M3U, url, null, null)
            else Details(name, ProviderKind.XTREAM, url, user, password)
        )
    }

    /** The loader's caregiver-readable message (FetchErrors, ProviderLoader) as a problem the TV translates. */
    fun problemOf(message: String): FormProblem = when {
        message.startsWith("The provider refused the connection") -> FormProblem.LOGIN
        message.startsWith("The provider did not accept this username") -> FormProblem.LOGIN
        message.startsWith("Enter the username and password") -> FormProblem.LOGIN_MISSING
        message.startsWith("The provider does not offer a playlist at this address") -> FormProblem.ADDRESS
        message.startsWith("The server address could not be found") -> FormProblem.ADDRESS
        message.startsWith("The provider did not answer in time") -> FormProblem.UNREACHABLE
        message.startsWith("The provider could not be reached") -> FormProblem.UNREACHABLE
        message.startsWith("The provider's server had a problem") -> FormProblem.UNREACHABLE
        message.startsWith("This subscription has expired") -> FormProblem.EXPIRED
        message.startsWith("The provider says this account is") -> FormProblem.ACCOUNT
        else -> FormProblem.OTHER
    }

    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
}
