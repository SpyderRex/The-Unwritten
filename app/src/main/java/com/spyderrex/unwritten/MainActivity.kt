package com.spyderrex.unwritten

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.spyderrex.unwritten.ui.GameScreen
import com.spyderrex.unwritten.ui.GameViewModel
import com.spyderrex.unwritten.ui.HelpScreen
import com.spyderrex.unwritten.ui.NewGameScreen
import com.spyderrex.unwritten.ui.Paper
import com.spyderrex.unwritten.ui.Screen
import com.spyderrex.unwritten.ui.SettingsScreen
import com.spyderrex.unwritten.ui.TitleScreen
import com.spyderrex.unwritten.ui.UnwrittenTheme

class MainActivity : ComponentActivity() {
    private val vm: GameViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            UnwrittenTheme {
                App(vm)
            }
        }
    }
}

@Composable
fun App(vm: GameViewModel) {
    val ctx = LocalContext.current
    BackHandler(enabled = vm.screen != Screen.TITLE) { vm.back() }

    val msg = vm.flash
    LaunchedEffect(msg) {
        if (msg != null) {
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            vm.flash = null
        }
    }

    Box(Modifier.fillMaxSize().background(Paper)) {
        when (vm.screen) {
            Screen.TITLE -> TitleScreen(vm)
            Screen.NEW -> NewGameScreen(vm)
            Screen.GAME -> GameScreen(vm)
            Screen.SETTINGS -> SettingsScreen(vm)
            Screen.HELP -> HelpScreen(vm)
        }
    }
}
