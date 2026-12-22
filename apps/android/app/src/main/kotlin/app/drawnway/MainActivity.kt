package app.drawnway

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.util.Log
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.drawnway.core.routeFileExtension
import app.drawnway.ui.DrawnwayTheme
import app.drawnway.ui.DriveScreen
import app.drawnway.ui.LibraryActions
import app.drawnway.ui.MenuActions
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteBuffer

/** The single screen: it hosts [DriveScreen] and owns what only an activity can do. */
class MainActivity : ComponentActivity() {
    private val binding: DriveViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        // An override and not a fixed context: the system merges it into every later
        // configuration, so night mode still reaches the screen and the language stays.
        languageOverride(PreferenceStore(newBase).read().language)?.let(::applyOverrideConfiguration)
    }

    /** A route file another app handed over, waiting for the session to open it. */
    private var handedOver by mutableStateOf<Uri?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Coming back from the launcher brings no file, and must not drop one that waits.
        routeFileOf(intent)?.let { handedOver = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_HANDED_OVER, handedOver?.toString())
    }

    /** Hands a copy of a saved route to the app the user picks. */
    private fun share(
        session: DriveSession,
        id: String,
    ) {
        lifecycleScope.launch {
            val copy = session.shelf.export(id) { extensionOf(it) }
            if (copy == null) {
                session.startFailed(Problem.Other)
                return@launch
            }
            val send =
                Intent(Intent.ACTION_SEND)
                    .setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(this@MainActivity, "$packageName.files", copy))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, getString(R.string.share)))
        }
    }

    /** Opens the screen of the speech engine where a voice is downloaded. */
    private fun installVoice() {
        try {
            startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
        } catch (_: ActivityNotFoundException) {
            Log.i(TAG, "The speech engine has no screen to install a voice")
        }
    }

    private fun libraryActions(session: DriveSession) =
        LibraryActions(
            open = { session.open(RouteSource.Saved(it)) },
            openReversed = { session.open(RouteSource.Saved(it, reversed = true)) },
            share = { share(session, it) },
            rename = session.shelf::rename,
            delete = session.shelf::delete,
            close = session::closeRoute,
        )

    private fun menuActions(session: DriveSession) =
        MenuActions(
            chooseLanguage = { language ->
                if (language != session.state.value.preferences.language) {
                    session.chooseLanguage(language)
                    // The screen text is read through the activity's resources.
                    recreate()
                }
            },
            change = session::choose,
            installVoice = ::installVoice,
        )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Only a fresh start reads the intent. A rebuilt screen keeps the file still waiting.
        handedOver = if (savedInstanceState == null) routeFileOf(intent) else savedInstanceState.getString(KEY_HANDED_OVER)?.let(Uri::parse)
        enableEdgeToEdge()
        setContent {
            val connected by binding.service.collectAsStateWithLifecycle()
            val service = connected ?: return@setContent
            val session = service.session
            LaunchedEffect(session) {
                session.syncLanguage()
            }
            DrawnwayTheme {
                val state by session.state.collectAsStateWithLifecycle()

                // A file that arrives during a trip or another load waits for it to end.
                val free = state.phase != Phase.Loading && state.phase != Phase.Driving
                LaunchedEffect(session, handedOver, free) {
                    val uri = handedOver
                    if (uri != null && free) {
                        handedOver = null
                        session.open(RouteSource.Picked(uri))
                    }
                }

                val picker =
                    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                        if (uri != null) session.open(RouteSource.Picked(uri))
                    }
                val startNavigation = navigationStartAction(service)
                val menu = remember(session) { menuActions(session) }
                val library = remember(session) { libraryActions(session) }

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
                    menu = menu,
                    onStart = startNavigation,
                    onStop = service::stopNavigation,
                )
            }
        }
    }
}

private const val TAG = "MainActivity"
private const val KEY_HANDED_OVER = "handed_over"

/**
 * The file in an intent that opens or shares one with this app, or null. Only content
 * addresses are taken: a file path could point this app at its own private files.
 */
private fun routeFileOf(intent: Intent?): Uri? {
    val uri =
        when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
    // Reopened from the recent apps list, the system sends the old intent again: its file was
    // taken the first time and the permission to read it is gone.
    val replayed = intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
    return uri?.takeIf { !replayed && it.scheme == ContentResolver.SCHEME_CONTENT }
}

/** The core reads a file without copying it, which needs a direct buffer. */
private fun extensionOf(bytes: ByteArray): String {
    val buffer = ByteBuffer.allocateDirect(bytes.size).put(bytes)
    buffer.flip()
    return routeFileExtension(buffer)
}
