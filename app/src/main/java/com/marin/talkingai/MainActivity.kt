package com.marin.talkingai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.marin.talkingai.data.CrashLog
import com.marin.talkingai.ui.HomeScreen
import com.marin.talkingai.ui.LockScreen
import com.marin.talkingai.ui.MarinTheme
import com.marin.talkingai.ui.MarinViewModel
import com.marin.talkingai.ui.MemoriesScreen
import com.marin.talkingai.ui.Screen
import com.marin.talkingai.ui.SettingsScreen
import com.marin.talkingai.ui.SplashOverlay
import com.marin.talkingai.ui.VoicesScreen

class MainActivity : ComponentActivity() {
    private val model: MarinViewModel by lazy { ViewModelProvider(this)[MarinViewModel::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        setContent {
            MarinTheme {
                val vm: MarinViewModel = viewModel()
                BackHandler(enabled = vm.screen != Screen.HOME) {
                    if (vm.settingsUnlocked && (vm.screen == Screen.SETTINGS || vm.screen == Screen.VOICES)) vm.saveSettings()
                    vm.screen = Screen.HOME
                }
                // Hands-free listening pauses on other screens and comes back on the main one.
                LaunchedEffect(vm.screen) { vm.onScreenChanged() }
                when (vm.screen) {
                    Screen.HOME -> HomeScreen(vm)
                    Screen.SETTINGS -> if (vm.settingsUnlocked) SettingsScreen(vm) else LockScreen(vm)
                    Screen.MEMORIES -> MemoriesScreen(vm)
                    Screen.VOICES -> if (vm.settingsUnlocked) VoicesScreen(vm) else LockScreen(vm)
                }
                SplashOverlay()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        model.onAppVisible(true)
    }

    override fun onStop() {
        model.onAppVisible(false)
        super.onStop()
    }
}
