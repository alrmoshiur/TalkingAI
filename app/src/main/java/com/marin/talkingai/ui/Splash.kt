package com.marin.talkingai.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marin.talkingai.R
import kotlinx.coroutines.delay

/** Shown once when the app opens: the app name and its creator. */
@Composable
fun SplashOverlay() {
    var visible by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(1700)
        visible = false
    }
    AnimatedVisibility(visible = visible, exit = fadeOut(tween(600))) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color(0xFF1A1210), Color(0xFF2B1A22), Color(0xFF1A1210))),
            ),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Image(
                    painter = painterResource(R.drawable.marin_avatar),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(120.dp).clip(CircleShape).border(2.dp, MarinGold, CircleShape),
                )
                Spacer(Modifier.height(22.dp))
                Text("Marin AI", color = Color.White, fontSize = 34.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Light)
                Text("Talking anime companions", color = SoftText.copy(alpha = 0.7f), fontSize = 14.sp)
                Spacer(Modifier.height(36.dp))
                Text("Created by", color = SoftText.copy(alpha = 0.6f), fontSize = 13.sp)
                Text("MRB", color = MarinGold, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = 6.sp)
                Text("Moshiur Rahman Bhuiyan", color = SoftText.copy(alpha = 0.8f), fontSize = 14.sp, letterSpacing = 1.sp)
            }
        }
    }
}
