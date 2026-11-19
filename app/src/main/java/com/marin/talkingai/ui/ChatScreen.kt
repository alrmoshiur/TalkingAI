package com.marin.talkingai.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marin.talkingai.R
import com.marin.talkingai.data.ChatMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(vm: MarinViewModel) {
    val context = LocalContext.current
    var input by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) vm.send(spoken)
        }
    }

    fun openMic() {
        vm.stopSpeaking()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, vm.micLanguage)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, vm.micLanguage)
            putExtra(
                RecognizerIntent.EXTRA_PROMPT,
                if (vm.micLanguage.startsWith("bn")) "মারিনকে বলো…" else "Talk to Marin…",
            )
        }
        try {
            micLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "Voice input needs the Google app. / ভয়েস ইনপুটের জন্য Google app লাগবে।", Toast.LENGTH_LONG).show()
        }
    }

    // Hands-free mode: reopen the mic after Marin finishes talking.
    LaunchedEffect(vm.listenRequest) {
        if (vm.listenRequest > vm.listenHandled) {
            vm.listenHandled = vm.listenRequest
            openMic()
        }
    }

    LaunchedEffect(vm.messages.size, vm.thinking) {
        val count = vm.messages.size + if (vm.thinking) 1 else 0
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    Box(Modifier.fillMaxSize().background(NightBrown)) {
        Image(
            painter = painterResource(R.drawable.marin_candle),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to NightBrown.copy(alpha = 0.55f),
                    0.45f to NightBrown.copy(alpha = 0.80f),
                    1f to NightBrown.copy(alpha = 0.96f),
                ),
            ),
        )

        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            TopBar(vm)

            if (vm.apiKey.isBlank()) SetupCard { vm.screen = Screen.SETTINGS }

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(vm.messages, key = { it.id }) { m ->
                    MessageBubble(m, onSpeak = { vm.speakMessage(m) })
                }
                if (vm.thinking) item(key = "typing") { TypingBubble() }
            }

            InputBar(
                text = input,
                onText = { input = it },
                micLabel = if (vm.micLanguage.startsWith("bn")) "বাং" else "EN",
                speaking = vm.speaking,
                busy = vm.thinking,
                onToggleMicLang = { vm.toggleMicLanguage() },
                onSend = {
                    vm.send(input)
                    input = ""
                },
                onMic = { openMic() },
                onStop = { vm.stopSpeaking() },
            )
        }
    }
}

@Composable
private fun TopBar(vm: MarinViewModel) {
    val status = when {
        vm.thinking -> "ভাবছে… / thinking…"
        vm.speaking -> "কথা বলছে… / speaking…"
        else -> "Day ${vm.daysTogether} together 💕"
    }
    Row(
        Modifier.fillMaxWidth().background(NightBrown.copy(alpha = 0.6f)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(size = 46, glowing = vm.speaking)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Marin Kitagawa", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = SoftText)
            Text(status, fontSize = 13.sp, color = if (vm.thinking || vm.speaking) MarinPink else MarinGold)
        }
        IconButton(onClick = { vm.screen = Screen.MEMORIES }) {
            Icon(Icons.Filled.Favorite, contentDescription = "Memories", tint = MarinPink)
        }
        IconButton(onClick = { vm.screen = Screen.SETTINGS }) {
            Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = SoftText)
        }
    }
}

@Composable
fun Avatar(size: Int, glowing: Boolean = false) {
    val pulse = rememberInfiniteTransition(label = "pulse")
    val scale by pulse.animateFloat(
        initialValue = 1f,
        targetValue = if (glowing) 1.08f else 1f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
        label = "scale",
    )
    Image(
        painter = painterResource(R.drawable.marin_avatar),
        contentDescription = "Marin",
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(size.dp)
            .scale(scale)
            .clip(CircleShape)
            .border(2.dp, if (glowing) MarinPink else MarinGold.copy(alpha = 0.7f), CircleShape),
    )
}

@Composable
private fun SetupCard(onOpen: () -> Unit) {
    Surface(
        color = CardBrown.copy(alpha = 0.92f),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(12.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("প্রথমে একটু সেটআপ / Quick setup", fontWeight = FontWeight.Bold, color = MarinGold)
            Spacer(Modifier.size(4.dp))
            Text(
                "মারিনের সাথে কথা বলতে Settings-এ আপনার Claude API key দিন।\nAdd your Claude API key in Settings so Marin can talk.",
                fontSize = 14.sp,
            )
            Spacer(Modifier.size(8.dp))
            Button(onClick = onOpen) { Text("Open Settings") }
        }
    }
}

private val timeFormat = SimpleDateFormat("h:mm a", Locale.ENGLISH)

@Composable
private fun MessageBubble(m: ChatMessage, onSpeak: () -> Unit) {
    val mine = m.fromUser
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (!mine) {
            Avatar(size = 30)
            Spacer(Modifier.width(6.dp))
        }
        val bg = when {
            m.isError -> Color(0xFF5A1F1F).copy(alpha = 0.95f)
            mine -> MarinPinkDeep.copy(alpha = 0.92f)
            else -> CardBrown.copy(alpha = 0.90f)
        }
        Column(
            Modifier
                .widthIn(max = 290.dp)
                .clip(
                    RoundedCornerShape(
                        topStart = 18.dp, topEnd = 18.dp,
                        bottomStart = if (mine) 18.dp else 4.dp,
                        bottomEnd = if (mine) 4.dp else 18.dp,
                    ),
                )
                .background(bg)
                .then(if (!mine && !m.isError) Modifier.clickable { onSpeak() } else Modifier)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(m.text, color = Color.White, fontSize = 16.sp, lineHeight = 22.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(timeFormat.format(Date(m.time)), fontSize = 11.sp, color = Color.White.copy(alpha = 0.6f))
                if (!mine && !m.isError) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Play",
                        tint = MarinGold.copy(alpha = 0.8f),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TypingBubble() {
    val t = rememberInfiniteTransition(label = "dots")
    val phase by t.animateFloat(0f, 3f, infiniteRepeatable(tween(900)), label = "phase")
    Row(verticalAlignment = Alignment.Bottom) {
        Avatar(size = 30)
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier.clip(RoundedCornerShape(18.dp)).background(CardBrown.copy(alpha = 0.9f))
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text("●".repeat(phase.toInt().coerceAtMost(2) + 1).padEnd(3, '○'), color = MarinPink, letterSpacing = 3.sp)
        }
    }
}

@Composable
private fun InputBar(
    text: String,
    onText: (String) -> Unit,
    micLabel: String,
    speaking: Boolean,
    busy: Boolean,
    onToggleMicLang: () -> Unit,
    onSend: () -> Unit,
    onMic: () -> Unit,
    onStop: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().background(NightBrown.copy(alpha = 0.85f)).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(CircleShape).background(CardBrown).border(1.dp, MarinGold.copy(alpha = 0.6f), CircleShape)
                .clickable { onToggleMicLang() },
            contentAlignment = Alignment.Center,
        ) {
            Text(micLabel, color = MarinGold, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
        Spacer(Modifier.width(6.dp))
        OutlinedTextField(
            value = text,
            onValueChange = onText,
            placeholder = { Text("মারিনকে লেখো… / Message Marin…") },
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(24.dp),
            maxLines = 4,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MarinPink,
                unfocusedBorderColor = MarinGold.copy(alpha = 0.4f),
                focusedContainerColor = CardBrown.copy(alpha = 0.8f),
                unfocusedContainerColor = CardBrown.copy(alpha = 0.8f),
            ),
        )
        Spacer(Modifier.width(6.dp))
        val (icon, action, desc) = when {
            speaking -> Triple(Icons.Filled.Stop, onStop, "Stop")
            text.isNotBlank() -> Triple(Icons.AutoMirrored.Filled.Send, onSend, "Send")
            else -> Triple(Icons.Filled.Mic, onMic, "Speak")
        }
        Box(
            Modifier.size(52.dp).clip(CircleShape)
                .background(Brush.linearGradient(listOf(MarinPink, MarinPinkDeep)))
                .clickable(enabled = !busy || speaking) { action() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = desc, tint = Color.White, modifier = Modifier.size(26.dp))
        }
    }
}
