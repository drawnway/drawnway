package app.drawnway

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.core.content.edit
import java.util.Locale

/** The shape of the marker that shows the vehicle on the map. */
enum class VehicleShape(
    @StringRes val label: Int,
) {
    Car(R.string.vehicle_car),
    Suv(R.string.vehicle_suv),
    Motorcycle(R.string.vehicle_motorcycle),
    Arrow(R.string.vehicle_arrow),
}

/** Body colors. None is the green of the route line, so the vehicle never blends into it. */
enum class VehicleColor(
    val argb: Int,
    @StringRes val label: Int,
) {
    White(0xFFF4F7FA.toInt(), R.string.color_white),
    Red(0xFFE5484D.toInt(), R.string.color_red),
    Blue(0xFF2F6FED.toInt(), R.string.color_blue),
    Yellow(0xFFFBBF24.toInt(), R.string.color_yellow),
    Silver(0xFF9AA7B5.toInt(), R.string.color_silver),
    Black(0xFF2B3542.toInt(), R.string.color_black),
}

/** A language the app ships. The name is written in that language, so it is never translated. */
enum class AppLanguage(
    val tag: String,
    val nativeName: String,
) {
    English("en", "English"),
    PortugueseBrazil("pt-BR", "Português (Brasil)"),
    Spanish("es", "Español"),
    ChineseSimplified("zh-CN", "简体中文"),
}

/** The choices the user made in the settings sheet. */
data class Preferences(
    /** Null follows the language of the device. */
    val language: AppLanguage? = null,
    val shape: VehicleShape = VehicleShape.Car,
    val color: VehicleColor = VehicleColor.White,
)

/**
 * The few choices the shell keeps for itself, in the app's private storage. They never leave
 * the device.
 */
class PreferenceStore(
    context: Context,
) {
    private val store = context.getSharedPreferences("preferences", Context.MODE_PRIVATE)

    fun read(): Preferences =
        Preferences(
            language =
                store.getString(KEY_LANGUAGE, null)?.let { tag ->
                    AppLanguage.entries.firstOrNull { it.tag == tag }
                },
            shape =
                store.getString(KEY_SHAPE, null)?.let { name ->
                    VehicleShape.entries.firstOrNull { it.name == name }
                } ?: VehicleShape.Car,
            color =
                store.getString(KEY_COLOR, null)?.let { name ->
                    VehicleColor.entries.firstOrNull { it.name == name }
                } ?: VehicleColor.White,
        )

    fun notificationOfferHandled(): Boolean = store.getBoolean(KEY_NOTIFICATION_OFFER_HANDLED, false)

    fun markNotificationOfferHandled() {
        store.edit { putBoolean(KEY_NOTIFICATION_OFFER_HANDLED, true) }
    }

    internal var locationDenial: LocationDenial
        get() {
            val saved = store.getString(KEY_LOCATION_DENIAL, null)
            return LocationDenial.entries.firstOrNull { it.name == saved } ?: LocationDenial.None
        }
        set(value) {
            store.edit {
                if (value == LocationDenial.None) remove(KEY_LOCATION_DENIAL) else putString(KEY_LOCATION_DENIAL, value.name)
            }
        }

    fun write(preferences: Preferences) {
        store.edit {
            if (preferences.language == null) remove(KEY_LANGUAGE) else putString(KEY_LANGUAGE, preferences.language.tag)
            putString(KEY_SHAPE, preferences.shape.name)
            putString(KEY_COLOR, preferences.color.name)
        }
    }

    private companion object {
        const val KEY_LOCATION_DENIAL = "location_denial"
        const val KEY_NOTIFICATION_OFFER_HANDLED = "notification_offer_handled"
        const val KEY_LANGUAGE = "language"
        const val KEY_SHAPE = "vehicle_shape"
        const val KEY_COLOR = "vehicle_color"
    }
}

/**
 * The configuration that puts the chosen language over the device's, or null to follow the
 * device. It also makes that language the default locale, so numbers and the core follow it.
 */
fun languageOverride(language: AppLanguage?): Configuration? {
    val chosen = language?.let { LocaleList.forLanguageTags(it.tag) }
    Locale.setDefault((chosen ?: Resources.getSystem().configuration.locales)[0])
    return chosen?.let { Configuration().apply { setLocales(it) } }
}

internal fun Context.withLocales(locales: LocaleList): Context =
    createConfigurationContext(Configuration(resources.configuration).apply { setLocales(locales) })
