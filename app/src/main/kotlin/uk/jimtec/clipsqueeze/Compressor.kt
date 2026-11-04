package uk.jimtec.clipsqueeze

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EncoderSelector
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface CompressOutcome {
    data class Saved(val uri: Uri, val bytes: Long, val overTarget: Boolean, val note: String?) : CompressOutcome
    /** Nothing was saved because the original is already as small as this would make it. */
    data class NothingGained(val reason: String) : CompressOutcome
}

object Compressor {
    private const val MAX_PASSES = 4
    private const val TAG = "ClipSqueeze"

    private fun usableEncoders(codec: VideoCodec): List<MediaCodecInfo> =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
            info.isEncoder &&
                info.supportedTypes.any { it.equals(codec.mime, ignoreCase = true) } &&
                (!codec.hardwareOnly || info.isHardwareAccelerated)
        }

    fun supportedCodecs(): List<VideoCodec> = VideoCodec.entries.filter { usableEncoders(it).isNotEmpty() }

    /** Encoders can have size limits, and Media3 would otherwise quietly shrink the video to fit. */
    private fun canEncode(codec: VideoCodec, width: Int, height: Int): Boolean =
        usableEncoders(codec).any { e ->
            e.getCapabilitiesForType(codec.mime).videoCapabilities?.isSizeSupported(width, height) == true
        }

    /** Must be called on the main thread, which drives Transformer. */
    suspend fun compress(
        context: Context,
        info: VideoInfo,
        settings: CompressSettings,
        onProgress: (fraction: Float, pass: Int) -> Unit,
    ): CompressOutcome {
        val plan = Planner.plan(info.spec, settings)
        if (plan.alreadyFits) {
            return CompressOutcome.NothingGained("Already under ${settings.targetMb} MB, so the original is fine as it is.")
        }
        val switchCodec = settings.codec != VideoCodec.H264 &&
            !canEncode(settings.codec, plan.width, plan.height) &&
            !canEncode(settings.codec, plan.height, plan.width)
        val codec = if (switchCodec) VideoCodec.H264 else settings.codec
        val note = if (switchCodec) {
            "This phone can't encode ${settings.codec.label} at this resolution, so this was saved as H.264."
        } else {
            null
        }
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val temp = File.createTempFile("squeeze", ".mp4", dir)
        try {
            var current = plan
            var pass = 1
            while (true) {
                exportWithHdrFallback(context, info.uri, current, codec, temp) { onProgress(it, pass) }
                val size = temp.length()
                Log.i(TAG, "pass $pass: ${current.width}x${current.height} video=${current.videoBps} audio=${current.audioBps} -> $size bytes, limit ${current.targetBytes}")
                val target = current.targetBytes
                if (target != null && size > target && pass < MAX_PASSES) {
                    current = Planner.retryAfterOvershoot(current, size, pass)
                    pass++
                    continue
                }
                if (target == null && info.spec.sizeBytes in 1..size) {
                    return CompressOutcome.NothingGained("This video is already well compressed. The result wasn't smaller, so it wasn't saved.")
                }
                val uri = withContext(Dispatchers.IO) { saveToMovies(context, temp, info) }
                return CompressOutcome.Saved(uri, size, target != null && size > target, note)
            }
        } finally {
            temp.delete()
        }
    }

    /**
     * Phones often record HDR, which most players and H.264 can't carry, so it is mapped to SDR.
     * OpenGL handles this on most phones. Where that fails, the phone's own decoder may manage it.
     */
    @OptIn(UnstableApi::class)
    private suspend fun exportWithHdrFallback(
        context: Context,
        uri: Uri,
        plan: EncodePlan,
        codec: VideoCodec,
        out: File,
        onProgress: (Float) -> Unit,
    ) {
        try {
            export(context, uri, plan, codec, Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL, out, onProgress)
        } catch (e: ExportException) {
            if (e.errorCode != ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED) throw e
            Log.w(TAG, "OpenGL processing failed, trying the decoder's HDR mapping", e)
            onProgress(0f)
            export(context, uri, plan, codec, Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC, out, onProgress)
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun export(
        context: Context,
        uri: Uri,
        plan: EncodePlan,
        codec: VideoCodec,
        hdrMode: Int,
        out: File,
        onProgress: (Float) -> Unit,
    ) = suspendCancellableCoroutine { cont ->
        val videoEffects = buildList {
            plan.fpsCap?.let { add(FrameDropEffect.createDefaultFrameDropEffect(it.toFloat())) }
            add(Presentation.createForWidthAndHeight(plan.width, plan.height, Presentation.LAYOUT_SCALE_TO_FIT))
        }
        val edited = EditedMediaItem.Builder(MediaItem.fromUri(uri))
            .setRemoveAudio(plan.audioBps == 0)
            .setEffects(Effects(emptyList(), videoEffects))
            .build()
        val composition = Composition.Builder(EditedMediaItemSequence.Builder(edited).build())
            .setHdrMode(hdrMode)
            .build()
        val encoders = DefaultEncoderFactory.Builder(context.applicationContext)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder().setBitrate(plan.videoBps).build(),
            )
            .apply {
                if (plan.audioBps > 0) {
                    setRequestedAudioEncoderSettings(
                        AudioEncoderSettings.Builder().setBitrate(plan.audioBps).build(),
                    )
                }
            }
            .setEnableFallback(true)
            .apply {
                if (codec.hardwareOnly) {
                    setVideoEncoderSelector { mime ->
                        ImmutableList.copyOf(EncoderSelector.DEFAULT.selectEncoderInfos(mime).filter { it.isHardwareAccelerated })
                    }
                }
            }
            .build()

        val handler = Handler(Looper.getMainLooper())
        val transformer = Transformer.Builder(context.applicationContext)
            .setVideoMimeType(codec.mime)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoders)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    handler.removeCallbacksAndMessages(null)
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    handler.removeCallbacksAndMessages(null)
                    if (cont.isActive) cont.resumeWithException(exportException)
                }
            })
            .build()

        val holder = ProgressHolder()
        val poll = object : Runnable {
            override fun run() {
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress(holder.progress / 100f)
                }
                handler.postDelayed(this, 300)
            }
        }
        transformer.start(composition, out.absolutePath)
        handler.post(poll)
        cont.invokeOnCancellation {
            handler.removeCallbacksAndMessages(null)
            handler.post { transformer.cancel() }
        }
    }

    private fun saveToMovies(context: Context, file: File, info: VideoInfo): Uri {
        val base = info.name.substringBeforeLast('.').replace(' ', '-').ifBlank { "video" }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$base-squeezed.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/ClipSqueeze")
            put(MediaStore.Video.Media.IS_PENDING, 1)
            info.dateTakenMs?.let { put(MediaStore.Video.Media.DATE_TAKEN, it) }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: error("Couldn't create a file in Movies")
        try {
            resolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } }
                ?: error("Couldn't write to Movies")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** Turns a failure into text that says what happened and what to try. */
    @OptIn(UnstableApi::class)
    fun describe(error: Throwable, settings: CompressSettings): String {
        if (error is java.io.IOException && error.message?.contains("ENOSPC") == true) {
            return "Your phone ran out of storage. Free some space and try again."
        }
        if (error is ExportException) {
            return when (error.errorCode) {
                ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                ExportException.ERROR_CODE_DECODER_INIT_FAILED,
                ExportException.ERROR_CODE_DECODING_FAILED ->
                    "This phone can't decode this video's format."
                ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED,
                ExportException.ERROR_CODE_ENCODER_INIT_FAILED,
                ExportException.ERROR_CODE_ENCODING_FAILED ->
                    if (settings.codec != VideoCodec.H264) "This phone's ${settings.codec.label} encoder failed. Try H.264 under More options."
                    else "This phone's video encoder failed. Try a lower resolution under More options."
                ExportException.ERROR_CODE_IO_FILE_NOT_FOUND,
                ExportException.ERROR_CODE_IO_NO_PERMISSION,
                ExportException.ERROR_CODE_IO_UNSPECIFIED ->
                    "The original video couldn't be read. Choose it again and retry."
                ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED ->
                    "This phone couldn't convert this video's colours. This usually means HDR footage the phone can't process."
                else -> "Compression failed (${error.errorCodeName})."
            }
        }
        return error.message ?: "Compression failed."
    }
}
