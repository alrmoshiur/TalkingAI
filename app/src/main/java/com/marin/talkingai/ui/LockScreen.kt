package com.marin.talkingai.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marin.talkingai.R

/** Settings are for the owner: shows who made the app and asks for the password once. */
@Composable
fun LockScreen(vm: MarinViewModel) {
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    fun unlock() {
        wrong = !vm.tryUnlockSettings(password)
        if (wrong) password = ""
    }
    Column(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF2A1A16), NightBrown)))
            .statusBarsPadding().navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.height(30.dp))
        Image(
            painter = painterResource(R.drawable.marin_avatar),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(96.dp).clip(CircleShape).border(2.dp, MarinGold, CircleShape),
        )
        Spacer(Modifier.height(20.dp))
        Text("Marin AI", color = Color.White, fontSize = 30.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Light)
        Spacer(Modifier.height(18.dp))
        Text(
            "The app is created by",
            color = SoftText.copy(alpha = 0.7f), fontSize = 14.sp,
        )
        Text(
            "Moshiur Rahman Bhuiyan (MRB)",
            color = MarinGold, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
        )
        Text(
            "অ্যাপটি তৈরি করেছেন মশিউর রহমান ভূঁইয়া (MRB)",
            color = SoftText.copy(alpha = 0.75f), fontSize = 13.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(28.dp))
        Text(
            "🔒 Settings খুলতে পাসওয়ার্ড দিন · Enter the password to open Settings",
            color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = password,
            onValueChange = {
                password = it
                wrong = false
            },
            label = { Text("Password") },
            singleLine = true,
            isError = wrong,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { unlock() }),
            modifier = Modifier.fillMaxWidth(),
        )
        if (wrong) {
            Text("ভুল পাসওয়ার্ড · Wrong password", color = Color(0xFFFFA4A4), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.height(16.dp))
        Button(onClick = { unlock() }, enabled = password.isNotBlank(), modifier = Modifier.fillMaxWidth().height(50.dp)) {
            Text("Unlock / খুলুন", fontWeight = FontWeight.Bold)
        }
        TextButton(onClick = { vm.screen = Screen.HOME }) { Text("← Back / ফিরে যান") }
    }
}
