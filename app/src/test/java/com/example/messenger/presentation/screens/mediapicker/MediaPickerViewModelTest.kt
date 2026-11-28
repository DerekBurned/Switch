package com.example.messenger.presentation.screens.mediapicker

import android.net.Uri
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import com.example.messenger.data.media.GalleryFilter
import com.example.messenger.data.media.MediaStoreGallery
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.testutil.AndroidLogExtension
import com.example.messenger.testutil.MainDispatcherExtension
import com.example.messenger.testutil.fakes.FakeFeatureFlags
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

class MediaPickerViewModelTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    private val gallery = mockk<MediaStoreGallery> {
        coEvery { load(any()) } returns emptyList()
    }
    private val featureFlags = FakeFeatureFlags()

    private fun createViewModel() = MediaPickerViewModel(gallery = gallery, featureFlags = featureFlags)

    @Test
    fun `a filter loads its items while filters are switched on`() = runTest {
        val viewModel = createViewModel()

        viewModel.onFilterChange(GalleryFilter.PHOTOS)

        assertThat(viewModel.uiState.value.activeFilter).isEqualTo(GalleryFilter.PHOTOS)
        coVerify { gallery.load(GalleryFilter.PHOTOS) }
    }

    @Test
    fun `a filter is refused while filters are switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.MEDIA_PICKER_FILTERS)
        val viewModel = createViewModel()

        viewModel.onFilterChange(GalleryFilter.PHOTOS)

        assertThat(viewModel.uiState.value.activeFilter).isEqualTo(GalleryFilter.ALL)
        coVerify(exactly = 0) { gallery.load(GalleryFilter.PHOTOS) }
    }

    @Test
    fun `a captured photo is added while the camera is switched on`() = runTest {
        val viewModel = createViewModel()

        viewModel.addCaptured(mockk<Uri>(), "IMAGE", 0)

        assertThat(viewModel.uiState.value.captured).hasSize(1)
    }

    @Test
    fun `a captured photo is refused while the camera is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.MEDIA_CAMERA)
        val viewModel = createViewModel()

        viewModel.addCaptured(mockk<Uri>(), "IMAGE", 0)

        assertThat(viewModel.uiState.value.captured).isEmpty()
    }

    @Test
    fun `switching media sending off also refuses captured photos`() = runTest {
        featureFlags.setOff(FeatureFlag.MEDIA_SENDING)
        val viewModel = createViewModel()

        viewModel.addCaptured(mockk<Uri>(), "IMAGE", 0)

        assertThat(viewModel.uiState.value.captured).isEmpty()
    }
}
