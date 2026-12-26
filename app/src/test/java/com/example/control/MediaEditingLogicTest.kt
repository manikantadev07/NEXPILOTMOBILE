package com.example.control

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaEditingLogicTest {

    @Test
    fun `parses photo filters cleanly`() {
        assertEquals(PhotoFilter.GRAYSCALE, PhotoEditingEngine.parseFilter("black and white"))
        assertEquals(PhotoFilter.GRAYSCALE, PhotoEditingEngine.parseFilter("grayscale"))
        assertEquals(PhotoFilter.SEPIA, PhotoEditingEngine.parseFilter("vintage"))
        assertEquals(PhotoFilter.WARM, PhotoEditingEngine.parseFilter("warm"))
        assertEquals(PhotoFilter.COOL, PhotoEditingEngine.parseFilter("cool"))
        assertEquals(PhotoFilter.VIVID, PhotoEditingEngine.parseFilter("VIVID"))
        assertEquals(PhotoFilter.NONE, PhotoEditingEngine.parseFilter("unknown"))
        assertEquals(PhotoFilter.NONE, PhotoEditingEngine.parseFilter(null))
    }

    @Test
    fun `computes crop bounds accurately for square and aspect ratios`() {
        val squareFromLandscape = PhotoEditingEngine.computeCropBounds(1920, 1080, cropSquare = true, aspectRatio = null)
        assertEquals(420f, squareFromLandscape.left, 1f)
        assertEquals(1500f, squareFromLandscape.right, 1f)
        assertEquals(0f, squareFromLandscape.top, 1f)
        assertEquals(1080f, squareFromLandscape.bottom, 1f)

        val wideFromSquare = PhotoEditingEngine.computeCropBounds(1000, 1000, cropSquare = false, aspectRatio = "16:9")
        assertEquals(0f, wideFromSquare.left, 1f)
        assertEquals(1000f, wideFromSquare.right, 1f)
        assertEquals(562.5f, wideFromSquare.height(), 1f)

        val verticalFromWide = PhotoEditingEngine.computeCropBounds(1920, 1080, cropSquare = false, aspectRatio = "9:16")
        assertEquals(0f, verticalFromWide.top, 1f)
        assertEquals(1080f, verticalFromWide.bottom, 1f)
        assertEquals(607.5f, verticalFromWide.width(), 1f)

        val unchanged = PhotoEditingEngine.computeCropBounds(800, 600, cropSquare = false, aspectRatio = null)
        assertEquals(800f, unchanged.width(), 0.5f)
        assertEquals(600f, unchanged.height(), 0.5f)
    }

    @Test
    fun `computes safe trim bounds for Media3 video editing`() {
        assertEquals(10_000L to 60_000L, VideoEditingEngine.computeTrimBounds(60_000L, 10_000L, null))
        assertEquals(5_000L to 15_000L, VideoEditingEngine.computeTrimBounds(60_000L, 5_000L, 15_000L))
        assertEquals(0L to 10_000L, VideoEditingEngine.computeTrimBounds(10_000L, -5_000L, 99_000L))
        assertEquals(9_800L to 10_000L, VideoEditingEngine.computeTrimBounds(10_000L, 12_000L, 12_000L))
    }
}
