package com.odininputmirror.ui

import com.odininputmirror.ui.profile.ControllerSetupScreensTest
import org.junit.Before
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

// The same screens on a TV, narrower for their height than the Odin's, with Android's letters at their largest.
private const val TV = "w960dp-h540dp-land-xhdpi"
private const val LARGEST_LETTERS = 2f

@Config(qualifiers = TV)
class SettingsOnTvTest : SettingsPageTest() {
    override val statusBar = 0
    override val device = "tv"

    @Before
    fun letters() = RuntimeEnvironment.setFontScale(LARGEST_LETTERS)
}

@Config(qualifiers = TV)
class ChooseOnTvTest : ChooseScreensTest() {
    override val statusBar = 0
    override val device = "tv"

    @Before
    fun letters() = RuntimeEnvironment.setFontScale(LARGEST_LETTERS)
}

@Config(qualifiers = TV)
class ControllerSetupOnTvTest : ControllerSetupScreensTest() {
    override val statusBar = 0
    override val device = "tv"

    @Before
    fun letters() = RuntimeEnvironment.setFontScale(LARGEST_LETTERS)
}

@Config(qualifiers = TV)
class HomeAndPanelsOnTvTest : HomeAndPanelsScreensTest() {
    override val statusBar = 0
    override val device = "tv"

    @Before
    fun letters() = RuntimeEnvironment.setFontScale(LARGEST_LETTERS)
}
