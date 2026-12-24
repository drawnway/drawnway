package app.drawnway

import android.content.Context
import android.text.format.DateFormat
import androidx.annotation.StringRes
import app.drawnway.core.TollAhead
import app.drawnway.core.TollSum

/** What is said of the money of a toll wherever it is shown: the price and how old it is in the map. */
internal data class TollTag(
    val price: TollSum?,
    val asOf: String?,
    /** The price is what the driver paid before. */
    val own: Boolean = false,
)

internal val TollAhead.tag: TollTag get() = TollTag(price, asOf, own)

/** The line under a price that says where it is from. [month] is the date written out, when the map has one. */
@StringRes
internal fun tollSource(
    toll: TollTag,
    month: String?,
): Int =
    when {
        toll.price == null -> R.string.toll_no_price
        toll.own -> R.string.toll_price_own
        month == null -> R.string.toll_price_undated
        else -> R.string.toll_price_dated
    }

/** The price and its date on one line, in the language of [words]. */
internal fun tollDetail(
    words: Context,
    toll: TollTag,
): String {
    val locale = words.resources.configuration.locales[0]
    val price = toll.price?.let { moneyText(it.amount, it.currency, locale) }
    val month = toll.asOf?.let { monthText(it, DateFormat.getBestDateTimePattern(locale, "yMMM"), locale) }
    val source = words.getString(tollSource(toll, month), month.orEmpty())
    return listOfNotNull(price, source).joinToString(" · ")
}
