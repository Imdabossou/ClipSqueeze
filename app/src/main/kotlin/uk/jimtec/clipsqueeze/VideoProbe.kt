package uk.jimtec.clipsqueeze

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns

data class VideoInfo(val uri: Uri, val name: String, val spec: SourceSpec, val dateTakenMs: Long?)

class UnreadableVideoException(val name: String) : Exception("Can't read $name")

object VideoProbe {
    /** Blocking. Call off the main thread. */
    fun probe(context: Context, uri: Uri): VideoInfo {
        val (name, size) = nameAndSize(context, uri)
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            fun int(key: Int) = r.extractMetadata(key)?.toIntOrNull() ?: 0
            val w = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val h = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            if (w <= 0 || h <= 0 || duration <= 0) throw UnreadableVideoException(name)
            val rotated = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0
            val hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            val bitrate = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
                ?: (size * 8 * 1000 / duration)
            val spec = SourceSpec(
                sizeBytes = size,
                durationMs = duration,
                width = if (rotated) h else w,
                height = if (rotated) w else h,
                fps = frameRate(context, uri),
                bitrateBps = bitrate,
                hasAudio = hasAudio,
            )
            return VideoInfo(uri, name, spec, dateTaken(r))
        } catch (e: UnreadableVideoException) {
            throw e
        } catch (_: Exception) {
            throw UnreadableVideoException(name)
        } finally {
            r.release()
        }
    }

    private fun nameAndSize(context: Context, uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "video"
        var size = 0L
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (n >= 0 && !c.isNull(n)) name = c.getString(n)
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                }
            }
        }
        if (size <= 0) {
            size = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            }.getOrNull() ?: 0
        }
        return friendlyName(name) to size
    }

    /** The photo picker hides real file names and gives bare ids such as 1000012345.mp4. */
    private fun friendlyName(name: String): String =
        if (name.substringBeforeLast('.').all(Char::isDigit)) "Video $name" else name

    private fun frameRate(context: Context, uri: Uri): Float {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.takeIf { it.containsKey(MediaFormat.KEY_FRAME_RATE) }
                ?.let { runCatching { it.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                    .getOrElse { _ -> it.getFloat(MediaFormat.KEY_FRAME_RATE) } }
                ?.takeIf { it > 0 } ?: 30f
        } catch (_: Exception) {
            30f
        } finally {
            extractor.release()
        }
    }

    private fun dateTaken(r: MediaMetadataRetriever): Long? {
        val raw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE) ?: return null
        return runCatching {
            java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss.SSS'Z'", java.util.Locale.US)
                .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                .parse(raw)?.time
        }.getOrNull()?.takeIf { it > 0 }
    }
}
