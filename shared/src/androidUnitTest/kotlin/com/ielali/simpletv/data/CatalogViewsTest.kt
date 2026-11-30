package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertFalse

/** Checks that need JVM reflection, so they run on Android only. */
class CatalogViewsTest {

    @Test
    fun `item views never carry addresses`() {
        val fields = CatalogQuery.ItemView::class.java.declaredFields.map { it.name }
        assertFalse(fields.any { it.contains("url", ignoreCase = true) || it == "headers" })
    }
}
