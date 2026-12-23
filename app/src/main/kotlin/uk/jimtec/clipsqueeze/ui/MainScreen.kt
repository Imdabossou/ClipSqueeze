package uk.jimtec.clipsqueeze.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uk.jimtec.clipsqueeze.CompressJob
import uk.jimtec.clipsqueeze.CompressSettings
import uk.jimtec.clipsqueeze.CompressionQueue
import uk.jimtec.clipsqueeze.EncodePlan
import uk.jimtec.clipsqueeze.JobState
import uk.jimtec.clipsqueeze.MainViewModel
import uk.jimtec.clipsqueeze.Mode
import uk.jimtec.clipsqueeze.Planner
import uk.jimtec.clipsqueeze.Quality
import uk.jimtec.clipsqueeze.R
import uk.jimtec.clipsqueeze.RESOLUTION_AUTO
import uk.jimtec.clipsqueeze.RESOLUTION_ORIGINAL
import uk.jimtec.clipsqueeze.ThemeChoice
import uk.jimtec.clipsqueeze.VideoCodec
import uk.jimtec.clipsqueeze.VideoInfo

private val Gutter = 20.dp
private val SizePresets = listOf(10, 25, 50, 100, 250)

/**
 * Layout rules: the main action keeps one slot at the bottom of the screen in every state, and
 * the controls used on most runs sit just above it, within reach of a thumb. Nothing that appears
 * as a result of a tap or a finished job may move a control, so space for it is reserved up front.
 */
@Composable
fun MainScreen(vm: MainViewModel, onThemeChange: (ThemeChoice) -> Unit) {
    val videos by vm.videos.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val theme by vm.theme.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val jobs by CompressionQueue.jobs.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    // A short screen or landscape has no room for a fixed panel, so the controls scroll instead.
    val roomForPanel = LocalConfiguration.current.screenHeightDp >= 600
    val plans = remember(videos, settings) { videos.associateWith { Planner.plan(it.spec, settings) } }

    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(50),
    ) { vm.addVideos(it) }
    val pick = {
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val compress = {
        if (Build.VERSION.SDK_INT >= 33 && vm.firstNotificationAsk()) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        vm.compressAll()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Box(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    .padding(horizontal = Gutter, vertical = 12.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                    if (videos.isNotEmpty() && roomForPanel) {
                        Controls(vm, settings, videos.size)
                        Spacer(Modifier.height(12.dp))
                    }
                    PrimaryAction(
                        videoCount = videos.size,
                        canCompress = plans.values.any { !it.alreadyFits },
                        hasJobs = jobs.isNotEmpty(),
                        loading = loading,
                        onCompress = compress,
                        onPick = pick,
                    )
                }
            }
        },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val viewport = maxHeight
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(min = viewport),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Header(theme, onThemeChange)
                        if (videos.isNotEmpty()) {
                            Summary(videos, plans, settings)
                            VideoList(vm, videos, plans, pick)
                            if (!roomForPanel) {
                                Column(Modifier.padding(horizontal = Gutter)) { Controls(vm, settings, videos.size) }
                            }
                        } else if (jobs.isEmpty()) {
                            EmptyState()
                        }
                    }
                    // Results sit at the bottom of the screen, so their actions stay within reach.
                    if (jobs.isNotEmpty()) JobsSection(jobs, vm::tryAgain)
                }
            }
        }
    }
}

/** The one main button. Each step of the flow uses the same slot, so it never has to be chased. */
@Composable
private fun PrimaryAction(
    videoCount: Int,
    canCompress: Boolean,
    hasJobs: Boolean,
    loading: Boolean,
    onCompress: () -> Unit,
    onPick: () -> Unit,
) {
    val slot = Modifier.fillMaxWidth().height(56.dp)
    when {
        videoCount > 0 -> Button(onClick = onCompress, enabled = canCompress, modifier = slot) {
            Text(if (videoCount == 1) "Compress video" else "Compress $videoCount videos")
        }
        loading -> Button(onClick = {}, enabled = false, modifier = slot) { Text("Reading video…") }
        hasJobs -> FilledTonalButton(onClick = onPick, modifier = slot) { Text("Choose more videos") }
        else -> Button(onClick = onPick, modifier = slot) { Text("Choose videos") }
    }
}

@Composable
private fun Header(theme: ThemeChoice, onChange: (ThemeChoice) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)) {
        Box(Modifier.align(Alignment.End).padding(end = 8.dp)) {
            IconButton(onClick = { open = true }) {
                Icon(painterResource(R.drawable.ic_theme), contentDescription = "Appearance")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                listOf(
                    ThemeChoice.SYSTEM to "Match system",
                    ThemeChoice.LIGHT to "Light",
                    ThemeChoice.DARK to "Dark",
                ).forEach { (choice, label) ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        onClick = { open = false; onChange(choice) },
                        trailingIcon = {
                            if (choice == theme) Icon(Icons.Filled.Check, contentDescription = "Selected")
                        },
                    )
                }
            }
        }
        Text(
            "ClipSqueeze",
            style = MaterialTheme.typography.displaySmall,
            modifier = Modifier.padding(horizontal = Gutter, vertical = 8.dp),
        )
    }
}

@Composable
private fun EmptyState() {
    Column(Modifier.padding(horizontal = Gutter).padding(top = 16.dp)) {
        FilmStrip(0.32f, null, Modifier.fillMaxWidth().height(72.dp))
        Spacer(Modifier.height(28.dp))
        Text("Make videos small enough to send.", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            "Choose a size limit or a quality. Your originals stay untouched, and nothing leaves your phone.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Read-only, so it can live at the top. The message slot is always two lines tall. */
@Composable
private fun Summary(videos: List<VideoInfo>, plans: Map<VideoInfo, EncodePlan>, settings: CompressSettings) {
    val before = videos.sumOf { it.spec.sizeBytes }
    val after = plans.entries.sumOf { (v, p) -> if (p.alreadyFits) v.spec.sizeBytes else p.estimatedBytes }
    val saving = percentSmaller(before, after)
    val tooSmall = plans.values.any { it.cannotFit && !it.alreadyFits }
    val tight = tooSmall || plans.values.any { it.veryTight && !it.alreadyFits }
    Column(Modifier.padding(horizontal = Gutter)) {
        Text("≈ ${formatBytes(after)}", style = MaterialTheme.typography.displayMedium)
        Text(
            when {
                tooSmall -> "This limit is too small for this length, so the result will be over it."
                tight -> "This limit is very small for this length, so it will look rough."
                plans.values.all { it.alreadyFits } -> "Already under your limit, so there's nothing to squeeze."
                // Some apps share videos without saying how big they are.
                videos.any { it.spec.sizeBytes <= 0 } -> "The original size isn't known."
                saving <= 0 -> "from ${formatBytes(before)}, so there's little to squeeze."
                settings.mode == Mode.TARGET_SIZE && videos.size > 1 ->
                    "from ${formatBytes(before)}, about $saving% smaller\nThe limit applies to each video."
                else -> "from ${formatBytes(before)}, about $saving% smaller"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (tight) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            minLines = 2,
        )
        Spacer(Modifier.height(6.dp))
        FilmStrip(
            if (before > 0) after.toFloat() / before else 0f,
            "Estimated size ${formatBytes(after)} of ${formatBytes(before)}",
            Modifier.fillMaxWidth().height(48.dp),
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun VideoList(
    vm: MainViewModel,
    videos: List<VideoInfo>,
    plans: Map<VideoInfo, EncodePlan>,
    pick: () -> Unit,
) {
    Column(Modifier.padding(horizontal = Gutter)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (videos.size == 1) "1 video" else "${videos.size} videos",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = pick) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.size(4.dp))
                Text("Add")
            }
        }
        videos.forEach { v ->
            // Without a key, removing a row leaves its thumbnail on the next one until that reloads.
            key(v.uri) {
                val p = plans.getValue(v)
                val from = if (v.spec.sizeBytes > 0) "${formatBytes(v.spec.sizeBytes)} to about" else "about"
                ClipRow(
                    info = v,
                    detail = if (p.alreadyFits) "${formatBytes(v.spec.sizeBytes)}, already fits"
                    else "$from ${formatBytes(p.estimatedBytes)}, ${minOf(p.width, p.height)}p",
                ) {
                    IconButton(onClick = { vm.removeVideo(v.uri) }) {
                        Icon(Icons.Filled.Close, contentDescription = "Remove ${v.name}")
                    }
                }
            }
        }
    }
}

/**
 * Anchored to the bottom, so anything extra grows upwards and away from what was just tapped.
 * The choices slot keeps one height, so switching between size and quality moves nothing.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun Controls(vm: MainViewModel, settings: CompressSettings, count: Int) {
    val update = vm::updateSettings
    var showOptions by rememberSaveable { mutableStateOf(false) }
    if (showOptions) {
        ModalBottomSheet(onDismissRequest = { showOptions = false }) { MoreOptions(settings, vm) }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button) { showOptions = true },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("More options", style = MaterialTheme.typography.titleSmall)
        Text(
            optionsSummary(settings).orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Icon(Icons.Filled.KeyboardArrowUp, null)
    }

    var custom by rememberSaveable { mutableStateOf(settings.targetMb !in SizePresets) }
    AnimatedVisibility(settings.mode == Mode.TARGET_SIZE && custom) {
        var text by rememberSaveable { mutableStateOf(settings.targetMb.toString()) }
        OutlinedTextField(
            value = text,
            onValueChange = { raw ->
                text = raw.filter(Char::isDigit).take(5)
                text.toIntOrNull()?.takeIf { it > 0 }?.let { mb -> update { it.copy(targetMb = mb) } }
            },
            label = { Text("Size limit in MB") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        )
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 104.dp), contentAlignment = Alignment.BottomStart) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (settings.mode) {
                Mode.TARGET_SIZE -> {
                    SizePresets.forEach { mb ->
                        Choice("$mb MB", !custom && settings.targetMb == mb) {
                            custom = false
                            update { it.copy(targetMb = mb) }
                        }
                    }
                    Choice("Other", custom) { custom = true }
                }
                Mode.QUALITY -> Quality.entries.forEach { q ->
                    Choice(q.label, settings.quality == q) { update { it.copy(quality = q) } }
                }
            }
        }
    }
    Spacer(Modifier.height(4.dp))
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        val entries = listOf(Mode.TARGET_SIZE to "Fit a size", Mode.QUALITY to "Pick a quality")
        entries.forEachIndexed { i, (mode, label) ->
            SegmentedButton(
                selected = settings.mode == mode,
                onClick = { update { it.copy(mode = mode) } },
                shape = SegmentedButtonDefaults.itemShape(i, entries.size),
                label = { Text(label) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoreOptions(settings: CompressSettings, vm: MainViewModel) {
    val update = vm::updateSettings
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = Gutter, end = Gutter, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        OptionGroup("Resolution") {
            listOf(
                RESOLUTION_AUTO to "Auto", RESOLUTION_ORIGINAL to "Original",
                1080 to "1080p", 720 to "720p", 480 to "480p",
            ).forEach { (value, label) ->
                Choice(label, settings.shortSide == value) { update { it.copy(shortSide = value) } }
            }
        }
        if (vm.codecs.size > 1) {
            OptionGroup(
                "Format",
                when (settings.codec) {
                    VideoCodec.H264 -> "H.264 plays everywhere."
                    VideoCodec.H265 -> "H.265 looks better at the same size, but some older devices and sites can't play it."
                    VideoCodec.AV1 -> "AV1 makes the smallest files, but it can be slower, and many older devices and apps can't play it."
                },
            ) {
                vm.codecs.forEach { c -> Choice(c.label, settings.codec == c) { update { it.copy(codec = c) } } }
            }
        }
        OptionGroup("Frame rate") {
            listOf(0 to "Original", 60 to "60", 30 to "30", 24 to "24").forEach { (value, label) ->
                Choice(label, settings.maxFps == value) { update { it.copy(maxFps = value) } }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Remove sound", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Switch(settings.removeAudio, { on -> update { it.copy(removeAudio = on) } })
        }
    }
}

/** Remembered options stay visible, so they can't change results unnoticed. */
private fun optionsSummary(s: CompressSettings): String? = buildList {
    if (s.shortSide == RESOLUTION_ORIGINAL) add("Original resolution")
    if (s.shortSide > 0) add("${s.shortSide}p")
    if (s.codec != VideoCodec.H264) add(s.codec.label)
    if (s.maxFps > 0) add("${s.maxFps} fps")
    if (s.removeAudio) add("No sound")
}.joinToString().ifEmpty { null }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionGroup(title: String, hint: String? = null, content: @Composable () -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        // The hint keeps two lines of space, so changing format doesn't move the options below it.
        hint?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                minLines = 2,
            )
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(label) })
}

@Composable
private fun ClipRow(info: VideoInfo, detail: String, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Thumbnail(info.uri)
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(info.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${formatDuration(info.spec.durationMs)}, $detail",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        trailing()
    }
}

@Composable
private fun Thumbnail(uri: Uri) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { loadThumbnail(context, uri) }
    }
    Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        bitmap?.let {
            Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

private fun loadThumbnail(context: Context, uri: Uri): Bitmap? =
    runCatching { context.contentResolver.loadThumbnail(uri, Size(168, 168), null) }.getOrNull()
        ?: runCatching {
            MediaMetadataRetriever().run {
                try {
                    setDataSource(context, uri)
                    getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 168, 168)
                } finally {
                    release()
                }
            }
        }.getOrNull()

@Composable
private fun JobsSection(jobs: List<CompressJob>, onTryAgain: (CompressJob) -> Unit) {
    val context = LocalContext.current
    val outputs = jobs.mapNotNull { (it.state as? JobState.Done)?.output }
    Column(Modifier.padding(horizontal = Gutter).padding(top = 8.dp)) {
        jobs.forEach { key(it.id) { JobRow(it, onTryAgain) } }
        // One slot for both, so the row above never moves when the first job finishes.
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
            if (jobs.any { it.finished }) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = CompressionQueue::clearFinished) { Text("Clear finished") }
                    if (outputs.size > 1) {
                        TextButton(onClick = { shareVideos(context, outputs) }) { Text("Share all ${outputs.size}") }
                    }
                }
            } else {
                Detail("You can leave the app while this runs.")
            }
        }
    }
}

/** Every row keeps the same height from queued to finished, so a finishing job moves nothing. */
@Composable
private fun JobRow(job: CompressJob, onTryAgain: (CompressJob) -> Unit) {
    val context = LocalContext.current
    val source = job.info.spec.sizeBytes
    val state = job.state
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumbnail(job.info.uri)
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(job.info.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                when (state) {
                    JobState.Queued -> Detail("Waiting")
                    is JobState.Running -> Detail(
                        if (state.pass > 1) "${(state.fraction * 100).toInt()}%, going again to fit your limit"
                        else "${(state.fraction * 100).toInt()}%",
                    )
                    is JobState.Done -> Text(
                        when {
                            source <= 0 -> "Now ${formatBytes(state.bytes)}"
                            state.bytes >= source -> "${formatBytes(source)} to ${formatBytes(state.bytes)}, sound removed"
                            else -> "${formatBytes(source)} to ${formatBytes(state.bytes)}, ${percentSmaller(source, state.bytes)}% smaller"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    is JobState.Skipped -> Detail(state.reason)
                    is JobState.Failed -> Text(
                        state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    JobState.Cancelled -> Detail("Cancelled")
                }
            }
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (!job.finished) {
                    IconButton(onClick = { CompressionQueue.cancel(job.id) }) {
                        Icon(Icons.Filled.Close, contentDescription = "Cancel ${job.info.name}")
                    }
                }
            }
        }
        val fraction = when (state) {
            is JobState.Running -> state.fraction
            is JobState.Done -> if (source > 0) state.bytes.toFloat() / source else 0f
            else -> 0f
        }
        val hasBar = state is JobState.Running || state is JobState.Done || state is JobState.Queued
        FilmStrip(
            fraction,
            when (state) {
                is JobState.Done -> "Now ${formatBytes(state.bytes)}, was ${formatBytes(source)}"
                is JobState.Running, JobState.Queued -> "Compressing ${job.info.name}"
                else -> null
            },
            Modifier.fillMaxWidth().padding(top = 8.dp).height(40.dp).alpha(if (hasBar) 1f else 0f),
        )
        val done = state as? JobState.Done
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasBar) {
                Button(onClick = { done?.let { shareVideos(context, listOf(it.output)) } }, enabled = done != null) {
                    Icon(Icons.Filled.Share, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Share")
                }
                OutlinedButton(onClick = { done?.let { playVideo(context, it.output) } }, enabled = done != null) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Play")
                }
            } else {
                // Nothing was saved. The same slot leads back to the settings with this video chosen.
                OutlinedButton(onClick = { onTryAgain(job) }) { Text("Change settings") }
            }
        }
        // Rare messages go below the buttons, so at worst they move later rows, never these buttons.
        if (done?.overTarget == true) {
            Text(
                "This is still over your ${job.settings.targetMb} MB limit, so it may not upload. Try a shorter clip or a lower resolution.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        done?.note?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun Detail(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun shareVideos(context: Context, uris: List<Uri>) {
    val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    send.setType("video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(send, if (uris.size == 1) "Share video" else "Share videos"))
    } catch (_: SecurityException) {
        // Android refuses to share a video that has been deleted from the gallery since.
        val message = if (uris.size == 1) "This video has been deleted." else "One of these videos has been deleted."
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}

private fun playVideo(context: Context, uri: Uri) {
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(view) }
}
