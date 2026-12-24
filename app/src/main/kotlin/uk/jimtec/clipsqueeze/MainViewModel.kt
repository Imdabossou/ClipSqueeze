package uk.jimtec.clipsqueeze

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ThemeChoice { SYSTEM, LIGHT, DARK }

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _videos = MutableStateFlow<List<VideoInfo>>(emptyList())
    val videos = _videos.asStateFlow()
    private val _settings = MutableStateFlow(loadSettings())
    val settings = _settings.asStateFlow()
    private val _theme = MutableStateFlow(
        enumOrNull<ThemeChoice>(prefs.getString("theme", null)) ?: ThemeChoice.SYSTEM,
    )
    val theme = _theme.asStateFlow()
    /** How many batches are being read. Sharing again while one is loading starts a second. */
    private val _loading = MutableStateFlow(0)
    val loading = _loading.map { it > 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    val codecs: List<VideoCodec> = Compressor.supportedCodecs()

    fun addVideos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _loading.update { it + 1 }
            val known = _videos.value.map { it.uri }.toSet()
            val unreadable = mutableListOf<String>()
            val added = withContext(Dispatchers.IO) {
                uris.distinct().filter { it !in known }.mapNotNull { uri ->
                    try {
                        VideoProbe.probe(getApplication(), uri)
                    } catch (e: UnreadableVideoException) {
                        unreadable += e.name
                        null
                    }
                }
            }
            _videos.update { list -> (list + added).distinctBy { it.uri } }
            _loading.update { it - 1 }
            if (unreadable.isNotEmpty()) {
                _messages.send("Can't read ${unreadable.joinToString()}. The file may be damaged or in an unsupported format.")
            }
        }
    }

    fun removeVideo(uri: Uri) = _videos.update { list -> list.filterNot { it.uri == uri } }

    /** Puts a job's video back on the setup screen, so it can be run again with other settings. */
    fun tryAgain(job: CompressJob) {
        CompressionQueue.remove(job.id)
        _videos.update { list -> (list + job.info).distinctBy { it.uri } }
    }

    fun updateSettings(change: (CompressSettings) -> CompressSettings) {
        val next = change(_settings.value)
        _settings.value = next
        prefs.edit {
            putString("mode", next.mode.name)
            putInt("targetMb", next.targetMb)
            putString("quality", next.quality.name)
            putInt("shortSide", next.shortSide)
            putString("codec", next.codec.name)
            putInt("maxFps", next.maxFps)
            putBoolean("removeAudio", next.removeAudio)
        }
    }

    fun setTheme(choice: ThemeChoice) {
        _theme.value = choice
        prefs.edit { putString("theme", choice.name) }
    }

    /** True the first time only. Asking on every compress would be nagging. */
    fun firstNotificationAsk(): Boolean {
        if (prefs.getBoolean("askedNotifications", false)) return false
        prefs.edit { putBoolean("askedNotifications", true) }
        return true
    }

    fun compressAll() {
        val settings = _settings.value
        val jobs = _videos.value.map { CompressJob(info = it, settings = settings) }
        CompressionService.enqueue(getApplication(), jobs)
        _videos.value = emptyList()
    }

    private fun loadSettings(): CompressSettings {
        val d = CompressSettings()
        val codec = enumOrNull<VideoCodec>(prefs.getString("codec", null))
            ?.takeIf { it in Compressor.supportedCodecs() } ?: d.codec
        return CompressSettings(
            mode = enumOrNull<Mode>(prefs.getString("mode", null)) ?: d.mode,
            targetMb = prefs.getInt("targetMb", d.targetMb),
            quality = enumOrNull<Quality>(prefs.getString("quality", null)) ?: d.quality,
            shortSide = prefs.getInt("shortSide", d.shortSide),
            codec = codec,
            maxFps = prefs.getInt("maxFps", d.maxFps),
            removeAudio = prefs.getBoolean("removeAudio", d.removeAudio),
        )
    }
}

inline fun <reified T : Enum<T>> enumOrNull(name: String?): T? =
    enumValues<T>().firstOrNull { it.name == name }
