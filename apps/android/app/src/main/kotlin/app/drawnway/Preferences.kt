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

/** The units distances are shown and spoken in. */
enum class UnitSystem(
    @StringRes val label: Int,
) {
    Metric(R.string.units_metric),
    Imperial(R.string.units_imperial),
}

/** How much the voice says. Silence is the mute switch, which keeps this choice for later. */
enum class TalkLevel(
    @StringRes val label: Int,
) {
    Full(R.string.talk_full),
    Less(R.string.talk_less),
    AlertsOnly(R.string.talk_alerts),
}

/** Where the voice plays. */
enum class VoiceOutput(
    @StringRes val label: Int,
) {
    /** Wherever the phone sends sound: the car over Bluetooth when it is connected. */
    FollowPhone(R.string.output_follow),

    /** The speaker of the phone, even with the car connected. */
    PhoneSpeaker(R.string.output_speaker),
}

/** The choices the user made in the menu. Together they are the profile kept on this device. */
data class Preferences(
    /** Null follows the language of the device. */
    val language: AppLanguage? = null,
    val shape: VehicleShape = VehicleShape.Car,
    val color: VehicleColor = VehicleColor.White,
    /** Null follows the region of the device. */
    val units: UnitSystem? = null,
    val talk: TalkLevel = TalkLevel.Full,
    val muted: Boolean = false,
    val output: VoiceOutput = VoiceOutput.FollowPhone,
    /** What the driver wants to be called. It never leaves the device. */
    val profileName: String? = null,
) {
    /** The units in use: the chosen ones, or those of the device's region. */
    fun unitsIn(country: String): UnitSystem = units ?: unitsOf(country)
}

/** The countries whose road signs are in miles. */
private val MILE_COUNTRIES = setOf("US", "GB", "LR", "MM")

internal fun unitsOf(country: String): UnitSystem =
    if (country.uppercase(Locale.ROOT) in MILE_COUNTRIES) UnitSystem.Imperial else UnitSystem.Metric

/** The region the device is set to, as a country code. Empty when it has none. */
internal fun deviceCountry(): String {
    val locales = Resources.getSystem().configuration.locales
    return locales[0].country
}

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
            units = choice<UnitSystem>(KEY_UNITS),
            talk = choice<TalkLevel>(KEY_TALK) ?: TalkLevel.Full,
            muted = store.getBoolean(KEY_MUTED, false),
            output = choice<VoiceOutput>(KEY_OUTPUT) ?: VoiceOutput.FollowPhone,
            profileName = store.getString(KEY_PROFILE_NAME, null),
        )

    /** A stored enum name, or null when nothing or an unknown name is stored. */
    private inline fun <reified T : Enum<T>> choice(key: String): T? {
        val name = store.getString(key, null) ?: return null
        return enumValues<T>().firstOrNull { it.name == name }
    }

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
            if (preferences.units == null) remove(KEY_UNITS) else putString(KEY_UNITS, preferences.units.name)
            putString(KEY_TALK, preferences.talk.name)
            putBoolean(KEY_MUTED, preferences.muted)
            putString(KEY_OUTPUT, preferences.output.name)
            if (preferences.profileName == null) remove(KEY_PROFILE_NAME) else putString(KEY_PROFILE_NAME, preferences.profileName)
        }
    }

    private companion object {
        const val KEY_LOCATION_DENIAL = "location_denial"
        const val KEY_NOTIFICATION_OFFER_HANDLED = "notification_offer_handled"
        const val KEY_LANGUAGE = "language"
        const val KEY_SHAPE = "vehicle_shape"
        const val KEY_COLOR = "vehicle_color"
        const val KEY_UNITS = "units"
        const val KEY_TALK = "talk"
        const val KEY_MUTED = "muted"
        const val KEY_OUTPUT = "voice_output"
        const val KEY_PROFILE_NAME = "profile_name"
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
