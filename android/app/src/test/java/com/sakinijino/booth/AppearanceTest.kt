package com.sakinijino.booth

import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Test

class AppearanceTest {
    @Test fun followsOnlyTheNightBitsOfTheCurrentConfiguration() {
        val car = Configuration.UI_MODE_TYPE_CAR
        assertEquals(Ink.LIGHT, Appearance.SYSTEM.palette(car or Configuration.UI_MODE_NIGHT_NO))
        assertEquals(Ink.DARK, Appearance.SYSTEM.palette(car or Configuration.UI_MODE_NIGHT_YES))
        assertEquals(Ink.LIGHT, Appearance.SYSTEM.palette(Configuration.UI_MODE_NIGHT_UNDEFINED))
    }

    @Test fun explicitChoiceOverridesTheSystem() {
        for (uiMode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            assertEquals(Ink.LIGHT, Appearance.LIGHT.palette(uiMode))
            assertEquals(Ink.DARK, Appearance.DARK.palette(uiMode))
        }
    }
}
