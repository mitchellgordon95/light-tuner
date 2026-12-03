package ai.mytextpal.tuner

import android.Manifest
import android.util.Log
import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.audio.CaptureConfig
import com.thelightphone.sdk.audio.DefaultLightAudio
import com.thelightphone.sdk.audio.LightAudio
import com.thelightphone.sdk.audio.LightAudioVoice
import com.thelightphone.sdk.audio.MicSource
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.asKotlinResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class MicState { UNKNOWN, NEEDS_PERMISSION, LISTENING, FAILED }

class TunerViewModel(
    private val audio: LightAudio,
    private val settings: Settings,
) : LightViewModel<Unit>() {

    val mic = MutableStateFlow(MicState.UNKNOWN)
    val error = MutableStateFlow<String?>(null)
    val tuning = MutableStateFlow(Tunings.GUITAR_STANDARD)
    val a4Hz = MutableStateFlow(Notes.DEFAULT_A4_HZ.toInt())
    val lockedString = MutableStateFlow<Int?>(null)
    /** The last thing heard; kept on screen briefly after the note dies away. */
    val reading = MutableStateFlow<Reading?>(null)
    val toneString = MutableStateFlow<Int?>(null)

    private val sampleRate = audio.capabilities.sampleRate.takeIf { it > 0 } ?: 48_000
    private var engine = TunerEngine(sampleRate, a4Hz.value.toDouble())
    private var captureJob: Job? = null
    private var holdJob: Job? = null
    private var toneJob: Job? = null
    private val voice: LightAudioVoice by lazy { audio.newVoice(sampleRate = sampleRate) }
    private var loaded = false
    /**
     * The regular mic. The LP3's "unprocessed" source comes through at about -64 dBFS, far
     * too quiet to tune from, so it is only ever a fallback the other way round.
     */
    private var source = MicSource.Mic

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        viewModelScope.launch {
            if (!loaded) {
                tuning.value = settings.tuning()
                a4Hz.value = settings.a4Hz()
                engine = TunerEngine(sampleRate, a4Hz.value.toDouble())
                loaded = true
            }
            engine.tuning = tuning.value
            engine.lockedString = lockedString.value
            refreshPermission()
            if (mic.value != MicState.NEEDS_PERMISSION) startListening()
        }
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        stopListening()
    }

    /**
     * Home / screen off. LightOS freezes a backgrounded tool rather than finishing it, and
     * the SDK only calls onScreenHide for in-app navigation, so without this the microphone
     * stays open (silenced) until the process is finally killed. onScreenShow restarts it.
     */
    override fun onAppPause() {
        stopListening()
    }

    override fun onCleared() {
        stopListening()
        voice.release()
        super.onCleared()
    }

    /** Hardware keys while the tool is in front: the wheel walks the strings, click goes back to auto. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KEY_WHEEL_UP -> { stepLock(+1); true }
        KEY_WHEEL_DOWN -> { stepLock(-1); true }
        KEY_WHEEL_CLICK -> { setLock(null); true }
        else -> super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        keyCode == KEY_WHEEL_UP || keyCode == KEY_WHEEL_DOWN || keyCode == KEY_WHEEL_CLICK || super.onKeyUp(keyCode, event)

    fun recheckPermission() {
        viewModelScope.launch {
            // The LightOS permission sheet is its own activity; give it a moment to report back.
            repeat(10) {
                refreshPermission()
                if (mic.value != MicState.NEEDS_PERMISSION) {
                    startListening()
                    return@launch
                }
                delay(500L)
            }
        }
    }

    /** Tap a string: lock to it and sound it. Tap the locked one again to go back to auto. */
    fun tapString(index: Int) {
        if (lockedString.value == index) {
            setLock(null)
        } else {
            setLock(index)
            playReference(index)
        }
    }

    /** Sounds the target string; with nothing targeted yet, the first string. */
    fun playReference(index: Int? = lockedString.value ?: reading.value?.string) {
        val strings = tuning.value.strings
        if (strings.isEmpty()) return
        val i = index ?: 0
        if (i !in strings.indices) return
        toneJob?.cancel()
        toneJob = viewModelScope.launch {
            val pcm = withContext(Dispatchers.Default) {
                ReferenceTone.pcm(sampleRate, Notes.midiToHz(strings[i], a4Hz.value.toDouble()))
            }
            toneString.value = i
            Log.i(TAG, "reference tone ${Notes.label(strings[i])} ${pcm.size} frames")
            runCatching { voice.play(pcm) }.onFailure { Log.w(TAG, "tone failed", it) }
            delay(ReferenceTone.DURATION_MS.toLong())
            toneString.value = null
        }
    }

    fun applyTuning(next: Tuning, nextA4: Int) {
        val changed = next != tuning.value || nextA4 != a4Hz.value
        if (!changed) return
        tuning.value = next
        a4Hz.value = nextA4
        lockedString.value = null
        reading.value = null
        viewModelScope.launch {
            settings.setTuning(next)
            settings.setA4Hz(nextA4)
        }
        // The engine is rebuilt with the new A4 on the capture coroutine's next start.
        val listening = captureJob != null
        stopListening()
        engine = TunerEngine(sampleRate, nextA4.toDouble()).also {
            it.tuning = next
        }
        if (listening) startListening()
    }

    private fun stepLock(delta: Int) {
        val strings = tuning.value.strings
        if (strings.isEmpty()) return
        val current = lockedString.value ?: reading.value?.string ?: if (delta > 0) -1 else strings.size
        setLock((current + delta).coerceIn(0, strings.size - 1))
    }

    private fun setLock(index: Int?) {
        lockedString.value = index
        engine.lockedString = index
        engine.reset()
        // Re-aim the current reading at the new target immediately rather than at the next hop.
        reading.value?.let { r ->
            reading.value = TunerEngine.aim(tuning.value, index, r.hz, a4Hz.value.toDouble(), r.clarity)
        }
    }

    /**
     * Asks LightOS whether we may use the mic. If LightOS cannot be reached (plain
     * emulator, no server app) we stay optimistic and let the capture itself tell us.
     */
    private suspend fun refreshPermission() {
        val granted = checkPermission(Manifest.permission.RECORD_AUDIO).asKotlinResult
            .map { it.permissionResult == LightServiceMethod.GetPermission.Result.Granted }
            .getOrDefault(true)
        if (!granted) {
            mic.value = MicState.NEEDS_PERMISSION
        } else if (mic.value == MicState.NEEDS_PERMISSION) {
            mic.value = MicState.UNKNOWN
        }
    }

    private fun startListening() {
        if (captureJob != null) return
        error.value = null
        val capture = audio.newCapture(
            CaptureConfig(sampleRate = sampleRate, bufferFrames = BUFFER_FRAMES, source = source),
        )
        Log.i(TAG, "capture start rate=$sampleRate frames=$BUFFER_FRAMES source=$source")
        val engine = this.engine
        var buffers = 0
        var zeroRun = 0
        var lastLogNs = 0L
        captureJob = viewModelScope.launch {
            capture.asFlow()
                .flowOn(Dispatchers.Default)
                .catch { cause ->
                    val message = cause.message ?: "Microphone failed"
                    error.value = message
                    mic.value = if (message.contains("permission", ignoreCase = true)) {
                        MicState.NEEDS_PERMISSION
                    } else {
                        MicState.FAILED
                    }
                    // Let the next startListening() build a fresh capture.
                    captureJob = null
                }
                .collect { pcm ->
                    mic.value = MicState.LISTENING
                    buffers++
                    val (peak, rms) = withContext(Dispatchers.Default) { levels(pcm) }
                    zeroRun = if (peak == 0) zeroRun + 1 else 0
                    if (zeroRun == ZERO_BUFFERS_BEFORE_FALLBACK && source == MicSource.Mic) {
                        Log.w(TAG, "Mic source is digital silence; switching to Unprocessed")
                        source = MicSource.Unprocessed
                        stopListening()
                        startListening()
                        return@collect
                    }
                    val result = withContext(Dispatchers.Default) { engine.feed(pcm) }
                    val now = System.nanoTime()
                    if (now - lastLogNs > 1_000_000_000L) {
                        lastLogNs = now
                        Log.d(TAG, "buf#$buffers n=${pcm.size} peak=$peak rms=${"%.5f".format(rms)} -> " + when (result) {
                            is TunerEngine.Result.Heard -> "${"%.1f".format(result.reading.hz)} Hz ${Notes.label(result.reading.midi)} ${"%+.0f".format(result.reading.cents)}c clarity=${"%.2f".format(result.reading.clarity)}"
                            TunerEngine.Result.Silence -> "silence"
                            TunerEngine.Result.None -> "none"
                        })
                    }
                    when (result) {
                        is TunerEngine.Result.Heard -> {
                            holdJob?.cancel()
                            reading.value = result.reading
                        }
                        TunerEngine.Result.Silence -> scheduleClear()
                        TunerEngine.Result.None -> Unit
                    }
                }
        }
    }

    private fun scheduleClear() {
        if (holdJob?.isActive == true || reading.value == null) return
        holdJob = viewModelScope.launch {
            delay(HOLD_MS)
            reading.value = null
        }
    }

    private fun stopListening() {
        captureJob?.cancel()
        captureJob = null
        holdJob?.cancel()
        holdJob = null
        if (mic.value == MicState.LISTENING) mic.value = MicState.UNKNOWN
    }

    /** Peak sample (absolute, 16-bit) and RMS as a fraction of full scale. */
    private fun levels(pcm: ShortArray): Pair<Int, Double> {
        var peak = 0
        var sum = 0.0
        for (v in pcm) {
            val a = if (v < 0) -v.toInt() else v.toInt()
            if (a > peak) peak = a
            sum += v.toDouble() * v
        }
        return peak to (if (pcm.isEmpty()) 0.0 else kotlin.math.sqrt(sum / pcm.size) / 32768.0)
    }

    companion object {
        private const val TAG = "Tuner"
        /** ~1 s of all-zero buffers before giving up on the unprocessed source. */
        private const val ZERO_BUFFERS_BEFORE_FALLBACK = 50
        /** LP3 scroll wheel, as LightOS reports it to tools (LightDeviceKeys). */
        const val KEY_WHEEL_UP = 317
        const val KEY_WHEEL_DOWN = 318
        const val KEY_WHEEL_CLICK = 319
        private const val BUFFER_FRAMES = 1_024
        /** How long the last note stays up after the string stops ringing. */
        private const val HOLD_MS = 1_500L
    }
}

@InitialScreen
class TunerScreen(private val sealedActivity: SealedLightActivity) :
    LightScreen<Unit, TunerViewModel>(sealedActivity) {

    override val viewModelClass = TunerViewModel::class.java

    override fun createViewModel() = TunerViewModel(DefaultLightAudio(sealedActivity), Settings(lightContext.dataStore))

    @Composable
    override fun Content() {
        val colors by LightThemeController.colors.collectAsState()
        val mic by viewModel.mic.collectAsState()
        val error by viewModel.error.collectAsState()
        val tuning by viewModel.tuning.collectAsState()
        val a4 by viewModel.a4Hz.collectAsState()
        val locked by viewModel.lockedString.collectAsState()
        val reading by viewModel.reading.collectAsState()
        val toneString by viewModel.toneString.collectAsState()
        val permission = rememberPermissionRequestLauncher(Manifest.permission.RECORD_AUDIO)

        LightTheme(colors = colors) {
            Column(
                Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                // Before the mic is allowed there is nothing to tune yet: plain title, no tuning details.
                val needsPermission = mic == MicState.NEEDS_PERMISSION
                LightTopBar(
                    center = LightTopBarCenter.Text(
                        if (needsPermission) "TUNER" else tuning.instrument.label.uppercase(),
                    ),
                )

                // Centred when it fits; scrolls (instead of spilling over the string row) when it doesn't.
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        when (mic) {
                            MicState.NEEDS_PERMISSION -> {
                                LightText("MICROPHONE ACCESS NEEDED", LightTextVariant.Copy, align = TextAlign.Center)
                                LightText(
                                    "The tuner listens to your instrument. Nothing is recorded or sent anywhere.",
                                    LightTextVariant.Fine,
                                    lighten = true,
                                    align = TextAlign.Center,
                                    modifier = Modifier.padding(top = 0.5f.gridUnitsAsDp()),
                                )
                            }
                            MicState.FAILED -> LightText(
                                (error ?: "Microphone failed").uppercase(),
                                LightTextVariant.Copy,
                                align = TextAlign.Center,
                            )
                            else -> NoteReadout(reading, tuning)
                        }
                    }
                }

                // The string boxes only mean something once the mic is on; keep the permission prompt uncluttered.
                if (tuning.strings.isNotEmpty() && !needsPermission) {
                    StringRow(
                        tuning = tuning,
                        target = locked ?: reading?.string,
                        locked = locked,
                        sounding = toneString,
                        onTap = viewModel::tapString,
                    )
                }

                if (!needsPermission) {
                    LightText(
                        text = statusLine(mic, reading, tuning, locked, a4),
                        variant = LightTextVariant.Superfine,
                        lighten = true,
                        monospace = true,
                        align = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 0.5f.gridUnitsAsDp()),
                    )
                }

                LightBottomBar(
                    items = when (mic) {
                        MicState.NEEDS_PERMISSION -> listOf(
                            LightBarButton.Text("ALLOW", onClick = {
                                permission?.launch()
                                viewModel.recheckPermission()
                            }),
                            LightBarButton.LightIcon(LightIcons.LIST, onClick = ::openTunings),
                        )
                        else -> listOf(
                            LightBarButton.LightIcon(
                                LightIcons.SPEAKER,
                                onClick = if (tuning.strings.isEmpty()) null else ({ viewModel.playReference() }),
                            ),
                            LightBarButton.LightIcon(LightIcons.LIST, onClick = ::openTunings),
                        )
                    },
                )
            }
        }
    }

    private fun openTunings() {
        val vm = viewModel
        navigateTo({ TuningsScreen(it, vm.tuning.value, vm.a4Hz.value) }) { choice ->
            vm.applyTuning(choice.tuning, choice.a4Hz)
        }
    }
}

private fun statusLine(mic: MicState, reading: Reading?, tuning: Tuning, locked: Int?, a4: Int): String {
    val head = when {
        reading != null -> "${"%.1f".format(reading.hz)} HZ"
        mic == MicState.LISTENING -> "LISTENING"
        else -> "STARTING MIC"
    }
    val mode = when {
        tuning.strings.isEmpty() -> "CHROMATIC"
        locked != null -> "LOCKED"
        else -> "AUTO"
    }
    return "$head  ·  A4 $a4  ·  $mode"
}

@Composable
private fun NoteReadout(reading: Reading?, tuning: Tuning) {
    val colors = LightThemeTokens.colors
    if (reading == null) {
        LightText("—", LightTextVariant.Title, align = TextAlign.Center)
        LightText(
            if (tuning.strings.isEmpty()) "PLAY A NOTE" else "PLAY A STRING",
            LightTextVariant.Fine,
            lighten = true,
            align = TextAlign.Center,
            modifier = Modifier.padding(top = 0.5f.gridUnitsAsDp()),
        )
        if (tuning.strings.isNotEmpty()) {
            LightText(
                "Any note. Tap a string to lock it and hear it; tap again to unlock.",
                LightTextVariant.Superfine,
                lighten = true,
                align = TextAlign.Center,
                modifier = Modifier.padding(top = 0.25f.gridUnitsAsDp()),
            )
        }
        Spacer(Modifier.height(1f.gridUnitsAsDp()))
        CentsMeter(cents = null, inTune = false)
        return
    }
    val cents = reading.cents.roundToInt()
    val verdict = when {
        reading.inTune -> "IN TUNE"
        abs(reading.cents) > 150 -> "FAR " + if (cents < 0) "FLAT" else "SHARP"
        cents < 0 -> "FLAT"
        else -> "SHARP"
    }
    Row(verticalAlignment = Alignment.Bottom) {
        LightText(Notes.name(reading.midi), LightTextVariant.Title)
        LightText(
            Notes.octave(reading.midi).toString(),
            LightTextVariant.Subheading,
            lighten = true,
            modifier = Modifier.padding(start = 0.25f.gridUnitsAsDp(), bottom = 0.5f.gridUnitsAsDp()),
        )
    }
    Box(
        modifier = Modifier
            .padding(top = 0.25f.gridUnitsAsDp())
            .background(if (reading.inTune) colors.content else colors.background)
            .padding(horizontal = 0.75f.gridUnitsAsDp(), vertical = 0.15f.gridUnitsAsDp()),
    ) {
        LightText(
            verdict,
            LightTextVariant.Fine,
            monospace = true,
            color = if (reading.inTune) colors.background else colors.content,
        )
    }
    LightText(
        text = (if (cents > 0) "+" else "") + cents + " CENTS",
        variant = LightTextVariant.Fine,
        lighten = true,
        monospace = true,
        modifier = Modifier.padding(top = 0.25f.gridUnitsAsDp()),
    )
    Spacer(Modifier.height(1f.gridUnitsAsDp()))
    CentsMeter(cents = reading.cents, inTune = reading.inTune)
}

/** -50..+50 cents, needle in the middle when in tune. Pure black-and-white canvas. */
@Composable
private fun CentsMeter(cents: Double?, inTune: Boolean) {
    val content = LightThemeTokens.colors.content
    val faint = LightThemeTokens.colors.contentSecondary
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(5f.gridUnitsAsDp()),
    ) {
        val w = size.width
        val h = size.height
        val baseline = h * 0.55f
        val range = 50f
        fun x(c: Float) = w / 2f + (c / range) * (w / 2f - 8.dp.toPx())

        // Baseline and ticks every 10 cents; the centre and ends are taller.
        drawLine(faint, Offset(x(-range), baseline), Offset(x(range), baseline), strokeWidth = 1.dp.toPx())
        for (c in -50..50 step 10) {
            val tall = c == 0 || abs(c) == 50
            val tick = if (tall) h * 0.28f else h * 0.14f
            drawLine(
                if (c == 0) content else faint,
                Offset(x(c.toFloat()), baseline - tick),
                Offset(x(c.toFloat()), baseline + tick),
                strokeWidth = (if (c == 0) 2.dp else 1.dp).toPx(),
            )
        }
        // The in-tune window.
        val win = Reading.IN_TUNE_CENTS.toFloat()
        drawRect(
            color = if (inTune) content else faint,
            topLeft = Offset(x(-win), baseline + h * 0.3f),
            size = Size(x(win) - x(-win), 2.dp.toPx()),
        )

        if (cents != null) {
            val c = cents.toFloat().coerceIn(-range, range)
            val nx = x(c)
            val nw = 3.dp.toPx()
            drawRect(content, Offset(nx - nw / 2, h * 0.05f), Size(nw, h * 0.9f))
            // Arrowhead pointing at the centre when off-screen-ish.
            if (abs(cents) > range) {
                val dir = if (cents < 0) 1f else -1f
                val tipX = nx + dir * 10.dp.toPx()
                drawLine(content, Offset(nx, h * 0.5f), Offset(tipX, h * 0.35f), strokeWidth = 2.dp.toPx())
                drawLine(content, Offset(nx, h * 0.5f), Offset(tipX, h * 0.65f), strokeWidth = 2.dp.toPx())
            }
        }
    }
}

@Composable
private fun StringRow(
    tuning: Tuning,
    target: Int?,
    locked: Int?,
    sounding: Int?,
    onTap: (Int) -> Unit,
) {
    val colors = LightThemeTokens.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 1f.gridUnitsAsDp(), vertical = 0.5f.gridUnitsAsDp()),
        horizontalArrangement = Arrangement.spacedBy(0.5f.gridUnitsAsDp()),
    ) {
        tuning.strings.forEachIndexed { i, midi ->
            // Locked: filled. Matching the note being played (auto): a heavy outline. Else faint.
            val isLocked = i == locked
            val isMatch = !isLocked && i == target
            val fill: Color = if (isLocked) colors.content else colors.background
            val ink: Color = if (isLocked) colors.background else colors.content
            val border = when {
                i == sounding -> colors.contentSecondary
                isLocked || isMatch -> colors.content
                else -> colors.contentSecondary
            }
            Column(
                Modifier
                    .weight(1f)
                    .background(fill)
                    .border(if (isMatch) 3.dp else 1.dp, border)
                    .lightClickable { onTap(i) }
                    .padding(vertical = 0.5f.gridUnitsAsDp()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                LightText(Notes.name(midi), LightTextVariant.Subheading, color = ink)
                LightText(
                    Notes.octave(midi).toString(),
                    LightTextVariant.Superfine,
                    monospace = true,
                    color = ink,
                )
            }
        }
    }
}
