package com.marin.talkingai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.lifecycle.viewmodel.compose.viewModel
import com.marin.talkingai.data.CrashLog
import com.marin.talkingai.ui.HomeScreen
import com.marin.talkingai.ui.MarinTheme
import com.marin.talkingai.ui.MarinViewModel
import com.marin.talkingai.ui.MemoriesScreen
import com.marin.talkingai.ui.Screen
import com.marin.talkingai.ui.SettingsScreen
import com.marin.talkingai.ui.SplashOverlay
import com.marin.talkingai.ui.VoicesScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        setContent {
            MarinTheme {
                val vm: MarinViewModel = viewModel()
                BackHandler(enabled = vm.screen != Screen.HOME) {
                    if (vm.screen == Screen.SETTINGS || vm.screen == Screen.VOICES) vm.saveSettings()
                    vm.screen = Screen.HOME
                }
                when (vm.screen) {
                    Screen.HOME -> HomeScreen(vm)
                    Screen.SETTINGS -> SettingsScreen(vm)
                    Screen.MEMORIES -> MemoriesScreen(vm)
                    Screen.VOICES -> VoicesScreen(vm)
                }
                SplashOverlay()
            }
        }
    }
}
