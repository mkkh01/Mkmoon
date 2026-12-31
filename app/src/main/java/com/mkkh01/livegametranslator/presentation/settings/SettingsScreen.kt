package com.mkkh01.livegametranslator.presentation.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mkkh01.livegametranslator.R
import com.mkkh01.livegametranslator.data.OverlayPositionMode
import com.mkkh01.livegametranslator.data.TranslationEngineType
import com.mkkh01.livegametranslator.data.TranslatorSettings
import com.mkkh01.livegametranslator.presentation.theme.LgtError
import com.mkkh01.livegametranslator.presentation.theme.LgtMuted
import com.mkkh01.livegametranslator.presentation.theme.LgtPrimary
import com.mkkh01.livegametranslator.translation.Languages

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val modelState by viewModel.modelState.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SettingsCard(stringResource(R.string.settings_translation)) {
                LanguagePicker(
                    label = stringResource(R.string.source_language),
                    selected = settings.sourceLanguage,
                    options = Languages.sourceOptions().map { it.code to it.displayName },
                    onSelected = viewModel::setSourceLanguage,
                )
                LanguagePicker(
                    label = stringResource(R.string.target_language),
                    selected = settings.targetLanguage,
                    options = Languages.targetOptions().map { it.code to it.displayName },
                    onSelected = viewModel::setTargetLanguage,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                Text(
                    stringResource(R.string.translation_engine),
                    style = MaterialTheme.typography.bodyLarge,
                )
                EngineOption(
                    title = stringResource(R.string.engine_ondevice),
                    hint = stringResource(R.string.engine_ondevice_hint),
                    selected = settings.engine == TranslationEngineType.ON_DEVICE,
                    onSelect = { viewModel.setEngine(TranslationEngineType.ON_DEVICE) },
                )
                EngineOption(
                    title = stringResource(R.string.engine_google),
                    hint = stringResource(R.string.engine_google_hint),
                    selected = settings.engine == TranslationEngineType.GOOGLE_WEB,
                    onSelect = { viewModel.setEngine(TranslationEngineType.GOOGLE_WEB) },
                )
                EngineOption(
                    title = stringResource(R.string.engine_mymemory),
                    hint = stringResource(R.string.engine_mymemory_hint),
                    selected = settings.engine == TranslationEngineType.MYMEMORY,
                    onSelect = { viewModel.setEngine(TranslationEngineType.MYMEMORY) },
                )
                EngineOption(
                    title = stringResource(R.string.engine_remote),
                    hint = stringResource(R.string.engine_remote_hint),
                    selected = settings.engine == TranslationEngineType.REMOTE,
                    onSelect = { viewModel.setEngine(TranslationEngineType.REMOTE) },
                )
                if (settings.engine == TranslationEngineType.REMOTE) {
                    OutlinedTextField(
                        value = settings.remoteUrl,
                        onValueChange = viewModel::setRemoteUrl,
                        label = { Text(stringResource(R.string.remote_url)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = settings.remoteApiKey,
                        onValueChange = viewModel::setRemoteApiKey,
                        label = { Text(stringResource(R.string.remote_api_key)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.remote_warning),
                        color = LgtError,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Button(onClick = viewModel::prepareModel) {
                    Text(stringResource(R.string.download_model))
                }
                when (modelState) {
                    ModelPreparationState.WORKING -> Text(
                        stringResource(R.string.status_starting),
                        color = LgtMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )

                    ModelPreparationState.READY -> Text(
                        stringResource(R.string.model_ready),
                        color = LgtPrimary,
                        style = MaterialTheme.typography.bodySmall,
                    )

                    ModelPreparationState.FAILED -> Text(
                        stringResource(R.string.error_translation),
                        color = LgtError,
                        style = MaterialTheme.typography.bodySmall,
                    )

                    ModelPreparationState.IDLE -> Unit
                }
            }

            SettingsCard(stringResource(R.string.settings_display)) {
                SliderRow(
                    label = stringResource(R.string.text_size),
                    value = settings.textSizeSp,
                    range = TranslatorSettings.MIN_TEXT_SIZE..TranslatorSettings.MAX_TEXT_SIZE,
                    steps = 10,
                    onValueChange = viewModel::setTextSize,
                )
                Text(stringResource(R.string.text_color), style = MaterialTheme.typography.bodyLarge)
                ColorPicker(
                    selected = settings.textColorArgb,
                    onSelected = viewModel::setTextColor,
                )
                SliderRow(
                    label = stringResource(R.string.background_transparency),
                    value = settings.backgroundAlpha,
                    range = 0f..1f,
                    steps = 7,
                    onValueChange = viewModel::setBackgroundAlpha,
                )
                Text(stringResource(R.string.position_mode), style = MaterialTheme.typography.bodyLarge)
                OverlayPositionMode.entries.forEach { mode ->
                    RadioRow(
                        title = when (mode) {
                            OverlayPositionMode.AT_TEXT -> stringResource(R.string.position_at_text)
                            OverlayPositionMode.TOP_CENTER -> stringResource(R.string.position_top)
                            OverlayPositionMode.BOTTOM_CENTER -> stringResource(R.string.position_bottom)
                        },
                        selected = settings.positionMode == mode,
                        onSelect = { viewModel.setPositionMode(mode) },
                    )
                }
                SwitchRow(
                    title = stringResource(R.string.cover_original),
                    hint = stringResource(R.string.cover_original_hint),
                    checked = settings.coverOriginal,
                    onCheckedChange = viewModel::setCoverOriginal,
                )
            }

            SettingsCard(stringResource(R.string.settings_performance)) {
                SliderRow(
                    label = stringResource(R.string.analysis_rate),
                    value = settings.analysisFps.toFloat(),
                    range = TranslatorSettings.MIN_FPS.toFloat()..TranslatorSettings.MAX_FPS.toFloat(),
                    steps = TranslatorSettings.MAX_FPS - TranslatorSettings.MIN_FPS - 1,
                    onValueChange = { viewModel.setAnalysisFps(it.toInt()) },
                )
                Text(stringResource(R.string.capture_scale), style = MaterialTheme.typography.bodyLarge)
                listOf(
                    Triple(2, R.string.capture_scale_half, stringResource(R.string.capture_scale_half)),
                    Triple(3, R.string.capture_scale_third, stringResource(R.string.capture_scale_third)),
                    Triple(1, R.string.capture_scale_full, stringResource(R.string.capture_scale_full)),
                ).forEach { (scale, _, label) ->
                    RadioRow(
                        title = label,
                        selected = settings.captureScale == scale,
                        onSelect = { viewModel.setCaptureScale(scale) },
                    )
                }
                SwitchRow(
                    title = stringResource(R.string.game_mode),
                    hint = stringResource(R.string.game_mode_hint),
                    checked = settings.gameMode,
                    onCheckedChange = viewModel::setGameMode,
                )
                SwitchRow(
                    title = stringResource(R.string.battery_saver),
                    hint = stringResource(R.string.battery_saver_hint),
                    checked = settings.batterySaver,
                    onCheckedChange = viewModel::setBatterySaver,
                )
            }

            SettingsCard(stringResource(R.string.settings_privacy)) {
                SwitchRow(
                    title = stringResource(R.string.diagnostics_logging),
                    hint = stringResource(R.string.diagnostics_logging_hint),
                    checked = settings.diagnosticsLogging,
                    onCheckedChange = viewModel::setDiagnosticsLogging,
                )
                OutlinedButton(onClick = viewModel::clearLocalData) {
                    Text(stringResource(R.string.clear_everything))
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun LanguagePicker(
    label: String,
    selected: String,
    options: List<Pair<String, String>>,
    onSelected: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Box {
            OutlinedButton(onClick = { expanded = true }) { Text(Languages.displayName(selected)) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (code, name) ->
                    DropdownMenuItem(
                        text = { Text(name) },
                        onClick = {
                            expanded = false
                            onSelected(code)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun EngineOption(
    title: String,
    hint: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Column(modifier = Modifier.padding(start = 4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = LgtMuted)
        }
    }
}

@Composable
private fun RadioRow(title: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(title, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun SwitchRow(
    title: String,
    hint: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (hint != null) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = LgtMuted)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = if (range.endInclusive <= 1f) {
                    "${(value * 100).toInt()}%"
                } else {
                    value.toInt().toString()
                },
                style = MaterialTheme.typography.bodyMedium,
                color = LgtMuted,
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps.coerceAtLeast(0),
        )
    }
}

@Composable
private fun ColorPicker(selected: Int, onSelected: (Int) -> Unit) {
    val colors = listOf(
        0xFFFFFFFF.toInt(),
        0xFFFFE082.toInt(),
        0xFF3DDC97.toInt(),
        0xFF7FB2E5.toInt(),
        0xFFFF8A80.toInt(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        colors.forEach { color ->
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(Color(color), CircleShape)
                    .border(
                        width = if (color == selected) 3.dp else 1.dp,
                        color = if (color == selected) LgtPrimary else Color(0x33000000),
                        shape = CircleShape,
                    )
                    .clickable { onSelected(color) },
            )
        }
    }
}
