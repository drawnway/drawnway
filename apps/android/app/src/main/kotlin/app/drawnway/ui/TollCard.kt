package app.drawnway.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import app.drawnway.R
import app.drawnway.core.TollAhead
import app.drawnway.moneyText
import app.drawnway.monthText

/** A toll coming up: what a car pays there, and in small print how old that price is in the map. */
@Composable
internal fun TollCard(
    toll: TollAhead,
    onClose: () -> Unit,
) {
    val locale = LocalResources.current.configuration.locales[0]
    val distance = rememberDistanceText(toll.distanceM)
    val price = toll.price?.let { moneyText(it.amount, it.currency, locale) }
    val title = if (price == null) stringResource(R.string.toll_ahead) else stringResource(R.string.toll_ahead_price, price)
    val month = rememberMonthText(toll.asOf)
    val source =
        when {
            price == null -> stringResource(R.string.toll_no_price)
            month == null -> stringResource(R.string.toll_price_undated)
            else -> stringResource(R.string.toll_price_dated, month)
        }
    NoticeCard(R.drawable.ic_map_toll, listOf(title, distance, source).joinToString(", "), onClose) {
        Column {
            DistanceAndName(distance, title)
            Text(source, fontSize = 12.sp, color = LocalHudColors.current.secondary)
        }
    }
}

/** The toll to show: none when it is the one the driver [closed], told by its place on the route. */
internal fun openToll(
    toll: TollAhead?,
    closed: Double?,
): TollAhead? = toll?.takeIf { it.alongM != closed }

/** A month such as `2026-03`, as it is written in the language of the app. */
@Composable
internal fun rememberMonthText(asOf: String?): String? {
    val locale = LocalResources.current.configuration.locales[0]
    return remember(asOf, locale) { asOf?.let { monthText(it, DateFormat.getBestDateTimePattern(locale, "yMMM"), locale) } }
}
