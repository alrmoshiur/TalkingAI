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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marin.talkingai.data.Prefs
import com.marin.talkingai.data.ReplyLanguage
import com.marin.talkingai.data.VoiceEngine
import com.marin.talkingai.voice.VoiceServer

@Composable
fun SettingsScreen(vm: MarinViewModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val back = {
        vm.saveSettings()
        vm.screen = Screen.HOME
    }
    fun open(url: String) = try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: Exception) {
        vm.showNotice("Open this in your browser: $url", 8000)
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.refreshProblemReport() }

    Column(Modifier.fillMaxSize().background(NightBrown).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Header("Settings / সেটিংস", onBack = back)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Section("Claude API key (Marin's brain)") {
                SecretField(vm.apiKey, { vm.apiKey = it }, "sk-ant-…")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = {
                        clipboard.getText()?.text?.let { vm.apiKey = Prefs.cleanKey(it) }
                    }) { Text("Paste / পেস্ট") }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { vm.testApiKey() }, enabled = vm.keyTest != "") {
                        Text(if (vm.keyTest == "") "Testing…" else "Test key / পরীক্ষা")
                    }
                }
                when (val r = vm.keyTest) {
                    null, "" -> {}
                    "ok" -> Text("✓ Key কাজ করছে! Saved. · The key works!", color = Color(0xFF8BE39A), fontWeight = FontWeight.Bold)
                    else -> Text(r, color = Color(0xFFFFA4A4), fontSize = 13.sp, lineHeight = 18.sp)
                }
                Hint("console.anthropic.com → API Keys → Create Key। শুধু key-টা কপি করুন (sk-ant- দিয়ে শুরু)। পুরো cURL কপি করলেও চলবে — অ্যাপ নিজেই key বের করে নেবে। Key শুধু আপনার ফোনেই থাকে।\nCopy the key (it starts with sk-ant-). Pasting the whole cURL command also works. The key stays on your phone.")
                TextButton(onClick = { open("https://console.anthropic.com/settings/keys") }) { Text("Get a Claude API key →") }
                TextButton(onClick = { open("https://console.anthropic.com/settings/billing") }) { Text("Add credit (Billing) →") }
            }

            Section("🌐 অন্য API গেটওয়ে · Other API gateway") {
                SwitchRow("Claude key-এর বদলে গেটওয়ে ব্যবহার করো · Use a gateway instead of a Claude key", vm.useGateway) { vm.useGateway = it }
                if (vm.useGateway) {
                    Hint("যে সার্ভিস Claude (Anthropic Messages) API-এর মতো কাজ করে, তার লিংক ও key দিন — যেমন https://example.com/। অ্যাপ নিজে থেকে …/v1/messages-এ পাঠাবে।\n⚠️ এটা Anthropic-এর নিজের সার্ভিস নয়: আপনার সব কথা, নাম ও স্মৃতি ওই সার্ভিসের মাধ্যমে যাবে। যাকে বিশ্বাস করেন শুধু তাকেই ব্যবহার করুন।")
                    OutlinedTextField(
                        value = vm.gatewayUrl,
                        onValueChange = { vm.gatewayUrl = it.trim() },
                        label = { Text("Gateway base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SecretField(vm.gatewayKey, { vm.gatewayKey = it }, "Gateway API key")
                    OutlinedButton(onClick = {
                        clipboard.getText()?.text?.let { vm.gatewayKey = it.replace(Regex("\\s+"), "") }
                    }) { Text("Paste key / পেস্ট") }
                    Text("Key পাঠানোর ধরন · Auth scheme", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    RadioRow("x-api-key", !vm.gatewayBearer) { vm.gatewayBearer = false }
                    RadioRow("Authorization: Bearer", vm.gatewayBearer) { vm.gatewayBearer = true }
                    OutlinedTextField(
                        value = vm.gatewayModel,
                        onValueChange = { vm.gatewayModel = it.trim() },
                        label = { Text("Model name (খালি = নিচের model)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(onClick = { vm.testApiKey() }, enabled = vm.keyTest != "") {
                        Text(if (vm.keyTest == "") "Testing…" else "Test gateway / পরীক্ষা")
                    }
                    when (val r = vm.keyTest) {
                        null, "" -> {}
                        "ok" -> Text("✓ গেটওয়ে কাজ করছে! Saved. · The gateway works!", color = Color(0xFF8BE39A), fontWeight = FontWeight.Bold)
                        else -> Text(r, color = Color(0xFFFFA4A4), fontSize = 13.sp, lineHeight = 18.sp)
                    }
                }
            }

            Section("AI model · খরচ / cost") {
                Prefs.MODELS.forEach { m ->
                    Row(Modifier.fillMaxWidth().clickable { vm.model = m.id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = vm.model == m.id, onClick = { vm.model = m.id })
                        Column {
                            Text(m.label, fontSize = 15.sp)
                            Text(m.cost, fontSize = 12.sp, color = MarinGold)
                        }
                    }
                }
                Hint("কম খরচে চালাতে Haiku বেছে নিন — কথাবার্তার জন্য যথেষ্ট ভালো। Prompt caching চালু আছে, তাই পুরোনো কথা আবার পাঠাতে খরচ অনেক কম।\nFor the lowest cost choose Haiku. Prompt caching is on, so the conversation history is billed at a tenth of the price.")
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

            Section("🔊 কণ্ঠের উৎস · Voice source") {
                RadioRow("Auto — সবচেয়ে ভালোটা (Cartesia → সার্ভার → Azure → ফোন)", vm.voiceSource == "auto") { vm.voiceSource = "auto" }
                RadioRow("Cartesia AI — সবচেয়ে বাস্তব কণ্ঠ · Most natural", vm.voiceSource == "cartesia") { vm.voiceSource = "cartesia" }
                RadioRow("ফোনের কণ্ঠ — ফ্রি ও আনলিমিটেড (ইন্টারনেট ছাড়াও) · Phone voice, unlimited", vm.voiceSource == "phone") { vm.voiceSource = "phone" }
                RadioRow("আমার Gemini ভয়েস সার্ভার · My voice server", vm.voiceSource == "server") { vm.voiceSource = "server" }
                RadioRow("Azure", vm.voiceSource == "azure") { vm.voiceSource = "azure" }
                Hint("ব্রাউজারের 'নেটিভ' কণ্ঠ আসলে কম্পিউটারের নিজের স্পিচ ইঞ্জিন। ফোনে একই জিনিস হলো ফোনের Text-to-Speech — এটা ফ্রি, কোনো লিমিট নেই। Gemini-র কোটা শেষ হলে অ্যাপ নিজেই ১০ মিনিটের জন্য ফোনের কণ্ঠে চলে যায়।")

                // Phone voice check
                val engine = vm.voice.phone.engineInUse()
                val bnVoices = vm.voice.phone.voicesFor(true)
                val bnMissing = vm.voice.phone.languageMissing(true)
                val ok = engine.isNotBlank() && bnVoices.isNotEmpty() && !bnMissing
                Text("ফোনের কণ্ঠ পরীক্ষা · Phone voice check", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text(
                    "ইঞ্জিন: ${engine.ifBlank { "নেই / none" }}" +
                        (if (engine == "com.google.android.tts") " (Google ✓)" else "") +
                        "\nবাংলা কণ্ঠ: " + (if (ok) "আছে ✓ (${bnVoices.size}টি)" else "নেই ✗"),
                    fontSize = 13.sp,
                    color = if (ok) Color(0xFF8BE39A) else Color(0xFFFFC27A),
                )
                if (!ok) {
                    Hint("১) নিচের বোতাম চেপে 'Speech Recognition & Synthesis from Google' ইনস্টল করুন (ফ্রি)।\n২) 'বাংলা কণ্ঠ ডাউনলোড' চেপে Bangla (Bangladesh) ডাউনলোড করুন।\n৩) 'ফোনের কণ্ঠ সেটিং'-এ গিয়ে Preferred engine হিসেবে Google বেছে নিন, তারপর অ্যাপ বন্ধ করে আবার খুলুন।\nPlay Store না থাকলে (চীনা vivo) Google-এর অফিসিয়াল 'Speech Services by Google' অ্যাপটা নিরাপদ উৎস থেকে ইনস্টল করুন।")
                }
                OutlinedButton(onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.tts")))
                    } catch (e: Exception) {
                        open("https://play.google.com/store/apps/details?id=com.google.android.tts")
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Google স্পিচ ইঞ্জিন ইনস্টল · Install Google speech") }
                OutlinedButton(onClick = {
                    try {
                        context.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply {
                            if (engine.isNotBlank()) setPackage(engine)
                        })
                    } catch (e: Exception) {
                        try { context.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) } catch (_: Exception) {
                            vm.showNotice("ভয়েস ডাউনলোড পাতা খোলা গেল না · Couldn't open voice downloads")
                        }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("বাংলা কণ্ঠ ডাউনলোড · Download Bangla voice") }
                OutlinedButton(onClick = {
                    try {
                        context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                    } catch (e: Exception) {
                        vm.showNotice("Settings → Accessibility → Text-to-speech খুলুন · Open it from phone Settings")
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("ফোনের কণ্ঠ সেটিং · Phone voice settings") }
                Button(onClick = {
                    vm.saveSettings()
                    vm.testVoice(true)
                }) { Text("শুনে দেখুন · Test voice") }
            }

            Section("✨ Cartesia AI — খুব স্বাভাবিক কণ্ঠ") {
                Hint("Cartesia-র Sonic কণ্ঠ বাংলা ও ইংরেজি দুটোই খুব স্বাভাবিকভাবে বলে, মুড অনুযায়ী আবেগ (খুশি, লজ্জা, অবাক…) দেয়, আর খুব দ্রুত। play.cartesia.ai → API Keys থেকে key (sk_car_…) নিন। ফ্রি প্ল্যানে মাসে কিছু ক্রেডিট থাকে (১ অক্ষর ≈ ১ ক্রেডিট); শেষ হলে অ্যাপ নিজে থেকেই অন্য কণ্ঠে চলে যাবে।\nGet a key at play.cartesia.ai. When credits run out, the app falls back to another voice automatically.")
                SecretField(vm.cartesiaKey, { vm.cartesiaKey = it }, "sk_car_…")
                OutlinedButton(onClick = {
                    clipboard.getText()?.text?.let { vm.cartesiaKey = it.replace(Regex("\\s+"), "") }
                }) { Text("Paste / পেস্ট") }
                Text("${vm.character.nameBn}-এর কণ্ঠ · Voice for ${vm.character.name}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { vm.loadCartesiaVoices(true) }, enabled = vm.cartesiaStatus != "") { Text("বাংলা কণ্ঠ") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { vm.loadCartesiaVoices(false) }, enabled = vm.cartesiaStatus != "") { Text("English voices") }
                }
                if (vm.cartesiaVoices.isNotEmpty()) {
                    var pickerOpen by remember { mutableStateOf(false) }
                    OutlinedButton(onClick = { pickerOpen = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(vm.cartesiaVoiceName.ifBlank { "কণ্ঠ বেছে নিন · Choose a voice" }, maxLines = 1)
                    }
                    DropdownMenu(expanded = pickerOpen, onDismissRequest = { pickerOpen = false }) {
                        vm.cartesiaVoices.forEach { v ->
                            val tag = when (v.gender) { "feminine" -> "♀ "; "masculine" -> "♂ "; else -> "" }
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(tag + v.name, fontWeight = FontWeight.SemiBold)
                                        if (v.description.isNotBlank()) Text(v.description, fontSize = 12.sp, color = SoftText.copy(alpha = 0.7f))
                                    }
                                },
                                onClick = { vm.chooseCartesiaVoice(v); pickerOpen = false },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = vm.cartesiaVoice,
                    onValueChange = { vm.cartesiaVoice = it.trim(); vm.cartesiaVoiceName = "" },
                    label = { Text("Voice ID (অথবা নিজে পেস্ট করুন)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = { vm.testCartesia() }, enabled = vm.cartesiaStatus != "") {
                    Text(if (vm.cartesiaStatus == "") "অপেক্ষা করুন… · Working…" else "Test Cartesia voice")
                }
                when (val r = vm.cartesiaStatus) {
                    null, "" -> {}
                    "ok" -> Text("✓ Cartesia কাজ করছে! · Cartesia works!", color = Color(0xFF8BE39A), fontWeight = FontWeight.Bold)
                    else -> Text(r, color = Color(0xFFFFA4A4), fontSize = 13.sp, lineHeight = 18.sp)
                }
                Hint("নিজের কণ্ঠ Cartesia-তে ক্লোন করতে: 🎙️ নিজের কণ্ঠ → 'Cartesia-তে ক্লোন করুন'।")
                TextButton(onClick = { open("https://play.cartesia.ai/keys") }) { Text("Get a Cartesia API key →") }
            }

            Section("🎧 আপনার Gemini ভয়েস সার্ভার · Your voice server") {
                Hint("আপনার AI Studio-র TTS অ্যাপের public লিংক দিন (…/api/v1)। চালু থাকলে চরিত্ররা এই সার্ভারের Gemini কণ্ঠে কথা বলবে — বাংলা খুব স্বাভাবিক শোনায়।\nগুরুত্বপূর্ণ: 'ais-dev-…' লিংক প্রাইভেট, অ্যাপ থেকে কাজ করে না। AI Studio → Deploy app (Cloud Run) করে পাওয়া লিংক দিন।")
                OutlinedTextField(
                    value = vm.voiceServerUrl,
                    onValueChange = { vm.voiceServerUrl = it.trim() },
                    label = { Text("https://…run.app/api/v1") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Picker(
                    "${vm.character.nameBn}-এর কণ্ঠ · Voice for ${vm.character.name}",
                    VoiceServer.VOICES,
                    vm.serverVoice,
                    { vm.serverVoice = it },
                    { vm.testVoiceServer() },
                )
                when (val r = vm.serverTest) {
                    null -> {}
                    "" -> Text("পরীক্ষা হচ্ছে… · Testing…", fontSize = 13.sp)
                    "ok" -> Text("✓ ভয়েস সার্ভার কাজ করছে! · Voice server works!", color = Color(0xFF8BE39A), fontWeight = FontWeight.Bold)
                    else -> Text(r, color = Color(0xFFFFA4A4), fontSize = 13.sp, lineHeight = 18.sp)
                }
                if (vm.voiceServerUrl.isNotBlank()) {
                    TextButton(onClick = { vm.voiceServerUrl = "" }) { Text("ভয়েস সার্ভার বন্ধ করুন · Turn off") }
                }
            }

            Section("Azure Speech — সুন্দর কণ্ঠ ও শোনা (সব ফোনে কাজ করে)") {
                Hint("মারিনের মিষ্টি বাংলা কণ্ঠ (Nabanita) আর আপনার কথা বোঝা — দুটোই Microsoft Azure দিয়ে হয়, ফোনে Google সার্ভিস না থাকলেও। Free (F0) প্ল্যানে প্রতি মাসে ৫ লাখ অক্ষর কণ্ঠ + ৫ ঘণ্টা শোনা ফ্রি।\n\nকীভাবে: portal.azure.com → Create a resource → 'Speech' → Pricing tier: Free F0 → Create → 'Keys and Endpoint' থেকে KEY 1 আর Location/Region কপি করুন।")
                SecretField(vm.azureKey, { vm.azureKey = it.trim() }, "Azure Speech KEY 1")
                OutlinedTextField(
                    value = vm.azureRegion,
                    onValueChange = { vm.azureRegion = it.trim().lowercase().replace(" ", "") },
                    label = { Text("Region / Location (e.g. southeastasia, eastus, centralindia)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { open("https://portal.azure.com/#create/Microsoft.CognitiveServicesSpeechServices") }) {
                    Text("Create a free Azure Speech key →")
                }
                if (vm.azureKey.isNotBlank()) {
                    Text("✓ Azure চালু — কণ্ঠ ও শোনা দুটোই Azure দিয়ে হবে", color = Color(0xFF8BE39A), fontSize = 13.sp)
                }
                Picker(
                    "Bangla voice for ${vm.character.nameBn}",
                    Prefs.AZURE_BANGLA,
                    vm.azureBanglaVoice,
                    { vm.azureBanglaVoice = it },
                    { vm.testVoice(true) },
                )
                Picker(
                    "English voice for ${vm.character.nameBn}",
                    Prefs.AZURE_ENGLISH,
                    vm.azureEnglishVoice,
                    { vm.azureEnglishVoice = it },
                    { vm.testVoice(false) },
                )
            }

            Section("🎙️ নিজের কণ্ঠ · Your own voice") {
                Hint("নিজের কণ্ঠের MP3/অডিও দিন বা রেকর্ড করুন — মারিন বা শিনোবু আপনার কণ্ঠের ধরনে কথা বলবে। ফ্রি Voice Match, কোনো subscription লাগে না।\nGive an MP3 of your voice (or record it) and a character will speak in your kind of voice — free, on the phone.")
                Button(onClick = {
                    vm.saveSettings()
                    vm.screen = Screen.VOICES
                }) { Text("My voices / নিজের কণ্ঠ →") }
            }

            Section("Phone voice (Azure key না থাকলে)") {
                if (vm.voice.phone.engineName == null) {
                    Hint("এই ফোনে Google-এর কণ্ঠ ইঞ্জিন নেই। Play Store থেকে 'Speech Recognition & Synthesis from Google' ইনস্টল করুন, অথবা উপরে Azure key দিন।\nNo Google voice engine on this phone — install it from Play Store or use Azure.")
                    TextButton(onClick = { open("market://details?id=com.google.android.tts") }) { Text("Install Google voice engine →") }
                }
                val bn = vm.voice.phone.voicesFor(true).map { it.name }
                val en = vm.voice.phone.voicesFor(false).map { it.name }
                Picker("Bangla voice / বাংলা কণ্ঠ", listOf("" to "Auto (best female voice)") + bn.mapIndexed { i, n -> n to "${i + 1}. $n" }, vm.banglaVoice, { vm.banglaVoice = it }, { vm.testVoice(true) })
                Picker("English voice", listOf("" to "Auto (best female voice)") + en.mapIndexed { i, n -> n to "${i + 1}. $n" }, vm.englishVoice, { vm.englishVoice = it }, { vm.testVoice(false) })
                if (vm.voice.phone.isReady && bn.isEmpty()) {
                    Hint("এই ফোনে বাংলা কণ্ঠ নেই। নিচের বোতাম চেপে 'বাংলা (বাংলাদেশ)' ডাউনলোড করুন, অথবা Azure ব্যবহার করুন।")
                }
                OutlinedButton(onClick = {
                    try {
                        context.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                    } catch (e: Exception) {
                        open("market://details?id=com.google.android.tts")
                    }
                }) { Text("Download more phone voices") }
            }

            Section("Voice style") {
                Text("Pitch (sweetness): ${"%.2f".format(vm.pitch)}", fontSize = 14.sp)
                Slider(value = vm.pitch, onValueChange = { vm.pitch = it }, valueRange = 0.8f..1.5f)
                Text("Speed: ${"%.2f".format(vm.speechRate)}", fontSize = 14.sp)
                Slider(value = vm.speechRate, onValueChange = { vm.speechRate = it }, valueRange = 0.7f..1.4f)
            }

            Section("🔘 বোতাম · Buttons") {
                Text("উজ্জ্বলতা · Brightness: ${(vm.controlsAlpha * 100).toInt()}%", fontSize = 14.sp)
                Slider(value = vm.controlsAlpha, onValueChange = { vm.updateControlsAlpha(it) }, valueRange = 0.15f..1f)
                SwitchRow("বোতাম লুকিয়ে রাখো · Hide the buttons", vm.controlsHidden) { vm.hideControls(it) }
                Hint("লুকানো থাকলে মূল স্ক্রিনের নিচে ডান কোণে ছোট 👁 বোতাম চাপলে আবার দেখা যাবে।")
            }

            Section("Talking") {
                SwitchRow("🎧 হ্যান্ড-ফ্রি: বোতাম ছাড়াই সবসময় শুনবে · Hands-free: always listening, no button", vm.autoListen) { vm.autoListen = it }
                SwitchRow("✋ ওর কথার মাঝে আপনি বললে থেমে শুনবে · Talk over her to interrupt", vm.bargeIn) { vm.bargeIn = it }
                if (vm.bargeIn) {
                    Text("থামানোর সংবেদনশীলতা · Interrupt sensitivity: ${(vm.bargeSensitivity * 100).toInt()}%", fontSize = 14.sp)
                    Slider(value = vm.bargeSensitivity, onValueChange = { vm.bargeSensitivity = it }, valueRange = 0f..1f)
                    Hint("কম = শুধু স্পষ্ট ও জোরে কথায় থামবে, বেশি = আস্তে বললেও থামবে।")
                }
                SwitchRow("🔇 শুধু কাছের কণ্ঠ শুনবে (TV/অন্যদের কথা উপেক্ষা) · Only my close voice", vm.nearVoiceOnly) { vm.nearVoiceOnly = it }
                TextButton(onClick = { vm.resetVoiceLevel() }) { Text("কণ্ঠের মাত্রা আবার শেখাও · Re-learn my voice level") }
                Hint("হ্যান্ড-ফ্রি চালু থাকলে অ্যাপ খোলা অবস্থায় মাইক নিজে থেকেই শোনে; চুপ থাকলে কোনো ইন্টারনেট/ক্রেডিট খরচ হয় না। ভুল করে থেমে গেলে (টিভি/গানের শব্দে) এটা বন্ধ করুন বা হেডফোন ব্যবহার করুন।")
                SwitchRow("Use Google voice-typing window for the mic (if she can't hear you)", vm.useDialogMic) { vm.useDialogMic = it }
                SwitchRow("Show subtitles of what she says", vm.showSubtitles) { vm.showSubtitles = it }
            }

            val report = vm.problemReport
            Section("Problem report / সমস্যার রিপোর্ট") {
                if (report == null) {
                    Hint("কোনো সমস্যা রেকর্ড হয়নি · No problems recorded.")
                } else {
                    Hint("অ্যাপ বন্ধ হয়ে গেলে বা বড় কোনো সমস্যা হলে এখানে বিস্তারিত থাকে। 'Copy' চেপে এটা ডেভেলপারকে পাঠান (এতে আপনার key থাকে না)।\nCopy this and send it to the developer — it doesn't contain your key.")
                    Text(report.take(1500), fontSize = 11.sp, lineHeight = 14.sp, color = SoftText.copy(alpha = 0.85f))
                    Row {
                        OutlinedButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(report)) }) { Text("Copy") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = { vm.clearProblemReport() }) { Text("Clear") }
                    }
                }
            }

            Section("About · সম্পর্কে") {
                Text("Marin AI", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = SoftText)
                Text("Talking anime companions · কথা বলা এনিমে সঙ্গী", fontSize = 13.sp, color = SoftText.copy(alpha = 0.75f))
                Text("Created by Moshiur Rahman Bhuiyan (MRB)", fontWeight = FontWeight.Bold, color = MarinGold, fontSize = 16.sp)
                Text("Version 2.0", fontSize = 12.sp, color = SoftText.copy(alpha = 0.55f))
            }

            Button(onClick = back, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text("Save / সেভ করুন", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SecretField(value: String, onChange: (String) -> Unit, label: String) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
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

/** A dropdown of (value, label) options with a Test button. */
@Composable
private fun Picker(
    title: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    onTest: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.weight(1f)) {
            Text(options.firstOrNull { it.first == selected }?.second ?: selected.ifBlank { "Auto" }, maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { onSelect(value); open = false })
            }
        }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onTest) { Text("Test") }
    }
}
