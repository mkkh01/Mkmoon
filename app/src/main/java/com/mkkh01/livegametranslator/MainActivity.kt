package com.mkkh01.livegametranslator

import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.PowerManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mkkh01.livegametranslator.app.AppContainer
import com.mkkh01.livegametranslator.app.TranslatorApplication
import com.mkkh01.livegametranslator.presentation.diagnostics.DiagnosticsScreen
import com.mkkh01.livegametranslator.presentation.diagnostics.DiagnosticsViewModel
import com.mkkh01.livegametranslator.presentation.home.HomeScreen
import com.mkkh01.livegametranslator.presentation.home.HomeViewModel
import com.mkkh01.livegametranslator.presentation.settings.SettingsScreen
import com.mkkh01.livegametranslator.presentation.settings.SettingsViewModel
import com.mkkh01.livegametranslator.presentation.theme.LgtTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {


    private val container: AppContainer
        get() = (application as TranslatorApplication).container

    private val openSettingsRequest = MutableStateFlow(false)

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            container.captureController.start(result.resultCode, data)
        } else {
            container.diagnostics.onError(getString(R.string.error_capture_denied))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent()
        setContent {
            LgtTheme {
                // The whole UI is Arabic: force RTL so mixed content behaves correctly.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    AppRoot(
                        container = container,
                        openSettingsRequest = openSettingsRequest,
                        onRequestScreenCapture = { requestScreenCapture() },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // The system revoked the capture while we were away (a game was in the foreground).
        // Coming back to the app is the perfect moment to ask for fresh consent automatically.
        val state = container.captureController.state.value
        if (state.status == com.mkkh01.livegametranslator.core.model.SessionStatus.ERROR &&
            state.errorCode == com.mkkh01.livegametranslator.core.model.SessionError.PROJECTION_REAUTH_REQUIRED &&
            !container.captureController.isRunning
        ) {
            requestScreenCapture()
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent()
    }

    private fun handleIntent() {
        if (intent?.getBooleanExtra(EXTRA_OPEN_SETTINGS, false) == true) {
            openSettingsRequest.value = true
        }
        // The system revoked the capture and the service asks for fresh consent: show the
        // system dialog again instead of dropping the user on the home screen.
        if (intent?.action == ACTION_REAUTH) {
            requestScreenCapture()
        }
    }

    private val batteryExemptionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            container.diagnostics.onIncident("تم إيقاف تحسين البطارية لهذا التطبيق")
            requestScreenCapture()
        } else {
            container.diagnostics.onError(getString(R.string.battery_opt_denied))
        }
    }

    private fun requestScreenCapture() {
        // OEM power management (Samsung in particular) stops background apps that hold a capture
        // session when a heavy game runs in the foreground. Exempting the app from battery
        // optimization first keeps the foreground service — and the projection — alive.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            !isIgnoringBatteryOptimizations()
        ) {
            val intent = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:$packageName"))
            batteryExemptionLauncher.launch(intent)
            return
        }
        launchCaptureConsent()
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        return pm?.isIgnoringBatteryOptimizations(packageName) ?: false
    }

    private fun launchCaptureConsent() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    companion object {
        const val EXTRA_OPEN_SETTINGS = "extra_open_settings"
   
        /** Posted by the foreground notification when the system revoked the capture session. */
        const val ACTION_REAUTH = "com.mkkh01.livegametranslator.action.REAUTH"
    }
}

private enum class Screen { HOME, SETTINGS, DIAGNOSTICS }

@Composable
private fun AppRoot(
    container: AppContainer,
    openSettingsRequest: MutableStateFlow<Boolean>,
    onRequestScreenCapture: () -> Unit,
) {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    val wantsSettings by openSettingsRequest.collectAsState()

    LaunchedEffect(wantsSettings) {
        if (wantsSettings && screen != Screen.SETTINGS) {
            screen = Screen.SETTINGS
            openSettingsRequest.value = false
        }
    }

    when (screen) {
        Screen.HOME -> {
            val homeViewModel: HomeViewModel = viewModel(
                factory = viewModelFactory { initializer { HomeViewModel(container) } },
            )
            HomeScreen(
                viewModel = homeViewModel,
                onOpenSettings = { screen = Screen.SETTINGS },
                onOpenDiagnostics = { screen = Screen.DIAGNOSTICS },
                onRequestScreenCapture = onRequestScreenCapture,
            )
        }

        Screen.SETTINGS -> {
            val settingsViewModel: SettingsViewModel = viewModel(
                factory = viewModelFactory { initializer { SettingsViewModel(container) } },
            )
            SettingsScreen(viewModel = settingsViewModel, onBack = { screen = Screen.HOME })
        }

        Screen.DIAGNOSTICS -> {
            val diagnosticsViewModel: DiagnosticsViewModel = viewModel(
                factory = viewModelFactory { initializer { DiagnosticsViewModel(container) } },
            )
            DiagnosticsScreen(viewModel = diagnosticsViewModel, onBack = { screen = Screen.HOME })
        }
    }
}
