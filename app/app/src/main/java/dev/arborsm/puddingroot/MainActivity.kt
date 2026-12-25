package dev.arborsm.puddingroot

import android.graphics.Color as AndroidColor
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dev.arborsm.puddingroot.ui.MainScreen
import dev.arborsm.puddingroot.ui.MainViewModel
import studio.pudding.ui.PuddingTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            // 系统栏图标跟随背景明暗，避免深色下黑图标压在奶油色上
            LaunchedEffect(dark) {
                val clear = AndroidColor.TRANSPARENT
                val bars = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            PuddingTheme(dark) {
                val state by vm.state.collectAsState()
                MainScreen(state, vm)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vm.refresh()
    }
}
