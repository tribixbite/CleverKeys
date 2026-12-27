package tribixbite.cleverkeys.ui.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig
import tribixbite.cleverkeys.ui.settings.CollapsibleSettingsSection
import tribixbite.cleverkeys.ui.settings.SettingsSwitch
import tribixbite.cleverkeys.ui.settings.io.onGeminiTranslateEnabledChanged
import tribixbite.cleverkeys.ui.settings.io.onGeminiTranslateEngineChanged
import tribixbite.cleverkeys.ui.settings.io.onGeminiTranslateStyleChanged
import tribixbite.cleverkeys.ui.settings.io.onGeminiTranslateTargetChanged
import tribixbite.cleverkeys.ui.settings.io.refreshVoiceInputState
import tribixbite.cleverkeys.ui.settings.searchTarget

/**
 * Settings → Translation: dedicated section for 1-second hold-to-translate options
 * (target language, Live vs 2-Step Accurate engine, and Santai / Formal style).
 */
@Composable
internal fun SettingsActivity.TranslationSection() {
    LaunchedEffect(Unit) { refreshVoiceInputState(this@TranslationSection) }

    CollapsibleSettingsSection(
        title = stringResource(R.string.settings_section_translation),
        expanded = translateSectionExpanded,
        onExpandChange = { translateSectionExpanded = it },
        sectionId = "translation",
    ) {
        Text(
            text = stringResource(R.string.translation_section_intro),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp),
        )

        if (!voiceGeminiHasKey || !voiceGeminiEnabled) {
            Text(
                text = stringResource(R.string.translation_needs_gemini_hint),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }

        SettingsSwitch(
            title = stringResource(R.string.voice_gemini_translate_title),
            description = stringResource(R.string.voice_gemini_translate_desc),
            checked = voiceGeminiTranslateEnabled,
            highlightId = "voice_gemini_translate_title",
            onCheckedChange = { enabled ->
                onGeminiTranslateEnabledChanged(this@TranslationSection, enabled)
            },
        )

        if (voiceGeminiTranslateEnabled) {
            var translateMenuExpanded by remember { mutableStateOf(false) }
            val currentTargetLabel = GeminiVoiceConfig.TRANSLATE_TARGET_OPTIONS
                .firstOrNull { it.first == voiceGeminiTranslateTarget }?.second
                ?: voiceGeminiTranslateTarget.ifEmpty { "English (en)" }

            Spacer(modifier = Modifier.height(6.dp))
            OutlinedButton(
                onClick = { translateMenuExpanded = true },
                modifier = Modifier.fillMaxWidth().then(searchTarget("voice_gemini_translate_target_button")),
            ) {
                Text(stringResource(R.string.voice_gemini_translate_target_button, currentTargetLabel))
            }
            DropdownMenu(
                expanded = translateMenuExpanded,
                onDismissRequest = { translateMenuExpanded = false },
            ) {
                GeminiVoiceConfig.TRANSLATE_TARGET_OPTIONS.forEach { (code, label) ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        onClick = {
                            translateMenuExpanded = false
                            onGeminiTranslateTargetChanged(this@TranslationSection, code)
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.voice_gemini_translate_engine_title),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.then(searchTarget("voice_gemini_translate_engine_title")),
            )
            val isTwoStep = voiceGeminiTranslateEngine != GeminiVoiceConfig.ENGINE_LIVE
            Text(
                text = stringResource(
                    if (isTwoStep) R.string.voice_gemini_translate_engine_two_step_desc
                    else R.string.voice_gemini_translate_engine_live_desc
                ),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val selectedColors = ButtonDefaults.buttonColors()
                val unselectedColors = ButtonDefaults.outlinedButtonColors()
                Button(
                    onClick = {
                        onGeminiTranslateEngineChanged(this@TranslationSection, GeminiVoiceConfig.ENGINE_LIVE)
                    },
                    colors = if (!isTwoStep) selectedColors else unselectedColors,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.voice_gemini_translate_engine_live)) }
                Button(
                    onClick = {
                        onGeminiTranslateEngineChanged(this@TranslationSection, GeminiVoiceConfig.ENGINE_TWO_STEP)
                    },
                    colors = if (isTwoStep) selectedColors else unselectedColors,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.voice_gemini_translate_engine_two_step)) }
            }

            if (isTwoStep) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.voice_gemini_translate_style_title),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.then(searchTarget("voice_gemini_translate_style_title")),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val isFormal = voiceGeminiTranslateStyle == GeminiVoiceConfig.STYLE_FORMAL
                    val selectedColors = ButtonDefaults.buttonColors()
                    val unselectedColors = ButtonDefaults.outlinedButtonColors()
                    Button(
                        onClick = {
                            onGeminiTranslateStyleChanged(this@TranslationSection, GeminiVoiceConfig.STYLE_CASUAL)
                        },
                        colors = if (!isFormal) selectedColors else unselectedColors,
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.voice_gemini_translate_style_casual)) }
                    Button(
                        onClick = {
                            onGeminiTranslateStyleChanged(this@TranslationSection, GeminiVoiceConfig.STYLE_FORMAL)
                        },
                        colors = if (isFormal) selectedColors else unselectedColors,
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.voice_gemini_translate_style_formal)) }
                }
            }
        }
    }
}
