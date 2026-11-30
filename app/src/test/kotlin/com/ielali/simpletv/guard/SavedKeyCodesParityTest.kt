package com.ielali.simpletv.guard

import android.view.KeyEvent
import com.ielali.simpletv.tv.TvController
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The shared core keeps its own copy of the Android key codes settings.json holds (SavedKeyCodes) and
 * of the YouTube package names; the guard keeps GuardKeys and HomeGuardPolicy. These stay equal.
 */
class SavedKeyCodesParityTest {

    @Test
    fun `the shared key-code table matches the guard's and the sdk`() {
        assertEquals(GuardKeys.PROTECTED, SavedKeyCodes.PROTECTED)
        assertEquals(GuardKeys.GO_HOME, SavedKeyCodes.GO_HOME)
        val pairs = listOf(
            SavedKeyCodes.HOME to KeyEvent.KEYCODE_HOME, SavedKeyCodes.TV to KeyEvent.KEYCODE_TV,
            SavedKeyCodes.GUIDE to KeyEvent.KEYCODE_GUIDE, SavedKeyCodes.INFO to KeyEvent.KEYCODE_INFO,
            SavedKeyCodes.FEATURED_APP_1 to KeyEvent.KEYCODE_FEATURED_APP_1, SavedKeyCodes.BACK to KeyEvent.KEYCODE_BACK,
            SavedKeyCodes.MENU to KeyEvent.KEYCODE_MENU, SavedKeyCodes.SETTINGS to KeyEvent.KEYCODE_SETTINGS,
        )
        pairs.forEach { (ours, sdk) -> assertEquals(sdk, ours) }
        assertEquals(listOf(GuardKeys.TV, GuardKeys.GUIDE, GuardKeys.FEATURED_APP_1), ButtonRoles.DEFAULT_LIST)
    }

    @Test
    fun `the shared block-list rule is the guard's`() {
        for (code in -5..400) {
            assertEquals("code $code", HomeGuardPolicy.sanitizeBlockedKeys(listOf(code)), ButtonRoles.sanitizeBlockedKeys(listOf(code)))
            assertEquals("code $code", HomeGuardPolicy.isBlockable(code), ButtonRoles.isBlockable(code))
        }
        val mixed = listOf(1000, 4, 999, 1000, 3, 174, -1)
        assertEquals(HomeGuardPolicy.sanitizeBlockedKeys(mixed), ButtonRoles.sanitizeBlockedKeys(mixed))
    }

    @Test
    fun `the controller lets the youtube apps the guard knows stay in front`() {
        assertEquals(HomeGuardPolicy.YOUTUBE_PACKAGES, TvController.YOUTUBE_PACKAGES)
    }
}
