package uk.jimtec.clipsqueeze

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class Mode { TARGET_SIZE, QUALITY }

/**
 * [bitsPerPixel] is the H.264 starting point, [sourceRatio] caps the bitrate against the original,
 * so an already small video still gets smaller instead of being inflated to a formula.
 */
enum class Quality(
    val label: String,
    val bitsPerPixel: Double,
    val sourceRatio: Double,
    val autoShortSide: Int,
    val audioBps: Int,
) {
    SMALLER("Smaller", 0.05, 0.40, 720, 96_000),
    BALANCED("Balanced", 0.075, 0.60, 1080, 128_000),
    SHARPER("Sharper", 0.12, 0.80, 2160, 160_000),
}

/**
 * [efficiency] is the bitrate needed relative to H.264 for similar quality. [hardwareOnly] codecs are
 * only offered with a hardware encoder, because encoding them in software on a phone is far too slow.
 */
enum class VideoCodec(val label: String, val mime: String, val efficiency: Double, val hardwareOnly: Boolean) {
    H264("H.264", "video/avc", 1.0, false),
    H265("H.265", "video/hevc", 0.65, false),
    AV1("AV1", "video/av01", 0.55, true),
}

const val RESOLUTION_AUTO = -1
const val RESOLUTION_ORIGINAL = 0

data class CompressSettings(
    val mode: Mode = Mode.TARGET_SIZE,
    val targetMb: Int = 25,
    val quality: Quality = Quality.BALANCED,
    val shortSide: Int = RESOLUTION_AUTO,
    val codec: VideoCodec = VideoCodec.H264,
    val maxFps: Int = 0,
    val removeAudio: Boolean = false,
)

data class SourceSpec(
    val sizeBytes: Long,
    val durationMs: Long,
    /** As displayed, with rotation already applied. */
    val width: Int,
    val height: Int,
    val fps: Float,
    val bitrateBps: Long,
    val hasAudio: Boolean,
)

data class EncodePlan(
    val width: Int,
    val height: Int,
    val videoBps: Int,
    /** 0 means the output has no audio track. */
    val audioBps: Int,
    /** Null keeps the original frame rate. */
    val fpsCap: Int?,
    val estimatedBytes: Long,
    /** Only set when fitting a size. */
    val targetBytes: Long?,
    /** The video already fits the requested size, so there is nothing to do. */
    val alreadyFits: Boolean,
    /** The target is so small the result will look very rough. */
    val veryTight: Boolean,
    /** Even the lowest usable bitrates come out over the target. */
    val cannotFit: Boolean = false,
)

private const val MIN_VIDEO_BPS = 100_000

/** The floor for retries, once a first pass at [MIN_VIDEO_BPS] has come out too big. */
private const val RETRY_MIN_VIDEO_BPS = MIN_VIDEO_BPS / 2

/**
 * Share of a size limit given to audio and video. MP4 structure took about 4% of a 10 MB file in
 * testing and encoders drift, so this leaves room. Landing under on the first pass also avoids
 * spending the time on a second encode.
 */
private const val USABLE_SHARE = 0.92
private val SHORT_SIDE_LADDER = listOf(2160, 1440, 1080, 720, 540, 480, 360, 240)

/** Below this H.264 bits-per-pixel, fitting a size looks better at a lower resolution. */
private const val MIN_BPP_FOR_RESOLUTION = 0.045

/**
 * DVD and camcorder video can have pixels that aren't square. Media3 stretches those frames to their real
 * shape, so the plan needs that shape too, or the result gets black bars.
 */
fun squarePixels(width: Int, height: Int, sarWidth: Float, sarHeight: Float): Pair<Int, Int> {
    val ratio = sarWidth / sarHeight
    return if (ratio >= 1f) (width * ratio).roundToInt() to height else width to (height / ratio).roundToInt()
}

object Planner {
    fun plan(src: SourceSpec, s: CompressSettings): EncodePlan {
        val fpsCap = s.maxFps.takeIf { it > 0 && src.fps > it + 1 }
        val fps = fpsCap?.toFloat() ?: src.fps.coerceAtLeast(1f)
        val seconds = max(src.durationMs, 1L) / 1000.0
        return when (s.mode) {
            Mode.QUALITY -> planQuality(src, s, fps, fpsCap, seconds)
            Mode.TARGET_SIZE -> planTarget(src, s, fps, fpsCap, seconds)
        }
    }

    private fun planQuality(
        src: SourceSpec, s: CompressSettings, fps: Float, fpsCap: Int?, seconds: Double,
    ): EncodePlan {
        val q = s.quality
        val cap = when (s.shortSide) {
            RESOLUTION_AUTO -> q.autoShortSide
            RESOLUTION_ORIGINAL -> Int.MAX_VALUE
            else -> s.shortSide
        }
        val (w, h) = scaledSize(src.width, src.height, cap)
        val audio = if (src.hasAudio && !s.removeAudio) q.audioBps else 0
        // Larger frames need fewer bits per pixel for the same perceived quality.
        val pixels = w.toDouble() * h
        val sizeFactor = (1920.0 * 1080.0 / pixels).pow(0.25)
        val formula = q.bitsPerPixel * s.codec.efficiency * sizeFactor * pixels * fps
        val sourceVideo = (src.bitrateBps - if (src.hasAudio) 128_000 else 0).coerceAtLeast(MIN_VIDEO_BPS.toLong())
        val ceiling = if (src.bitrateBps > 0) sourceVideo * q.sourceRatio else Double.MAX_VALUE
        val video = min(formula, ceiling).roundToInt().coerceAtLeast(MIN_VIDEO_BPS)
        return EncodePlan(
            width = w, height = h, videoBps = video, audioBps = audio, fpsCap = fpsCap,
            estimatedBytes = capToSource(estimate(video, audio, seconds), src),
            targetBytes = null, alreadyFits = false, veryTight = false,
        )
    }

    private fun planTarget(
        src: SourceSpec, s: CompressSettings, fps: Float, fpsCap: Int?, seconds: Double,
    ): EncodePlan {
        val target = s.targetMb * 1_000_000L
        // A video that already fits is only here for a change such as a lower resolution, so aim below its size.
        val fits = src.sizeBytes in 1..target
        val limitBps = target * 8 * USABLE_SHARE / seconds
        val totalBps = if (fits && src.bitrateBps > 0) min(limitBps, src.bitrateBps * 0.85) else limitBps
        val audio = when {
            !src.hasAudio || s.removeAudio -> 0
            totalBps >= 1_000_000 -> 128_000
            totalBps >= 400_000 -> 96_000
            totalBps >= 150_000 -> 64_000
            else -> 32_000
        }
        val video = (totalBps - audio).coerceIn((if (fits) RETRY_MIN_VIDEO_BPS else MIN_VIDEO_BPS).toDouble(), Int.MAX_VALUE.toDouble()).toInt()

        val (w, h) = when (s.shortSide) {
            RESOLUTION_AUTO -> autoSize(src, video, fps, s.codec)
            RESOLUTION_ORIGINAL -> scaledSize(src.width, src.height, Int.MAX_VALUE)
            else -> scaledSize(src.width, src.height, s.shortSide)
        }
        // Asking an encoder for far more than the source carries wastes space and gains nothing.
        val videoBps = if (src.bitrateBps > 0) min(video.toLong(), src.bitrateBps).toInt() else video
        val changesAsked = audio == 0 && src.hasAudio || fpsCap != null ||
            s.shortSide > 0 && min(src.width, src.height) > s.shortSide
        val smallest = estimate(RETRY_MIN_VIDEO_BPS, audio, seconds)
        val cannotFit = smallest > target
        val expected = if (cannotFit) smallest else min(estimate(videoBps, audio, seconds), target)
        return EncodePlan(
            width = w, height = h, videoBps = videoBps, audioBps = audio, fpsCap = fpsCap,
            estimatedBytes = capToSource(expected, src),
            targetBytes = target,
            alreadyFits = fits && !changesAsked,
            veryTight = limitBps - audio < MIN_VIDEO_BPS * 1.5,
            cannotFit = cannotFit,
        )
    }

    /** A result larger than the original is thrown away or pointless, so never promise one. */
    private fun capToSource(bytes: Long, src: SourceSpec): Long =
        if (src.sizeBytes > 0) min(bytes, src.sizeBytes) else bytes

    /** Picks the largest standard resolution the available bitrate can feed properly. */
    private fun autoSize(src: SourceSpec, videoBps: Int, fps: Float, codec: VideoCodec): Pair<Int, Int> {
        val srcShort = min(src.width, src.height)
        val rungs = listOf(srcShort) + SHORT_SIDE_LADDER.filter { it < srcShort }
        for (rung in rungs) {
            val (w, h) = scaledSize(src.width, src.height, rung)
            val bpp = videoBps / (w.toDouble() * h * fps)
            if (bpp >= MIN_BPP_FOR_RESOLUTION * codec.efficiency) return w to h
        }
        return scaledSize(src.width, src.height, min(srcShort, SHORT_SIDE_LADDER.last()))
    }

    /** Fits the short side to [maxShortSide] without upscaling. Sizes are even for the encoder. */
    fun scaledSize(width: Int, height: Int, maxShortSide: Int): Pair<Int, Int> {
        val short = min(width, height)
        val scale = if (short > maxShortSide) maxShortSide.toDouble() / short else 1.0
        return even(width * scale) to even(height * scale)
    }

    private fun even(v: Double): Int = max(2, (v / 2).roundToInt() * 2)

    private fun estimate(videoBps: Int, audioBps: Int, seconds: Double): Long =
        ((videoBps + audioBps) * seconds / 8 * 1.04).roundToLong()

    /**
     * Prepares another pass after [pass] overshot. The first retry lowers the bitrate. Some encoders
     * have a quality floor and ignore that, so later retries drop the resolution a step, keeping
     * nearly all the bitrate because the smaller picture then uses it fully.
     */
    fun retryAfterOvershoot(plan: EncodePlan, actualBytes: Long, pass: Int): EncodePlan {
        val target = plan.targetBytes ?: return plan
        val ratio = target.toDouble() / actualBytes
        val margin = if (pass == 1) 0.92 else 0.97
        val total = (plan.videoBps + plan.audioBps) * ratio * margin
        val video = (total - plan.audioBps).toInt().coerceAtLeast(RETRY_MIN_VIDEO_BPS)
        if (pass == 1) return plan.copy(videoBps = video)
        val short = min(plan.width, plan.height)
        val rung = SHORT_SIDE_LADDER.firstOrNull { it < short } ?: short
        val (w, h) = scaledSize(plan.width, plan.height, rung)
        return plan.copy(width = w, height = h, videoBps = video)
    }
}
