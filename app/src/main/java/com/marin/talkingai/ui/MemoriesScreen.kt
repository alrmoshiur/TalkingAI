package com.marin.talkingai.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.marin.talkingai.R
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MemoriesScreen(vm: MarinViewModel) {
    var teachText by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val dateFmt = remember { SimpleDateFormat("d MMM yyyy", Locale.ENGLISH) }

    Column(Modifier.fillMaxSize().background(NightBrown).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Header("Marin's memories / মারিনের স্মৃতি") { vm.screen = Screen.HOME }

        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(size = 56)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Day ${vm.daysTogether} together 💕", color = MarinGold, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("${vm.memories.size} memories · ${vm.messages.count { it.fromUser }} messages from you", fontSize = 13.sp)
            }
        }

        Surface(color = CardBrown, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Column(Modifier.padding(14.dp)) {
                Text("Teach Marin / মারিনকে শেখাও", fontWeight = FontWeight.Bold, color = MarinPink)
                Hint("যা লিখবেন, মারিন সবসময় মনে রাখবে। যেমন: \"আমার প্রিয় রং নীল\" বা \"Call me Bhaiya\".\nAnything you write here she will always remember.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = teachText,
                        onValueChange = { teachText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("My favourite food is biryani…") },
                        maxLines = 3,
                    )
                    IconButton(onClick = {
                        vm.teach(teachText)
                        teachText = ""
                    }) { Icon(Icons.Filled.Add, contentDescription = "Add", tint = MarinPink) }
                }
            }
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (vm.memories.isEmpty()) {
                item {
                    Hint("এখনও কোনো স্মৃতি নেই। মারিনের সাথে গল্প করুন — সে নিজে থেকেই আপনার পছন্দ-অপছন্দ মনে রাখবে।\nNo memories yet. Chat with Marin and she'll remember your likes, plans and stories by herself.")
                }
            }
            items(vm.memories.reversed(), key = { it.id }) { m ->
                Surface(color = CardBrown, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(m.text, fontSize = 15.sp)
                            Text(
                                (if (m.taughtByUser) "You taught her" else "She noticed") + " · " + dateFmt.format(Date(m.time)),
                                fontSize = 11.sp,
                                color = if (m.taughtByUser) MarinGold else MarinPink,
                            )
                        }
                        IconButton(onClick = { vm.forget(m) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Forget", tint = SoftText.copy(alpha = 0.6f), modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }

        OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text("Clear conversation (keep memories)")
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear conversation?") },
            text = { Text("চ্যাটের লেখা মুছে যাবে, কিন্তু মারিনের স্মৃতি থাকবে।\nThe chat messages are cleared; Marin's memories stay.") },
            confirmButton = {
                Button(onClick = {
                    vm.clearConversation()
                    confirmClear = false
                    vm.screen = Screen.HOME
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Avatar(size: Int) {
    Image(
        painter = painterResource(R.drawable.marin_avatar),
        contentDescription = "Marin",
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(size.dp).clip(CircleShape).border(2.dp, MarinGold, CircleShape),
    )
}
