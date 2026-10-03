package ai.mytextpal.tuner

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.flow.MutableStateFlow

data class TuningChoice(val tuning: Tuning, val a4Hz: Int)

class TuningsViewModel(initial: Tuning, initialA4: Int) : LightViewModel<TuningChoice>() {
    val tuning = MutableStateFlow(initial)
    val a4Hz = MutableStateFlow(initialA4)

    fun cycleA4() {
        val choices = Settings.A4_CHOICES
        val i = choices.indexOf(a4Hz.value)
        a4Hz.value = choices[(i + 1) % choices.size]
    }
}

/** Pick a tuning (tap = choose and go back) or nudge the A4 reference. */
class TuningsScreen(
    sealedActivity: SealedLightActivity,
    private val initial: Tuning,
    private val initialA4: Int,
) : LightScreen<TuningChoice, TuningsViewModel>(sealedActivity) {

    override val viewModelClass = TuningsViewModel::class.java
    override fun createViewModel() = TuningsViewModel(initial, initialA4)

    private fun finish(tuning: Tuning = viewModel.tuning.value) {
        goBack(TuningChoice(tuning, viewModel.a4Hz.value))
    }

    override fun goBack(result: TuningChoice?) {
        super.goBack(result ?: TuningChoice(viewModel.tuning.value, viewModel.a4Hz.value))
    }

    @Composable
    override fun Content() {
        val colors by LightThemeController.colors.collectAsState()
        val current by viewModel.tuning.collectAsState()
        val a4 by viewModel.a4Hz.collectAsState()

        LightTheme(colors = colors) {
            Column(
                Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { finish() }),
                    center = LightTopBarCenter.Text("Tunings"),
                )
                LightScrollView(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                ) {
                    Instrument.entries.forEach { instrument ->
                        LightText(
                            instrument.label.uppercase(),
                            LightTextVariant.Superfine,
                            lighten = true,
                            monospace = true,
                            modifier = Modifier.padding(top = 1f.gridUnitsAsDp(), bottom = 0.25f.gridUnitsAsDp()),
                        )
                        Tunings.ALL.filter { it.instrument == instrument }.forEach { tuning ->
                            TuningRow(
                                title = (if (tuning == current) "▸ " else "") + tuning.name,
                                subtitle = tuning.strings.takeIf { it.isNotEmpty() }
                                    ?.joinToString("  ") { Notes.label(it) }
                                    ?: "Shows the nearest note to whatever you play",
                                onClick = { finish(tuning) },
                            )
                        }
                    }
                    LightText(
                        "REFERENCE",
                        LightTextVariant.Superfine,
                        lighten = true,
                        monospace = true,
                        modifier = Modifier.padding(top = 1f.gridUnitsAsDp(), bottom = 0.25f.gridUnitsAsDp()),
                    )
                    TuningRow(
                        title = "A4 = $a4 Hz",
                        subtitle = "Tap to change. 440 is standard.",
                        onClick = viewModel::cycleA4,
                    )
                }
            }
        }
    }
}

@Composable
private fun TuningRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .lightClickable(onClick = onClick)
            .padding(vertical = 0.6f.gridUnitsAsDp()),
    ) {
        LightText(text = title, variant = LightTextVariant.Copy, maxLines = 1, overflow = TextOverflow.Ellipsis)
        LightText(text = subtitle, variant = LightTextVariant.Fine, lighten = true, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
