package com.ielali.simpletv.tv

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvFormTest {

    private class Rig(val form: TvForm) {
        val submitted = mutableListOf<Map<FormField, String>>()
        var answer: CompletableDeferred<FormProblem?>? = null
        val filled = mutableListOf<Map<FormField, String>>()
        var done = 0
    }

    private fun TestScope.rig(): Rig {
        var n = 0
        lateinit var r: Rig
        val form = TvForm(
            scope = backgroundScope,
            newToken = { "token-${++n}" },
            submit = { _, values -> r.submitted += values; (r.answer ?: CompletableDeferred<FormProblem?>(null).also { it.complete(null) }).await() },
        )
        r = Rig(form)
        form.filled = { _, v -> r.filled += v }
        form.done = { r.done++ }
        return r
    }

    private fun TvForm.typeInto(field: Int, text: String) {
        while (state.value!!.focus > field) onKey(RemoteKey.UP)
        while (state.value!!.focus < field) onKey(RemoteKey.DOWN)
        onKey(RemoteKey.OK)
        type(text)
        doneTyping()
    }

    @Test fun `the form opens on its first field with a fresh token`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        val s = r.form.state.value!!
        assertEquals(0, s.focus)
        assertFalse(s.editing)
        assertEquals("token-1", s.token)
        assertEquals(listOf(FormField.ADDRESS, FormField.USERNAME, FormField.PASSWORD), s.kind.fields)
    }

    @Test fun `OK on a field types into it and Done moves to the next`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        assertTrue(r.form.onKey(RemoteKey.OK))
        assertTrue(r.form.state.value!!.editing)
        // While typing, the system keyboard and the field have the keys.
        assertFalse(r.form.onKey(RemoteKey.DOWN))
        r.form.type("http://tv.example")
        r.form.doneTyping()
        val s = r.form.state.value!!
        assertFalse(s.editing)
        assertEquals(1, s.focus)
        assertEquals("http://tv.example", s.values[FormField.ADDRESS])
    }

    @Test fun `BACK while typing keeps the text and stops typing`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        r.form.onKey(RemoteKey.OK)
        r.form.type("abc")
        assertTrue(r.form.onKey(RemoteKey.BACK))
        assertFalse(r.form.state.value!!.editing)
        assertEquals("abc", r.form.state.value!!.values[FormField.ADDRESS])
        // A second BACK cancels the form.
        r.form.onKey(RemoteKey.BACK)
        assertNull(r.form.state.value)
    }

    @Test fun `focus stops at Connect and at the first field`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        r.form.onKey(RemoteKey.UP)
        assertEquals(0, r.form.state.value!!.focus)
        repeat(6) { r.form.onKey(RemoteKey.DOWN) }
        assertTrue(r.form.state.value!!.onConnect)
    }

    @Test fun `number keys and other named keys stay with the form and volume does not`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        assertTrue(r.form.onKey(RemoteKey.DIGIT_5))
        assertTrue(r.form.onKey(RemoteKey.MENU))
        assertFalse(r.form.onKey(null))
        assertEquals(0, r.form.state.value!!.focus)
    }

    @Test fun `Connect sends what was typed and closes on success`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        r.form.typeInto(0, "http://tv.example")
        r.form.typeInto(1, "household")
        r.form.typeInto(2, "secret")
        assertTrue(r.form.state.value!!.onConnect)
        r.form.onKey(RemoteKey.OK)
        runCurrent()
        assertEquals(
            mapOf(FormField.ADDRESS to "http://tv.example", FormField.USERNAME to "household", FormField.PASSWORD to "secret"),
            r.submitted.single(),
        )
        assertNull(r.form.state.value)
        assertEquals(1, r.done)
    }

    @Test fun `a refused login stays open on the password with the problem`() = runTest {
        val r = rig()
        r.answer = CompletableDeferred()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        r.form.typeInto(0, "http://tv.example")
        r.form.typeInto(1, "household")
        r.form.typeInto(2, "wrong")
        r.form.onKey(RemoteKey.OK)
        runCurrent()
        assertTrue(r.form.state.value!!.busy)
        r.answer!!.complete(FormProblem.LOGIN)
        runCurrent()
        val s = r.form.state.value!!
        assertFalse(s.busy)
        assertEquals(FormProblem.LOGIN, s.problem)
        assertEquals(2, s.focus)
        assertEquals(0, r.done)
    }

    @Test fun `what is missing is said before anything is sent`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        repeat(3) { r.form.onKey(RemoteKey.DOWN) }
        r.form.onKey(RemoteKey.OK)
        runCurrent()
        assertTrue(r.submitted.isEmpty())
        assertEquals(FormProblem.ADDRESS_MISSING, r.form.state.value!!.problem)
        assertEquals(0, r.form.state.value!!.focus)
    }

    @Test fun `BACK while connecting cancels and a late answer is dropped`() = runTest {
        val r = rig()
        r.answer = CompletableDeferred()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        r.form.typeInto(0, "http://tv.example/list.m3u")
        repeat(3) { r.form.onKey(RemoteKey.DOWN) }
        r.form.onKey(RemoteKey.OK)
        runCurrent()
        r.form.onKey(RemoteKey.BACK)
        assertNull(r.form.state.value)
        r.answer!!.complete(null)
        runCurrent()
        assertEquals(0, r.done)
        assertNull(r.form.state.value)
    }

    @Test fun `BACK while connecting stops the try so nothing is saved`() = runTest {
        val tested = CompletableDeferred<Unit>()
        var saved = false
        val form = TvForm(backgroundScope, newToken = { "t" }, submit = { _, _ -> tested.await(); saved = true; null })
        form.open(FormKind.ADD_SUBSCRIPTION, mapOf(FormField.ADDRESS to "http://tv.example/list.m3u"))
        repeat(3) { form.onKey(RemoteKey.DOWN) }
        form.onKey(RemoteKey.OK)
        runCurrent()
        form.onKey(RemoteKey.BACK)
        // The provider answers after BACK: the subscription is not saved.
        tested.complete(Unit)
        runCurrent()
        assertFalse(saved)
        assertNull(form.state.value)
    }

    @Test fun `the phone fills the form with the token and a new token replaces it`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        val token = r.form.state.value!!.token
        val result = r.form.fill(token, mapOf("address" to " http://tv.example ", "username" to "household", "password" to "secret"))
        assertEquals(FillResult.FILLED, result)
        runCurrent()
        val s = r.form.state.value!!
        assertTrue(s.fromPhone)
        assertTrue(s.onConnect)
        assertEquals("http://tv.example", s.values[FormField.ADDRESS])
        assertEquals("secret", s.values[FormField.PASSWORD])
        assertNotEquals(token, s.token)
        // Single use: the same token cannot fill it again.
        assertEquals(FillResult.REFUSED, r.form.fill(token, mapOf("address" to "http://evil.example")))
        assertEquals("http://tv.example", r.form.state.value!!.values[FormField.ADDRESS])
    }

    @Test fun `a wrong token cannot read or fill the form`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        assertNull(r.form.view("nope"))
        assertEquals(FillResult.REFUSED, r.form.fill("nope", mapOf("address" to "x")))
        assertEquals(FillResult.REFUSED, r.form.fill("", mapOf("address" to "x")))
        assertEquals("", r.form.state.value!!.values[FormField.ADDRESS].orEmpty())
    }

    @Test fun `no form open means no token works`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        val token = r.form.state.value!!.token
        r.form.close()
        assertNull(r.form.view(token))
        assertEquals(FillResult.REFUSED, r.form.fill(token, mapOf("address" to "x")))
    }

    @Test fun `the phone never reads a secret back`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        r.form.typeInto(0, "http://tv.example")
        r.form.typeInto(2, "secret")
        val v = r.form.view(r.form.state.value!!.token)!!
        assertEquals("http://tv.example", v.fields.first { it.field == FormField.ADDRESS }.value)
        val pw = v.fields.first { it.field == FormField.PASSWORD }
        assertTrue(pw.secret)
        assertNull(pw.value)
        assertTrue(pw.set)
    }

    @Test fun `a playlist link with its login is never read back and a blank one keeps it`() = runTest {
        val r = rig()
        val link = "http://tv.example/get.php?username=u&password=hunter22"
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        r.form.typeInto(0, link)
        val token = r.form.state.value!!.token
        val address = r.form.view(token)!!.fields.first { it.field == FormField.ADDRESS }
        assertTrue(address.secret)
        assertNull(address.value)
        assertTrue(address.set)
        r.form.fill(token, mapOf("address" to "", "username" to "", "password" to ""))
        assertEquals(link, r.form.state.value!!.values[FormField.ADDRESS])
    }

    @Test fun `only a bare server address is shown to the phone`() {
        assertFalse(TvForm.hidden(FormField.ADDRESS, "http://tv.example:8080/"))
        assertFalse(TvForm.hidden(FormField.ADDRESS, "tv.example"))
        assertTrue(TvForm.hidden(FormField.ADDRESS, "http://u:p@tv.example"))
        assertTrue(TvForm.hidden(FormField.ADDRESS, "http://tv.example/u/p/list.m3u"))
        assertTrue(TvForm.hidden(FormField.ADDRESS, "tv.example?password=p"))
        assertTrue(TvForm.hidden(FormField.PASSWORD, ""))
        assertFalse(TvForm.hidden(FormField.USERNAME, "household"))
    }

    @Test fun `a blank password from the phone keeps the one typed on the TV`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        r.form.typeInto(2, "secret")
        r.form.fill(r.form.state.value!!.token, mapOf("address" to "http://tv.example", "username" to "u", "password" to ""))
        assertEquals("secret", r.form.state.value!!.values[FormField.PASSWORD])
    }

    @Test fun `fields the form does not have are ignored and long values are cut`() = runTest {
        val r = rig()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        r.form.fill(r.form.state.value!!.token, mapOf("filter" to "x", "username" to "u".repeat(5000)))
        val s = r.form.state.value!!
        assertNull(s.values[FormField.FILTER])
        assertEquals(TvForm.MAX_LENGTH, s.values[FormField.USERNAME]!!.length)
    }

    @Test fun `a fill while connecting is refused as busy`() = runTest {
        val r = rig()
        r.answer = CompletableDeferred()
        r.form.open(FormKind.ADD_SUBSCRIPTION)
        r.form.typeInto(0, "http://tv.example/list.m3u")
        repeat(3) { r.form.onKey(RemoteKey.DOWN) }
        r.form.onKey(RemoteKey.OK)
        runCurrent()
        assertEquals(FillResult.BUSY, r.form.fill(r.form.state.value!!.token, mapOf("address" to "x")))
    }

    @Test fun `the filter's form tells its owner what the phone sent and leaves its keys alone`() = runTest {
        val r = rig()
        r.form.open(FormKind.FILTER, mapOf(FormField.FILTER to "sp"))
        assertFalse(r.form.onKey(RemoteKey.OK))
        assertEquals("sp", r.form.view(r.form.state.value!!.token)!!.fields.single().value)
        r.form.fill(r.form.state.value!!.token, mapOf("filter" to "sport"))
        runCurrent()
        assertEquals(listOf(mapOf(FormField.FILTER to "sport")), r.filled)
    }
}
