package app.drawnway.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.core.TollSum
import app.drawnway.moneyText
import app.drawnway.sharesOf

private const val FEWEST = 2
private const val MOST = 9

/** Splits what the trip costs between the people in the car, and hands the sum to another app as text. */
@Composable
internal fun SplitCost(
    whole: TollSum,
    routeName: String?,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.split_cost)) }
    if (open) SplitDialog(whole, routeName) { open = false }
}

@Composable
private fun SplitDialog(
    whole: TollSum,
    routeName: String?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalResources.current.configuration.locales[0]
    var people by rememberSaveable { mutableIntStateOf(FEWEST) }
    val money = { sum: Double -> moneyText(sum, whole.currency, locale) }
    val parts = sharesOf(whole.amount.toBigDecimal(), people).groupingBy { it }.eachCount()
    val each =
        if (parts.size == 1) {
            stringResource(R.string.split_each, money(parts.keys.first().toDouble()))
        } else {
            parts.map { (part, many) -> pluralStringResource(R.plurals.split_part, many, many, money(part.toDouble())) }.joinToString("\n")
        }
    val count = pluralStringResource(R.plurals.split_people, people, people)
    val said = listOfNotNull(routeName, stringResource(R.string.split_whole, money(whole.amount), count), each).joinToString("\n")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.split_cost)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Step("-", stringResource(R.string.split_fewer), people > FEWEST) { people-- }
                    Text(count, style = MaterialTheme.typography.titleMedium)
                    Step("+", stringResource(R.string.split_more), people < MOST) { people++ }
                }
                Text(each, style = MaterialTheme.typography.titleLarge)
            }
        },
        confirmButton = { TextButton(onClick = { context.sendText(said) }) { Text(stringResource(R.string.split_share)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun Step(
    sign: String,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    FilledTonalIconButton(onClick, Modifier.size(48.dp).semantics { contentDescription = label }, enabled) {
        Text(sign, style = MaterialTheme.typography.titleLarge)
    }
}

private fun Context.sendText(text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(send, null))
}
