package app.drawnway

import android.Manifest
import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.ui.DrawnwayTheme
import app.drawnway.ui.DriveScreen

class MainActivity : ComponentActivity() {
    private val viewModel: DriveViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withLanguage(PreferenceStore(newBase).read().language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.syncLanguage()
        enableEdgeToEdge()
        setContent {
            DrawnwayTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()

                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) viewModel.openRoute(uri)
                }
                val permission = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions(),
                ) {
                    // Start either way: without the permission the screen says what is missing.
                    viewModel.start()
                }

                // The screen stays on while driving, and only then.
                DisposableEffect(state.phase == Phase.Driving) {
                    if (state.phase == Phase.Driving) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                }

                // Back while driving leaves the app running the trip instead of ending it.
                BackHandler(enabled = state.phase == Phase.Driving) { moveTaskToBack(true) }

                DriveScreen(
                    state = state,
                    // GPX has no registered type on most devices, so any file can be picked
                    // and the core decides whether it is a route.
                    onOpenRoute = { picker.launch(arrayOf("*/*")) },
                    onStart = {
                        if (viewModel.hasLocationPermission()) {
                            viewModel.start()
                        } else {
                            permission.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                ),
                            )
                        }
                    },
                    onStop = viewModel::stop,
                    onChooseLanguage = { language ->
                        if (language != state.preferences.language) {
                            viewModel.chooseLanguage(language)
                            // The screen text is read through the activity's resources.
                            recreate()
                        }
                    },
                    onChooseShape = viewModel::chooseShape,
                    onChooseColor = viewModel::chooseColor,
                )
            }
        }
    }
}
