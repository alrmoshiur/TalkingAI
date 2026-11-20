package com.marin.talkingai.ui

import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.ui.draw.alpha

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.remember
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

@Composable
fun HomeScreen(vm: MarinViewModel) {
    val context = LocalContext.current
    var typing by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startListening() else vm.showNotice("মাইক্রোফোনের অনুমতি ছাড়া শুনতে পারব না · Microphone permission is needed")
    }
    fun hasMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun talk() {
        if (vm.apiKey.isBlank()) {
            vm.screen = Screen.SETTINGS
            return
        }
        if (!hasMic() && vm.phase != Phase.LISTENING) micPermission.launch(Manifest.permission.RECORD_AUDIO) else vm.onTalkButton()
    }

    // Google's voice-typing window: used when the in-app listener doesn't work on this phone.
    val dialogMic = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val text = if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        } else null
        vm.onDialogResult(text)
    }
    LaunchedEffect(vm.dialogMicRequest) {
        if (vm.dialogMicRequest > vm.dialogMicHandled) {
            vm.dialogMicHandled = vm.dialogMicRequest
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, vm.micLanguage)
                putExtra(RecognizerIntent.EXTRA_PROMPT, if (vm.micLanguage.startsWith("bn")) "মারিনকে বলো…" else "Talk to Marin…")
            }
            try {
                dialogMic.launch(intent)
            } catch (e: Exception) {
                vm.showNotice("এই ফোনে ভয়েস ইনপুট নেই — Google app ইনস্টল/আপডেট করুন, অথবা ⌨️ দিয়ে লিখুন · No voice input on this phone", 9000)
            }
        }
    }

    LaunchedEffect(Unit) { vm.greetOnce() }

    Box(Modifier.fillMaxSize().background(NightBrown)) {
        MarinStage(
            character = vm.character,
            phase = vm.phase,
            mood = vm.mood,
            mouth = { vm.voice.mouth() },
            micLevel = { vm.micLevel },
            controls = if (vm.controlsHidden) 0f else vm.controlsAlpha,
            modifier = Modifier.clickable(
                interactionSource = null,
                indication = null,
            ) { if (vm.phase == Phase.SPEAKING) vm.stopSpeaking() },
        )

        val shown = !vm.controlsHidden
        val dim = Modifier.alpha(vm.controlsAlpha)
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            AnimatedVisibility(visible = shown, enter = fadeIn(), exit = fadeOut()) {
                Box(dim) { TopBar(vm) }
            }
            Spacer(Modifier.weight(1f))

            // Subtitles (optional) and what she heard.
            AnimatedVisibility(
                visible = vm.showSubtitles && vm.subtitle.isNotBlank(),
                enter = fadeIn(), exit = fadeOut(),
            ) {
                Caption(vm.subtitle, Color.White)
            }
            AnimatedVisibility(visible = vm.phase == Phase.LISTENING || vm.phase == Phase.THINKING, enter = fadeIn(), exit = fadeOut()) {
                Caption(
                    text = when {
                        vm.heardText.isNotBlank() -> "“${vm.heardText}”"
                        vm.phase == Phase.LISTENING -> if (vm.micLanguage.startsWith("bn")) "শুনছি… বলো" else "Listening…"
                        else -> "ভাবছে…"
                    },
                    color = if (vm.heardText.isNotBlank()) MarinGold else SoftText.copy(alpha = 0.85f),
                    italic = true,
                )
            }
            AnimatedVisibility(visible = vm.notice.isNotBlank(), enter = fadeIn(), exit = fadeOut()) {
                Caption(vm.notice, Color(0xFFFFC2C2))
            }
            if (vm.apiKey.isNotBlank() && vm.azureKey.isBlank() && (vm.voice.phone.engineName == null || !vm.ears.available)) {
                Caption("এই ফোনে Google ভয়েস সার্ভিস নেই — মারিনের কণ্ঠ ও শোনার জন্য ⚙️ Settings-এ ফ্রি Azure Speech key দিন", MarinGold)
            }
            if (vm.apiKey.isBlank()) {
                Caption("শুরু করতে ⚙️ Settings-এ Claude API key দিন · Add your Claude API key in Settings to begin", MarinGold)
            }

            AnimatedVisibility(
                visible = typing,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                TypeBox(input, { input = it }) {
                    vm.send(input)
                    input = ""
                    typing = false
                }
            }

            AnimatedVisibility(visible = shown, enter = fadeIn(), exit = fadeOut()) {
                Column(dim, horizontalAlignment = Alignment.CenterHorizontally) {
                    Controls(
                        vm = vm,
                        typing = typing,
                        onKeyboard = { typing = !typing },
                        onTalk = { talk() },
                    )
                    Text(
                        "Created by Moshiur Rahman Bhuiyan (MRB)",
                        color = Color.White.copy(alpha = 0.35f),
                        fontSize = 10.sp,
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
            }
        }
        // Small eye button: hide / show the buttons (always there, very faint).
        Box(
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding()
                .padding(end = 10.dp, bottom = if (shown) 150.dp else 14.dp)
                .alpha(if (shown) 0.55f * vm.controlsAlpha.coerceAtLeast(0.5f) else 0.35f),
        ) {
            GlassIcon(
                if (shown) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                if (shown) "Hide buttons" else "Show buttons",
                size = 36,
            ) { vm.setControlsHidden(shown) }
        }
    }
}

@Composable
private fun TopBar(vm: MarinViewModel) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        var picking by remember { mutableStateOf(false) }
        Column(Modifier.weight(1f).clickable { picking = true }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    vm.character.name,
                    color = Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Light,
                    fontFamily = FontFamily.Serif,
                    letterSpacing = 1.sp,
                    maxLines = 1,
                )
                Icon(Icons.Filled.SwapHoriz, contentDescription = "Change character", tint = vm.character.accent, modifier = Modifier.padding(start = 6.dp).size(22.dp))
            }
            DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
                Characters.ALL.forEach { c ->
                    DropdownMenuItem(
                        text = { Text("${c.name}  ·  ${c.nameBn}", color = if (c.id == vm.character.id) c.accent else Color.Unspecified) },
                        onClick = {
                            picking = false
                            vm.switchCharacter(c)
                        },
                    )
                }
            }
            Text(
                when (vm.phase) {
                    Phase.LISTENING -> "● তোমার কথা শুনছে"
                    Phase.THINKING -> "● ভাবছে…"
                    Phase.SPEAKING -> "● কথা বলছে"
                    Phase.IDLE -> "Day ${vm.daysTogether} together ♡"
                },
                color = if (vm.phase == Phase.IDLE) MarinGold else vm.character.accent,
                fontSize = 13.sp,
                letterSpacing = 0.5.sp,
            )
        }
        GlassIcon(Icons.Filled.ClosedCaption, "Subtitles", tint = if (vm.showSubtitles) MarinGold else Color.White.copy(alpha = 0.5f)) { vm.toggleSubtitles() }
        Spacer(Modifier.width(10.dp))
        GlassIcon(Icons.Filled.Favorite, "Memories", tint = MarinPink) { vm.screen = Screen.MEMORIES }
        Spacer(Modifier.width(10.dp))
        GlassIcon(Icons.Filled.Settings, "Settings") { vm.screen = Screen.SETTINGS }
    }
}

@Composable
private fun GlassIcon(icon: ImageVector, desc: String, tint: Color = Color.White, size: Int = 44, onClick: () -> Unit) {
    Box(
        Modifier.size(size.dp).clip(CircleShape)
            .background(Color.White.copy(alpha = 0.12f))
            .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = desc, tint = tint, modifier = Modifier.size((size * 0.5f).dp))
    }
}

@Composable
private fun Caption(text: String, color: Color, italic: Boolean = false) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Text(
            text,
            color = color,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
            modifier = Modifier
                .widthIn(max = 520.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Black.copy(alpha = 0.38f))
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun TypeBox(text: String, onText: (String) -> Unit, onSend: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text,
            onValueChange = onText,
            placeholder = { Text("মারিনকে লেখো… / Type to Marin…") },
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(26.dp),
            maxLines = 3,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (text.isNotBlank()) onSend() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MarinPink,
                unfocusedBorderColor = Color.White.copy(alpha = 0.3f),
                focusedContainerColor = Color.Black.copy(alpha = 0.55f),
                unfocusedContainerColor = Color.Black.copy(alpha = 0.45f),
            ),
        )
        Spacer(Modifier.width(8.dp))
        GlassIcon(Icons.AutoMirrored.Filled.Send, "Send", tint = MarinPink, size = 50) { if (text.isNotBlank()) onSend() }
    }
}

@Composable
private fun Controls(vm: MarinViewModel, typing: Boolean, onKeyboard: () -> Unit, onTalk: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 10.dp, bottom = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            GlassIcon(Icons.Filled.Keyboard, "Type", tint = if (typing) MarinPink else Color.White, size = 52, onClick = onKeyboard)
            Spacer(Modifier.height(6.dp))
            GlassIcon(Icons.Filled.Replay, "Repeat", size = 40) { vm.repeatLast() }
        }
        TalkOrb(vm.phase, { vm.micLevel }, onTalk)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(52.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f))
                    .border(1.dp, MarinGold.copy(alpha = 0.6f), CircleShape)
                    .clickable { vm.toggleMicLanguage() },
                contentAlignment = Alignment.Center,
            ) {
                Text(if (vm.micLanguage.startsWith("bn")) "বাং" else "EN", color = MarinGold, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
            Spacer(Modifier.height(4.dp))
            Text("mic", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp)
        }
    }
}

/** The big glowing button: tap to talk, tap again to finish; while she speaks, tap to interrupt. */
@Composable
private fun TalkOrb(phase: Phase, level: () -> Float, onClick: () -> Unit) {
    val pulse = rememberInfiniteTransition(label = "orb")
    val breathe by pulse.animateFloat(0.94f, 1.06f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "b")
    val spin by pulse.animateFloat(0f, 360f, infiniteRepeatable(tween(2400)), label = "s")
    val pressScale by animateFloatAsState(if (phase == Phase.LISTENING) 1.08f else 1f, label = "p")

    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(132.dp)) {
        Box(
            Modifier.size(132.dp).drawBehind {
                val r = size.minDimension / 2
                val lv = if (phase == Phase.LISTENING) level() else 0f
                drawCircle(
                    Brush.radialGradient(listOf(MarinPink.copy(alpha = 0.45f), Color.Transparent)),
                    radius = r * (0.78f + 0.22f * lv + 0.06f * (breathe - 1f) * 8f),
                )
                if (phase == Phase.LISTENING) {
                    drawCircle(Color.White.copy(alpha = 0.55f), radius = r * (0.62f + 0.3f * lv), style = Stroke(width = 3f))
                }
                if (phase == Phase.THINKING) {
                    drawArc(
                        MarinGold, startAngle = spin, sweepAngle = 100f, useCenter = false,
                        topLeft = Offset(size.width * 0.12f, size.height * 0.12f),
                        size = androidx.compose.ui.geometry.Size(size.width * 0.76f, size.height * 0.76f),
                        style = Stroke(width = 5f),
                    )
                }
            },
        )
        Box(
            Modifier.size(84.dp).scale(pressScale * if (phase == Phase.IDLE) breathe else 1f).clip(CircleShape)
                .background(Brush.linearGradient(listOf(Color(0xFFFF9CC4), MarinPinkDeep)))
                .border(2.dp, Color.White.copy(alpha = 0.55f), CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            val icon = when (phase) {
                Phase.LISTENING -> Icons.Filled.Stop
                else -> Icons.Filled.Mic
            }
            Icon(icon, contentDescription = "Talk", tint = Color.White, modifier = Modifier.size(38.dp))
        }
    }
}
