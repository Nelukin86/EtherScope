package com.etherscope

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.etherscope.ui.DisplayMode
import com.etherscope.ui.EtherScopeRootScreen
import com.etherscope.ui.EtherScopeTheme
import com.etherscope.ui.ProvideAppLocale
import com.etherscope.ui.RadarViewModel

class MainActivity : ComponentActivity() {

    private val radarViewModel: RadarViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            val uiState by radarViewModel.uiState.collectAsState()
            val composeView = LocalView.current
            val isImmersiveRadar = uiState.isRadarFullscreen &&
                uiState.displayMode == DisplayMode.RADAR &&
                (uiState.hasPermissions || uiState.simulationMode)

            LaunchedEffect(composeView, isImmersiveRadar) {
                composeView.keepScreenOn = isImmersiveRadar || uiState.hasPermissions || uiState.simulationMode
                val insetsController = WindowCompat.getInsetsController(window, composeView)
                insetsController.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (isImmersiveRadar) {
                    insetsController.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    insetsController.show(WindowInsetsCompat.Type.systemBars())
                }
            }

            ProvideAppLocale(language = uiState.appLanguage) {
                EtherScopeTheme(useDynamicColor = uiState.useDynamicColor) {
                    EtherScopeRootScreen(
                        state = uiState,
                        viewModel = radarViewModel
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        radarViewModel.onPermissionsResult()
    }
}
