package app.drawnway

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.ui.DrawnwayTheme
import app.drawnway.ui.DriveScreen
import app.drawnway.ui.LibraryActions

/** The single screen: it hosts [DriveScreen] and owns what only an activity can do. */
class MainActivity : ComponentActivity() {
    private val binding: DriveViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        // An override and not a fixed context: the system merges it into every later
        // configuration, so night mode still reaches the screen and the language stays.
        languageOverride(PreferenceStore(newBase).read().language)?.let(::applyOverrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val connected by binding.service.collectAsStateWithLifecycle()
            val service = connected ?: return@setContent
            val session = service.session
            LaunchedEffect(session) { session.syncLanguage() }
            DrawnwayTheme {
                val state by session.state.collectAsStateWithLifecycle()

                val picker =
                    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                        if (uri != null) session.open(RouteSource.Picked(uri))
                    }
                val startNavigation = navigationStartAction(service)
                val library =
                    remember(session) {
                        LibraryActions(
                            open = { session.open(RouteSource.Saved(it)) },
                            rename = session.shelf::rename,
                            delete = session.shelf::delete,
                            close = session::closeRoute,
                        )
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
                    drive = session.drive,
                    // Route files have no registered type on most devices, so any file can be picked
                    // and the core decides whether it is a route.
                    onOpenRoute = { picker.launch(arrayOf("*/*")) },
                    library = library,
                    onStart = startNavigation,
                    onStop = service::stopNavigation,
                    onChooseLanguage = { language ->
                        if (language != session.state.value.preferences.language) {
                            session.chooseLanguage(language)
                            // The screen text is read through the activity's resources.
                            recreate()
                        }
                    },
                    onChooseShape = session::chooseShape,
                    onChooseColor = session::chooseColor,
                )
            }
        }
    }
}
