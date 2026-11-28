package com.example.messenger.presentation.screens.settings.appearance

import android.content.Context
import android.net.Uri
import com.example.messenger.data.local.prefs.ThemePreferenceStore
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.presentation.theme.ThemeMode
import com.example.messenger.presentation.theme.backgroundKeyFor
import com.example.messenger.presentation.theme.model.AppFont
import com.example.messenger.presentation.theme.model.AppTextSize
import com.example.messenger.presentation.theme.model.BarPosition
import com.example.messenger.testutil.AndroidLogExtension
import com.example.messenger.testutil.MainDispatcherExtension
import com.example.messenger.testutil.fakes.FakeFeatureFlags
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

class AppearanceViewModelTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    private val context = mockk<Context>(relaxed = true)
    private val store = mockk<ThemePreferenceStore>(relaxed = true)
    private val featureFlags = FakeFeatureFlags()

    private fun createViewModel() = AppearanceViewModel(
        context = context,
        themePreferenceStore = store,
        featureFlags = featureFlags,
    )

    @Test
    fun `every setting is saved while its switch is on`() = runTest {
        val viewModel = createViewModel()

        viewModel.setDarkTheme(true)
        viewModel.setBackground("ocean")
        viewModel.previewIntensity(0.4f)
        viewModel.commitIntensity(0.5f)
        viewModel.setBarPosition(BarPosition.BOTTOM)
        viewModel.setTextSize(AppTextSize.LARGE)
        viewModel.setAppFont(AppFont.entries.last())
        viewModel.renameWallpaper("w1", " Beach ")

        coVerify { store.setThemeMode(ThemeMode.DARK) }
        coVerify { store.setBackground("ocean") }
        verify { store.previewIntensity(0.4f) }
        coVerify { store.setIntensity(0.5f) }
        coVerify { store.setBarPosition(BarPosition.BOTTOM) }
        coVerify { store.setTextSize(AppTextSize.LARGE) }
        coVerify { store.setAppFont(AppFont.entries.last()) }
        coVerify { store.renameWallpaper("w1", "Beach") }
    }

    @Test
    fun `the dark theme is not changed while it is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.APPEARANCE_DARK_THEME)

        createViewModel().setDarkTheme(true)

        coVerify(exactly = 0) { store.setThemeMode(any()) }
    }

    @Test
    fun `no wallpaper is picked while wallpapers are switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.APPEARANCE_WALLPAPERS)
        val viewModel = createViewModel()

        viewModel.setBackground("ocean")
        viewModel.setBackground(backgroundKeyFor("w1"))

        coVerify(exactly = 0) { store.setBackground(any()) }
    }

    @Test
    fun `saved wallpapers can still be picked while custom wallpapers are switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.APPEARANCE_CUSTOM_WALLPAPER)

        createViewModel().setBackground(backgroundKeyFor("w1"))

        coVerify { store.setBackground(backgroundKeyFor("w1")) }
    }

    @Test
    fun `custom wallpapers are not added, renamed or deleted while they are switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.APPEARANCE_CUSTOM_WALLPAPER)
        val viewModel = createViewModel()

        viewModel.importWallpaper(mockk<Uri>())
        viewModel.renameWallpaper("w1", "Beach")
        viewModel.deleteWallpaper("w1")

        verify(exactly = 0) { context.contentResolver }
        coVerify(exactly = 0) { store.addWallpaper(any()) }
        coVerify(exactly = 0) { store.renameWallpaper(any(), any()) }
        coVerify(exactly = 0) { store.removeWallpaper(any()) }
    }

    @Test
    fun `intensity is not changed while it is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.APPEARANCE_WALLPAPER_INTENSITY)
        val viewModel = createViewModel()

        viewModel.previewIntensity(0.4f)
        viewModel.commitIntensity(0.5f)

        verify(exactly = 0) { store.previewIntensity(any()) }
        coVerify(exactly = 0) { store.setIntensity(any()) }
    }

    @Test
    fun `the bar position is not changed while it is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.APPEARANCE_BAR_POSITION)

        createViewModel().setBarPosition(BarPosition.BOTTOM)

        coVerify(exactly = 0) { store.setBarPosition(any()) }
    }

    @Test
    fun `the text size is not changed while it is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.APPEARANCE_TEXT_SIZE)

        createViewModel().setTextSize(AppTextSize.LARGE)

        coVerify(exactly = 0) { store.setTextSize(any()) }
    }

    @Test
    fun `the font is not changed while it is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.APPEARANCE_FONT)

        createViewModel().setAppFont(AppFont.entries.last())

        coVerify(exactly = 0) { store.setAppFont(any()) }
    }
}
