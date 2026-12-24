package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.TollTag
import app.drawnway.core.Toll
import app.drawnway.core.TollSum
import app.drawnway.currencyOf
import app.drawnway.moneyText
import app.drawnway.pricedAt
import app.drawnway.tollSource
import java.time.YearMonth

private const val MOST_TYPED = 9

/** The price of a toll as the driver typed it. Null for what is no price. */
internal fun typedPrice(text: String): Double? =
    text
        .trim()
        .replace(',', '.')
        .takeIf { typed -> typed.length <= MOST_TYPED && typed.all { it in '0'..'9' || it == '.' } }
        ?.toDoubleOrNull()

/** One toll of the route, with its price and the way to set it right. */
@Composable
internal fun TollRow(
    toll: Toll,
    money: MoneyActions,
) {
    val locale = LocalResources.current.configuration.locales[0]
    val currency = toll.price?.currency ?: currencyOf(money.preferences.country)
    val month = rememberMonthText(toll.asOf)
    val price = toll.price?.let { moneyText(it.amount, it.currency, locale) }
    val source = stringResource(tollSource(TollTag(toll.price, toll.asOf, toll.own), month), month.orEmpty())
    var typing by rememberSaveable(toll.alongM) { mutableStateOf(false) }
    Column {
        Text(listOfNotNull(rememberDistanceText(toll.alongM), price).joinToString(" · "), style = MaterialTheme.typography.titleSmall)
        Text(source, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (currency != null) {
            TextButton({ typing = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.toll_correct)) }
        }
        // The price stays on this phone. The map is told only by the driver.
        if (toll.own) ReportProblemButton(toll.at)
    }
    if (typing && currency != null) {
        PriceDialog(toll, currency, onDismiss = { typing = false }) { paid ->
            typing = false
            money.change { it.copy(ownTolls = it.ownTolls.pricedAt(toll.at, paid, YearMonth.now().toString())) }
        }
    }
}

@Composable
private fun PriceDialog(
    toll: Toll,
    currency: String,
    onDismiss: () -> Unit,
    onSave: (TollSum?) -> Unit,
) {
    var typed by rememberSaveable {
        mutableStateOf(
            toll.price
                ?.amount
                ?.toBigDecimal()
                ?.toPlainString()
                .orEmpty(),
        )
    }
    val amount = typedPrice(typed)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.toll_paid, currency)) },
        text = {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                isError = typed.isNotBlank() && amount == null,
                supportingText = { Text(stringResource(R.string.toll_paid_note)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
        confirmButton = {
            TextButton({ onSave(amount?.let { TollSum(it, currency) }) }, enabled = typed.isBlank() || amount != null) {
                Text(stringResource(R.string.planned_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
