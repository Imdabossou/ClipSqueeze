package uk.jimtec.clipsqueeze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerTest {
    private val phone4k = SourceSpec(
        sizeBytes = 500_000_000, durationMs = 60_000, width = 3840, height = 2160,
        fps = 30f, bitrateBps = 66_000_000, hasAudio = true,
    )

    @Test fun targetEstimateNeverExceedsTarget() {
        val p = Planner.plan(phone4k, CompressSettings(mode = Mode.TARGET_SIZE, targetMb = 25))
        assertEquals(25_000_000L, p.targetBytes)
        assertTrue(p.estimatedBytes <= 25_000_000L)
        assertFalse(p.alreadyFits)
    }

    @Test fun targetLeavesRoomForAudioAndContainer() {
        val p = Planner.plan(phone4k, CompressSettings(mode = Mode.TARGET_SIZE, targetMb = 25))
        val bytes = (p.videoBps + p.audioBps) * 60L / 8
        assertTrue("$bytes should be under the target", bytes < 25_000_000L)
    }

    @Test fun tightTargetLowersResolutionAutomatically() {
        val tight = Planner.plan(phone4k, CompressSettings(mode = Mode.TARGET_SIZE, targetMb = 10))
        val roomy = Planner.plan(phone4k, CompressSettings(mode = Mode.TARGET_SIZE, targetMb = 200))
        assertTrue(tight.height < roomy.height)
        assertEquals(2160, roomy.height)
    }

    @Test fun smallFileAlreadyFits() {
        val src = phone4k.copy(sizeBytes = 8_000_000)
        assertTrue(Planner.plan(src, CompressSettings(mode = Mode.TARGET_SIZE, targetMb = 10)).alreadyFits)
    }

    @Test fun removingAudioStillProcessesFileThatFits() {
        val src = phone4k.copy(sizeBytes = 8_000_000)
        val p = Planner.plan(src, CompressSettings(mode = Mode.TARGET_SIZE, targetMb = 10, removeAudio = true))
        assertFalse(p.alreadyFits)
        assertEquals(0, p.audioBps)
    }

    @Test fun neverUpscales() {
        val src = phone4k.copy(width = 640, height = 360)
        val p = Planner.plan(src, CompressSettings(mode = Mode.QUALITY, shortSide = 1080))
        assertEquals(640, p.width)
        assertEquals(360, p.height)
    }

    @Test fun portraitKeepsOrientationAndCapsShortSide() {
        val src = phone4k.copy(width = 2160, height = 3840)
        val p = Planner.plan(src, CompressSettings(mode = Mode.QUALITY, quality = Quality.BALANCED))
        assertEquals(1080, p.width)
        assertEquals(1920, p.height)
    }

    @Test fun sizesAreEven() {
        val (w, h) = Planner.scaledSize(1921, 1081, 719)
        assertEquals(0, w % 2)
        assertEquals(0, h % 2)
    }

    @Test fun qualityBitrateStaysBelowSource() {
        val src = phone4k.copy(bitrateBps = 1_000_000, sizeBytes = 7_500_000)
        for (q in Quality.entries) {
            val p = Planner.plan(src, CompressSettings(mode = Mode.QUALITY, quality = q))
            assertTrue("${q.name} ${p.videoBps}", p.videoBps < 1_000_000)
        }
    }

    @Test fun qualitiesAreOrdered() {
        val sizes = Quality.entries.map {
            Planner.plan(phone4k, CompressSettings(mode = Mode.QUALITY, quality = it)).estimatedBytes
        }
        assertEquals(sizes.sorted(), sizes)
    }

    @Test fun hevcAsksForFewerBits() {
        val avc = Planner.plan(phone4k, CompressSettings(mode = Mode.QUALITY, codec = VideoCodec.H264))
        val hevc = Planner.plan(phone4k, CompressSettings(mode = Mode.QUALITY, codec = VideoCodec.H265))
        assertTrue(hevc.videoBps < avc.videoBps)
    }

    @Test fun av1AsksForFewerBitsThanHevc() {
        val hevc = Planner.plan(phone4k, CompressSettings(mode = Mode.QUALITY, codec = VideoCodec.H265))
        val av1 = Planner.plan(phone4k, CompressSettings(mode = Mode.QUALITY, codec = VideoCodec.AV1))
        assertTrue(av1.videoBps < hevc.videoBps)
    }

    @Test fun onlyAv1NeedsAHardwareEncoder() {
        assertEquals(listOf(VideoCodec.AV1), VideoCodec.entries.filter { it.hardwareOnly })
    }

    @Test fun fpsCapOnlyAppliesWhenItLowersTheRate() {
        assertNull(Planner.plan(phone4k, CompressSettings(maxFps = 30)).fpsCap)
        assertEquals(30, Planner.plan(phone4k.copy(fps = 60f), CompressSettings(maxFps = 30)).fpsCap)
    }

    @Test fun removeAudioDropsAudioBitrate() {
        assertEquals(0, Planner.plan(phone4k, CompressSettings(mode = Mode.QUALITY, removeAudio = true)).audioBps)
    }

    @Test fun silentSourceGetsAllBitsForVideo() {
        val silent = Planner.plan(phone4k.copy(hasAudio = false), CompressSettings(targetMb = 25))
        assertEquals(0, silent.audioBps)
    }

    @Test fun impossibleTargetIsFlagged() {
        val long = phone4k.copy(durationMs = 3_600_000)
        assertTrue(Planner.plan(long, CompressSettings(targetMb = 10)).veryTight)
    }

    @Test fun estimateNeverExceedsOriginal() {
        // Fits the limit, but a frame rate cap means it is still processed.
        val src = phone4k.copy(sizeBytes = 18_000_000, durationMs = 10_000, bitrateBps = 14_500_000, fps = 60f)
        val p = Planner.plan(src, CompressSettings(targetMb = 25, maxFps = 30))
        assertFalse(p.alreadyFits)
        assertTrue(p.estimatedBytes <= src.sizeBytes)
    }

    @Test fun firstRetryLowersBitrateAndKeepsResolution() {
        val p = Planner.plan(phone4k, CompressSettings(targetMb = 25))
        val again = Planner.retryAfterOvershoot(p, 30_000_000, pass = 1)
        assertTrue(again.videoBps < p.videoBps)
        assertEquals(p.height, again.height)
        assertTrue((again.videoBps + again.audioBps) * 60L / 8 < 25_000_000L)
    }

    @Test fun laterRetryDropsResolutionWhenEncoderWontComply() {
        val p = Planner.plan(phone4k, CompressSettings(targetMb = 25))
        val again = Planner.retryAfterOvershoot(p, 26_000_000, pass = 2)
        assertTrue(again.height < p.height)
        assertEquals(0, again.height % 2)
    }

    @Test fun firstPassLeavesMarginForMp4Overhead() {
        val src = phone4k.copy(durationMs = 20_000)
        val p = Planner.plan(src, CompressSettings(targetMb = 10))
        val streams = (p.videoBps + p.audioBps) * 20L / 8
        // 4% container overhead measured on a real 10 MB output must still fit.
        assertTrue("$streams", streams * 1.04 < 10_000_000)
    }

    @Test fun unknownSourceBitrateDoesNotForceTheMinimum() {
        val src = phone4k.copy(sizeBytes = 0, bitrateBps = 0)
        val known = Planner.plan(phone4k, CompressSettings(mode = Mode.QUALITY))
        assertEquals(known.videoBps, Planner.plan(src, CompressSettings(mode = Mode.QUALITY)).videoBps)
    }

    @Test fun removingSoundFromASilentVideoThatFitsIsNoWork() {
        val src = phone4k.copy(sizeBytes = 8_000_000, hasAudio = false)
        assertTrue(Planner.plan(src, CompressSettings(targetMb = 10, removeAudio = true)).alreadyFits)
    }

    @Test fun chosenLowerResolutionIsAppliedToFileThatFits() {
        val src = phone4k.copy(sizeBytes = 8_000_000)
        assertFalse(Planner.plan(src, CompressSettings(targetMb = 10, shortSide = 720)).alreadyFits)
        assertTrue(Planner.plan(src.copy(width = 1280, height = 720), CompressSettings(targetMb = 10, shortSide = 720)).alreadyFits)
    }

    @Test fun unreachableTargetIsNotPromised() {
        val long = phone4k.copy(durationMs = 3_600_000, bitrateBps = 1_100_000)
        val p = Planner.plan(long, CompressSettings(targetMb = 10))
        assertTrue(p.cannotFit)
        assertTrue(p.estimatedBytes > 10_000_000)
        assertFalse(Planner.plan(phone4k, CompressSettings(targetMb = 10)).cannotFit)
    }

    @Test fun retriesSettleOnceNothingIsLeftToLower() {
        var p = Planner.plan(phone4k.copy(durationMs = 3_600_000), CompressSettings(targetMb = 10))
        for (pass in 1..3) p = Planner.retryAfterOvershoot(p, 40_000_000, pass)
        assertEquals(p, Planner.retryAfterOvershoot(p, 40_000_000, 4))
    }

    @Test fun changingAFileThatFitsAimsBelowItsSize() {
        val src = phone4k.copy(sizeBytes = 1_250_000, durationMs = 5_000, bitrateBps = 2_000_000)
        val p = Planner.plan(src, CompressSettings(targetMb = 10, shortSide = 480))
        assertTrue(p.estimatedBytes < src.sizeBytes)
        assertTrue(p.videoBps + p.audioBps < src.bitrateBps)
    }

    @Test fun nonSquarePixelsGiveTheDisplayedShape() {
        assertEquals(1024 to 576, squarePixels(720, 576, 64f, 45f))
        assertEquals(720 to 540, squarePixels(720, 480, 8f, 9f))
        assertEquals(1920 to 1080, squarePixels(1920, 1080, 1f, 1f))
    }

    @Test fun lowBitrateFileThatFitsCanStillShrink() {
        for (bps in listOf(220_000L, 300_000L)) {
            val src = phone4k.copy(sizeBytes = bps * 10 / 8, durationMs = 10_000, bitrateBps = bps)
            val p = Planner.plan(src, CompressSettings(targetMb = 10, shortSide = 480))
            assertTrue("$bps -> ${p.videoBps} + ${p.audioBps}", p.videoBps + p.audioBps <= bps * 0.86)
            assertFalse(p.veryTight)
        }
    }

    @Test fun fullStorageIsRecognisedHoweverItIsWorded() {
        fun wrapped(text: String) = RuntimeException("Muxer error", RuntimeException("write", java.io.IOException(text)))
        assertTrue(Compressor.outOfStorage(wrapped("No space left on device")))
        assertTrue(Compressor.outOfStorage(wrapped("write failed: ENOSPC (No space left on device)")))
        assertFalse(Compressor.outOfStorage(wrapped("Broken pipe")))
    }
}
