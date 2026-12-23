package uk.jimtec.clipsqueeze.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * A strip of film whose filled section shows a share of the whole: the size a video will
 * shrink to, or how far compression has got. The same object in both roles means the bar you
 * set up is the bar you watch fill. Without a [description] it is decoration that screen readers skip.
 */
@Composable
fun FilmStrip(fraction: Float, description: String?, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val fill = MaterialTheme.colorScheme.primary
    val holes = MaterialTheme.colorScheme.background
    val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(350), label = "film")
    Canvas(
        if (description == null) modifier else modifier.semantics {
            contentDescription = description
            progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
        },
    ) {
        val r = CornerRadius(6.dp.toPx())
        drawRoundRect(track, size = size, cornerRadius = r)
        if (shown > 0f) {
            clipRect(right = size.width * shown, clipOp = ClipOp.Intersect) {
                drawRoundRect(fill, size = size, cornerRadius = r)
            }
        }
        perforations(holes)
    }
}

private fun DrawScope.perforations(color: androidx.compose.ui.graphics.Color) {
    val h = (size.height * 0.16f).coerceAtMost(7.dp.toPx())
    val w = h * 1.35f
    val inset = h * 0.55f
    val pitch = w * 2.4f
    val count = ((size.width - pitch / 2) / pitch).toInt().coerceAtLeast(1)
    val start = (size.width - (count * pitch - (pitch - w))) / 2
    val r = CornerRadius(h * 0.28f)
    for (i in 0 until count) {
        val x = start + i * pitch
        drawRoundRect(color, Offset(x, inset), Size(w, h), r)
        drawRoundRect(color, Offset(x, size.height - inset - h), Size(w, h), r)
    }
}
