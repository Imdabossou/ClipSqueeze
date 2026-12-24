package uk.jimtec.clipsqueeze

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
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

    /** Not the cache: Android empties that when storage runs low, even while a video is being written. */
    fun exportDir(context: Context) = File(context.noBackupFilesDir, "exports")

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
        val dir = exportDir(context).apply { mkdirs() }
        val temp = File.createTempFile("squeeze", ".mp4", dir)
        try {
            var current = plan
            var pass = 1
            while (true) {
                onProgress(0f, pass)
                exportWithHdrFallback(context, info.uri, current, codec, temp) { onProgress(it, pass) }
                val size = temp.length()
                check(size > 0) { "The compressed video came out empty. Try again." }
                Log.i(TAG, "pass $pass: ${current.width}x${current.height} video=${current.videoBps} audio=${current.audioBps} -> $size bytes, limit ${current.targetBytes}")
                val target = current.targetBytes
                if (target != null && size > target && pass < MAX_PASSES) {
                    val next = Planner.retryAfterOvershoot(current, size, pass)
                    // At the lowest bitrate and resolution another pass would only repeat this one.
                    if (next != current) {
                        current = next
                        pass++
                        continue
                    }
                }
                // Losing the sound is worth saving at any size. Everything else is only done to save space.
                val soundRemoved = info.spec.hasAudio && plan.audioBps == 0
                val overTarget = target != null && size > target
                if (info.spec.sizeBytes in 1..size && (overTarget || !soundRemoved)) {
                    return CompressOutcome.NothingGained("The result wasn't smaller than the original, so it wasn't saved.")
                }
                val uri = saveUnlessCancelled(context, temp, info)
                return CompressOutcome.Saved(uri, size, overTarget, note)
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
            try {
                export(context, uri, plan, codec, Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC, out, onProgress)
            } catch (second: ExportException) {
                // The first failure is the real cause. The second often only says HDR mapping isn't available.
                if (outOfStorage(second)) throw second
                e.addSuppressed(second)
                throw e
            }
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

    /** A cancel during the final copy, or just after it, must not leave a video in the gallery. */
    private suspend fun saveUnlessCancelled(context: Context, file: File, info: VideoInfo): Uri {
        var saved: Uri? = null
        try {
            return withContext(Dispatchers.IO) {
                saveToMovies(context, file, info) { ensureActive() }.also { saved = it }
            }
        } catch (e: CancellationException) {
            saved?.let { withContext(NonCancellable + Dispatchers.IO) { context.contentResolver.delete(it, null, null) } }
            throw e
        }
    }

    private fun saveToMovies(context: Context, file: File, info: VideoInfo, checkCancelled: () -> Unit): Uri {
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
            val target = resolver.openFileDescriptor(uri, "w") ?: error("Couldn't write to Movies")
            ParcelFileDescriptor.AutoCloseOutputStream(target).use { o ->
                file.inputStream().use { i ->
                    val buffer = ByteArray(1 shl 18)
                    while (true) {
                        checkCancelled()
                        val n = i.read(buffer)
                        if (n < 0) break
                        o.write(buffer, 0, n)
                    }
                }
                // Without this, a crash or flat battery soon after can leave an empty file marked as saved.
                target.fileDescriptor.sync()
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** Android words this differently depending on which call ran out of space. */
    fun outOfStorage(error: Throwable) = generateSequence(error) { it.cause }.take(10).any { e ->
        e.message.orEmpty().let { "ENOSPC" in it || "No space left on device" in it }
    }

    /** Turns a failure into text that says what happened and what to try. */
    @OptIn(UnstableApi::class)
    fun describe(error: Throwable, settings: CompressSettings): String {
        if (outOfStorage(error)) {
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
