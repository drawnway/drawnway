package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.RouteChoice

/** What each kind of route gives and costs, in the words of the menu that chooses it. */
@Composable
internal fun RouteKinds() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (choice in RouteChoice.entries) {
            Column {
                Text(stringResource(choice.label), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(choice.about), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
