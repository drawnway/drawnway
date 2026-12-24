package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.core.QrSquares

/** The route as a code another phone reads off this one. */
@Composable
internal fun RouteQrDialog(
    code: QrSquares?,
    onDismiss: () -> Unit,
) {
    if (code == null) return
    val label = stringResource(R.string.share_qr)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Dark on white in both themes, with a quiet edge: a camera needs them.
                Canvas(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .background(Color.White)
                        .padding(16.dp)
                        .semantics { contentDescription = label },
                ) {
                    val side = code.side.toInt()
                    val square = size.width / side
                    code.dark.forEachIndexed { index, dark ->
                        val at = Offset(index % side * square, index / side * square)
                        // A hair wider, or thin white lines show between the squares.
                        if (dark) drawRect(Color.Black, at, Size(square + 1, square + 1))
                    }
                }
                Text(stringResource(R.string.share_qr_help))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.close)) }
        },
    )
}
