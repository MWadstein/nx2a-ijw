package com.nx.android.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The settings page's section list is hardcoded (spec: app-settings "fixed section list"): logs moved to the build
 * page, so only five remain here: environment, storage, drivers, display, about.
 */
class SettingsSectionTest {

    @Test
    fun theSettingsPageHasSixSections() {
        assertEquals(
            listOf("ENVIRONMENT", "STORAGE", "DRIVERS", "DISPLAY", "AGENT", "ABOUT"),
            SettingsSection.entries.map { it.name },
        )
    }
}
