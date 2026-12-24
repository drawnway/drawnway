package app.drawnway

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable

/** Picks one route file to open, or several to keep. */
@Composable
internal fun openRouteAction(session: DriveSession): () -> Unit {
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
            val one = files.singleOrNull()
            if (one != null) {
                session.open(RouteSource.Picked(one))
            } else if (files.isNotEmpty()) {
                session.manyRoutes.openFiles(files)
            }
        }
    // Route files have no registered type on most devices, so any file can be picked and
    // the core decides whether it is a route.
    return { picker.launch(arrayOf("*/*")) }
}
