package com.ielali.simpletv.data

import kotlin.test.Test
import kotlin.test.assertEquals

class ChannelNameTest {

    private fun check(raw: String, name: String, vararg chips: String) {
        val p = ChannelName.split(raw)
        assertEquals(name, p.name, "name of \"$raw\"")
        assertEquals(chips.toList(), p.chips, "chips of \"$raw\"")
    }

    @Test fun `a plain name keeps itself and has no chips`() = check("Harbour One", "Harbour One")

    @Test fun `at most three chips`() = check("AR | UK: Oasis Sport HD HEVC", "Oasis Sport", "AR", "UK", "HD")

    @Test fun `a country prefix before a bar becomes a chip`() = check("AR | Oasis Sport", "Oasis Sport", "AR")

    @Test fun `a prefix before a colon becomes a chip`() = check("UK: Pixel Sports 1 FHD", "Pixel Sports 1", "UK", "FHD")

    @Test fun `a prefix without spaces around the bar`() = check("EN|Maple Kids", "Maple Kids", "EN")

    @Test fun `a prefix inside bars or brackets`() {
        check("|AR| Noor Music", "Noor Music", "AR")
        check("[UK] Harbour News", "Harbour News", "UK")
        check("(FR) Canal Dune", "Canal Dune", "FR")
    }

    @Test fun `a short prefix before a dash`() = check("FR - Canal Dune HD", "Canal Dune", "FR", "HD")

    @Test fun `a long word before a dash stays part of the name`() = check("Summit - Tennis", "Summit - Tennis")

    @Test fun `two prefixes in a row`() = check("VIP | AR: Sahara Cinema", "Sahara Cinema", "VIP", "AR")

    @Test fun `quality anywhere as a whole word`() {
        check("Harbour Football 4K", "Harbour Football", "4K")
        check("Dune Racing HEVC FHD", "Dune Racing", "HEVC", "FHD")
        check("Pixel 1080p", "Pixel", "1080P")
        check("Oasis (HD)", "Oasis", "HD")
    }

    @Test fun `superscript quality marks`() {
        check("Sahara Cinema ᴴᴰ", "Sahara Cinema", "HD")
        check("Sahara Cinema ᶠᴴᴰ", "Sahara Cinema", "FHD")
    }

    @Test fun `quality inside a word is left alone`() = check("Shadow Channel", "Shadow Channel")

    @Test fun `lower-case words are not prefixes`() = check("news: today", "news: today")

    @Test fun `mixed scripts keep their names`() {
        check("Oasis | الواحة", "Oasis | الواحة")
        check("AR | رياضة الواحة Oasis Sport HD", "رياضة الواحة Oasis Sport", "AR", "HD")
    }

    @Test fun `a name that would be emptied stays whole`() {
        check("HD", "HD")
        check("UK: HD", "UK: HD")
    }

    @Test fun `repeated chips appear once`() = check("UK | Pixel UK HD HD", "Pixel UK", "UK", "HD")

    @Test fun `extra spaces collapse`() = check("  AR  |   Noor   Music  ", "Noor Music", "AR")
}
