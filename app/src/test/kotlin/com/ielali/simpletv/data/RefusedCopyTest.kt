package com.ielali.simpletv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The offline bar for a subscription whose username and password were refused (M7b review fix 7):
 * Settings → Subscriptions on the TV cannot change them, so the copy sends the household to the page.
 */
class RefusedCopyTest {

    private fun refused(dir: String): String =
        Regex("""<string name="offline_refused">([^<]*)</string>""").find(File("src/main/res/$dir/strings.xml").readText())!!.groupValues[1]

    @Test
    fun `the refused bar points to the setup page only`() {
        val en = refused("values")
        assertTrue(en, en.contains("setup page"))
        assertFalse(en, en.contains("Settings"))
        val ar = refused("values-ar")
        assertTrue(ar, ar.contains("صفحة الإعداد"))
        assertFalse(ar, ar.contains("الإعدادات"))
    }
}
