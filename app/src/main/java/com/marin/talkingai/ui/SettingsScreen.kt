package com.marin.talkingai.ui

import android.content.Intent
import android.net.Uri
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marin.talkingai.data.Prefs
import com.marin.talkingai.data.ReplyLanguage

@Composable
fun SettingsScreen(vm: MarinViewModel) {
    val context = LocalContext.current
    val back = {
        vm.saveSettings()
        vm.screen = Screen.CHAT
    }
    Column(Modifier.fillMaxSize().background(NightBrown).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Header("Settings / সেটিংস", onBack = back)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Section("Claude API key") {
                var show by remember { mutableStateOf(false) }
                OutlinedTextField(
                    value = vm.apiKey,
                    onValueChange = { vm.apiKey = it },
                    label = { Text("sk-ant-…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { show = !show }) {
                            Icon(if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = null)
                        }
                    },
                )
                Hint("মারিনের মস্তিষ্ক Claude AI। console.anthropic.com থেকে একটি API key তৈরি করে এখানে পেস্ট করুন। Key শুধু আপনার ফোনেই থাকে।\nMarin's brain is Claude. Create a key at console.anthropic.com and paste it here. It stays on your phone.")
                TextButton(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.anthropic.com/settings/keys")))
                }) { Text("Get an API key →") }
            }

            Section("Your name / আপনার নাম") {
                OutlinedTextField(
                    value = vm.userName,
                    onValueChange = { vm.userName = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("e.g. Moshiur") },
                )
            }

            Section("Marin replies in / মারিন কোন ভাষায় বলবে") {
                ReplyLanguage.entries.forEach { lang ->
                    RadioRow(lang.label, vm.replyLanguage == lang) { vm.replyLanguage = lang }
                }
            }

            Section("Voice / কণ্ঠ") {
                SwitchRow("Marin speaks her replies / কথা বলবে", vm.voiceEnabled) { vm.voiceEnabled = it }
                SwitchRow("Hands-free talk (mic opens after she speaks)", vm.autoListen) { vm.autoListen = it }
                Text("Pitch (sweetness): ${"%.2f".format(vm.pitch)}", fontSize = 14.sp)
                Slider(value = vm.pitch, onValueChange = { vm.pitch = it }, valueRange = 0.7f..1.6f)
                Text("Speed: ${"%.2f".format(vm.speechRate)}", fontSize = 14.sp)
                Slider(value = vm.speechRate, onValueChange = { vm.speechRate = it }, valueRange = 0.6f..1.5f)

                VoicePicker(
                    title = "Bangla voice / বাংলা কণ্ঠ",
                    names = vm.voice.voicesFor(true).map { it.name },
                    selected = vm.banglaVoice,
                    onSelect = { vm.banglaVoice = it },
                    onTest = { vm.testVoice(true) },
                )
                VoicePicker(
                    title = "English voice",
                    names = vm.voice.voicesFor(false).map { it.name },
                    selected = vm.englishVoice,
                    onSelect = { vm.englishVoice = it },
                    onTest = { vm.testVoice(false) },
                )
                if (vm.voiceReady && vm.voice.voicesFor(true).isEmpty()) {
                    Hint("এই ফোনে বাংলা কণ্ঠ পাওয়া যায়নি। Google Text-to-Speech-এ বাংলা (Bangladesh) voice ডাউনলোড করুন।\nNo Bangla voice found. Install the Bangla voice in Google Text-to-Speech.")
                }
                OutlinedButton(onClick = {
                    try {
                        context.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                    } catch (e: Exception) {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.tts")))
                    }
                }) { Text("Download more voices / আরও কণ্ঠ") }
                Hint("সবচেয়ে সুন্দর কণ্ঠের জন্য Google Speech Services (Google TTS) ব্যবহার করুন এবং বিভিন্ন voice 'Test' করে দেখুন।\nFor the nicest voice use Google Speech Services and try each voice with Test.")
            }

            Section("AI model") {
                Prefs.MODELS.forEach { (id, label) ->
                    RadioRow(label, vm.model == id) { vm.model = id }
                }
            }

            Button(onClick = back, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text("Save / সেভ করুন", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun Header(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(CardBrown).padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = MarinGold)
    }
}

@Composable
fun Section(title: String, content: @Composable () -> Unit) {
    Surface(color = CardBrown, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.Bold, color = MarinPink, fontSize = 16.sp)
            content()
        }
    }
}

@Composable
fun Hint(text: String) {
    Text(text, fontSize = 12.sp, color = SoftText.copy(alpha = 0.7f), lineHeight = 17.sp)
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, fontSize = 15.sp)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun VoicePicker(
    title: String,
    names: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    onTest: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.weight(1f)) {
            Text(selected.ifBlank { "Auto (best female voice)" }, maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Auto (best female voice)") }, onClick = { onSelect(""); open = false })
            names.forEachIndexed { i, n ->
                DropdownMenuItem(text = { Text("${i + 1}. $n") }, onClick = { onSelect(n); open = false })
            }
        }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onTest) { Text("Test") }
    }
}
