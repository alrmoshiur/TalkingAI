package com.marin.talkingai.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Make a voice from your own recording and give it to a character. */
@Composable
fun VoicesScreen(vm: MarinViewModel) {
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf("") }
    var fileUri by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember { mutableStateOf("") }
    var agreed by rememberSaveable { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            fileUri = uri
            fileName = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && i >= 0) c.getString(i) else null
            } ?: "file"
        }
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.toggleConsentRecording()
    }

    Column(Modifier.fillMaxSize().background(NightBrown).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Header("My voices / নিজের কণ্ঠ") {
            vm.saveSettings()
            vm.screen = Screen.SETTINGS
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Section("🎙️ Voice Match — ফ্রি, ফোনেই কাজ করে") {
                Hint(
                    "আপনার কণ্ঠের একটা MP3 / অডিও / ভিডিও ফাইল দিন, অথবা এখানেই ২০–৩০ সেকেন্ড কথা বলে রেকর্ড করুন। অ্যাপ আপনার কণ্ঠের পিচ (উঁচু/নিচু), গভীরতা আর রং মেপে নেয়, তারপর চরিত্রের প্রতিটা কথা সেই অনুযায়ী বদলে দেয়।\n\n" +
                        "• কোনো subscription বা টাকা লাগে না, ইন্টারনেটে আপনার কণ্ঠ কোথাও পাঠানো হয় না।\n" +
                        "• এটা আপনার কণ্ঠের ধরন আর রং মেলায় — হুবহু নকল নয় (হুবহু কপির জন্য বড় AI লাগে, যেটা নিচের paid অংশে আছে)।\n" +
                        "• সবচেয়ে ভালো ফল: শান্ত ঘরে স্বাভাবিকভাবে কথা বলা ২০ সেকেন্ড বা বেশি, পেছনে গান ছাড়া।\n" +
                        "• শুধু নিজের কণ্ঠ, অথবা যার কণ্ঠ তার অনুমতি নিয়ে।",
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Voice name (e.g. My voice)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(onClick = { picker.launch(arrayOf("audio/*", "video/*")) }) {
                    Text(if (fileUri == null) "Choose MP3 / audio / MP4 file" else "✓ $fileName")
                }
                Text("অথবা · or", fontSize = 13.sp, color = SoftText.copy(alpha = 0.7f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        if (vm.hasMicPermission()) vm.toggleSampleRecording() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    }) {
                        Text(if (vm.sampleRecording) "■ Stop" else if (vm.sampleRecorded) "↻ Record again" else "● Record my voice (30 s)")
                    }
                    Spacer(Modifier.width(10.dp))
                    if (vm.sampleRecording) {
                        LinearProgressIndicator(progress = { vm.sampleLevel }, modifier = Modifier.weight(1f))
                    } else if (vm.sampleRecorded) {
                        Text("✓ রেকর্ড হয়েছে", color = Color(0xFF8BE39A))
                    }
                }
                if (vm.sampleRecording) Hint("স্বাভাবিকভাবে যেকোনো কিছু বলুন — নিজের দিনের কথা, একটা গল্প… · Just talk naturally.")
                Row(Modifier.fillMaxWidth().clickable { agreed = !agreed }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = agreed, onCheckedChange = { agreed = it })
                    Text("কণ্ঠটা আমার নিজের, অথবা যার কণ্ঠ তার অনুমতি আছে · This is my voice or I have permission", fontSize = 13.sp)
                }
                Button(
                    onClick = { vm.createLocalVoice(name, fileUri.takeIf { !vm.sampleRecorded }) },
                    enabled = (fileUri != null || vm.sampleRecorded) && agreed && !vm.voiceBusy,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text(if (vm.voiceBusy) "তৈরি হচ্ছে… · Working…" else "ফ্রি কণ্ঠ তৈরি করুন · Create free voice", fontWeight = FontWeight.Bold)
                }
                if (vm.cartesiaKey.isNotBlank()) {
                    OutlinedButton(
                        onClick = { vm.cloneOnCartesia(name, fileUri.takeIf { !vm.sampleRecorded }) },
                        enabled = (fileUri != null || vm.sampleRecorded) && agreed && !vm.voiceBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("✨ Cartesia-তে ক্লোন করুন (হুবহু কাছাকাছি) · Clone on Cartesia") }
                }
                if (vm.voiceServerUrl.isNotBlank()) {
                    OutlinedButton(
                        onClick = { vm.cloneOnServer(name, fileUri.takeIf { !vm.sampleRecorded }) },
                        enabled = (fileUri != null || vm.sampleRecorded) && agreed && !vm.voiceBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("আমার ভয়েস সার্ভারে ক্লোন করুন · Clone on my voice server") }
                }
                if (vm.voiceBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (vm.voiceWork.isNotBlank()) Text(vm.voiceWork, fontSize = 13.sp, color = SoftText.copy(alpha = 0.9f))
            }

            Section("মেলানোর মাত্রা · Match strength") {
                Hint("কতটা আপনার কণ্ঠের মতো করবে। বেশি = বেশি মিল, কম = বেশি স্বাভাবিক/পরিষ্কার। · Higher = more like you, lower = cleaner.")
                Text("${(vm.matchStrength * 100).toInt()}%", color = MarinGold, fontWeight = FontWeight.Bold)
                androidx.compose.material3.Slider(
                    value = vm.matchStrength,
                    onValueChange = { vm.updateMatchStrength(it) },
                    valueRange = 0.3f..1f,
                )
            }

            Section("আমার কণ্ঠগুলো · My voices") {
                @Suppress("UNUSED_VARIABLE") val tick = vm.voiceAssignTick
                if (vm.myVoices.isEmpty()) Hint("এখনও কোনো কণ্ঠ নেই · No voices yet.")
                vm.myVoices.forEach { v ->
                    Surface(color = Color.Black.copy(alpha = 0.25f), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(v.name, fontWeight = FontWeight.Bold, color = MarinGold)
                            Characters.ALL.forEach { c ->
                                val using = vm.customVoiceFor(c.id) == v.id
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(c.name, Modifier.weight(1f), fontSize = 14.sp)
                                    if (using) {
                                        OutlinedButton(onClick = { vm.assignVoice(c.id, "") }) { Text("✓ Using · Stop") }
                                    } else {
                                        Button(onClick = { vm.assignVoice(c.id, v.id) }) { Text("Use") }
                                    }
                                }
                            }
                            Row {
                                OutlinedButton(onClick = { vm.testMyVoice(v.id) }) { Text("Test") }
                                Spacer(Modifier.width(8.dp))
                                TextButton(onClick = { vm.deleteVoice(v) }) { Text("Delete", color = Color(0xFFFF9A9A)) }
                            }
                        }
                    }
                }
            }
            Text("— অথবা হুবহু কপি (paid, ঐচ্ছিক) · Exact copy (paid, optional) —", color = SoftText.copy(alpha = 0.6f), fontSize = 13.sp)
            Section("ElevenLabs API key (শুধু paid অংশের জন্য)") {
                OutlinedTextField(
                    value = vm.elevenKey,
                    onValueChange = { vm.elevenKey = it.trim() },
                    label = { Text("xi-api-key") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                TextButton(onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://elevenlabs.io/app/settings/api-keys")))
                    } catch (_: Exception) {}
                }) { Text("Get an ElevenLabs API key →") }
            }

            Section("ElevenLabs দিয়ে কণ্ঠ তৈরি (paid) · Make an exact copy") {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Voice name (e.g. My voice)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text("১. কণ্ঠের ফাইল · Voice file (MP4 / audio)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                OutlinedButton(onClick = { picker.launch(arrayOf("video/*", "audio/*")) }) {
                    Text(if (fileUri == null) "Choose MP4 / audio file" else "✓ $fileName")
                }

                Text("২. সম্মতি (নিজের কণ্ঠে পড়ুন) · Consent, read aloud", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Surface(color = Color.Black.copy(alpha = 0.3f), shape = RoundedCornerShape(12.dp)) {
                    Text(
                        "“আমি নিজের ইচ্ছায় আমার নিজের কণ্ঠ দিয়ে এই ভয়েস তৈরির অনুমতি দিচ্ছি। এটা আমার কণ্ঠ।”",
                        modifier = Modifier.padding(12.dp),
                        color = MarinGold,
                        fontSize = 15.sp,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        if (vm.hasMicPermission()) vm.toggleConsentRecording() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    }) {
                        Text(if (vm.consentRecording) "■ Stop" else if (vm.consentRecorded) "↻ Record again" else "● Record")
                    }
                    Spacer(Modifier.width(10.dp))
                    if (vm.consentRecording) {
                        LinearProgressIndicator(progress = { vm.consentLevel }, modifier = Modifier.weight(1f))
                    } else if (vm.consentRecorded) {
                        Text("✓ রেকর্ড হয়েছে", color = Color(0xFF8BE39A))
                    }
                }

                Row(Modifier.fillMaxWidth().clickable { agreed = !agreed }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = agreed, onCheckedChange = { agreed = it })
                    Text(
                        "৩. আমি নিশ্চিত করছি: ফাইলের কণ্ঠ আমার নিজের, অথবা যার কণ্ঠ তার স্পষ্ট অনুমতি আমার আছে।",
                        fontSize = 13.sp,
                    )
                }

                Button(
                    onClick = { fileUri?.let { vm.createVoice(name, it) } },
                    enabled = fileUri != null && vm.consentRecorded && agreed && !vm.voiceBusy,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text(if (vm.voiceBusy) "তৈরি হচ্ছে… · Creating…" else "কণ্ঠ তৈরি করুন · Create voice", fontWeight = FontWeight.Bold)
                }
                if (vm.voiceBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (vm.voiceWork.isNotBlank()) Text(vm.voiceWork, fontSize = 13.sp, color = SoftText.copy(alpha = 0.9f))
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
