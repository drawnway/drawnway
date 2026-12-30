package app.drawnway

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.core.content.edit
import app.drawnway.core.AlertSound
import app.drawnway.core.ChoiceReason
import app.drawnway.core.Curves
import app.drawnway.core.Detour
import app.drawnway.core.OwnToll
import app.drawnway.core.Point
import app.drawnway.core.RouteOptions
import app.drawnway.core.RouteStyle
import app.drawnway.core.VehicleKind
import java.util.Locale

/** The shape of the marker that shows the vehicle on the map. */
enum class VehicleShape(
    @StringRes val label: Int,
) {
    Hatch(R.string.vehicle_hatch),
    Car(R.string.vehicle_car),
    Suv(R.string.vehicle_suv),
    OffRoad(R.string.vehicle_offroad),
    Sports(R.string.vehicle_sports),
    Pickup(R.string.vehicle_pickup),
    Van(R.string.vehicle_van),
    Motorcycle(R.string.vehicle_motorcycle),
    Scooter(R.string.vehicle_scooter),
    Bicycle(R.string.vehicle_bicycle),
    Arrow(R.string.vehicle_arrow),
}

/**
 * A decoration the driver may put on the vehicle, for the dates and feasts people keep around
 * the world. Always a choice: none is ever put on by the calendar or by the country.
 */
enum class VehicleTheme(
    @StringRes val label: Int,
) {
    None(R.string.theme_none),
    Holidays(R.string.theme_holidays),
    LunarNewYear(R.string.theme_lunar_new_year),
    Carnival(R.string.theme_carnival),
    Diwali(R.string.theme_diwali),
    Halloween(R.string.theme_halloween),
}

/** How the vehicle is drawn on the map. */
data class VehicleLook(
    val shape: VehicleShape,
    val color: VehicleColor,
    val theme: VehicleTheme = VehicleTheme.None,
)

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

/**
 * The app language for a list of language tags, as the system's per-app language setting
 * gives it. An empty list, or a language the app does not ship, follows the device.
 */
internal fun appLanguageOf(tags: String): AppLanguage? {
    val first = tags.substringBefore(',').trim()
    if (first.isEmpty()) return null
    val language = Locale.forLanguageTag(first).language
    return AppLanguage.entries.firstOrNull { it.tag.equals(first, ignoreCase = true) }
        ?: AppLanguage.entries.firstOrNull { Locale.forLanguageTag(it.tag).language == language }
}

/** The units distances are shown and spoken in. */
enum class UnitSystem(
    @StringRes val label: Int,
) {
    Metric(R.string.units_metric),
    Imperial(R.string.units_imperial),
}

/** How much road the map shows around the vehicle while driving. */
enum class MapZoom(
    @StringRes val label: Int,
    /** Zoom levels added to what the speed asks for. */
    val levels: Double,
) {
    Near(R.string.zoom_near, 1.0),
    Normal(R.string.zoom_normal, 0.0),
    Far(R.string.zoom_far, -1.0),
}

/** How loud the voice is, as a share of the volume the phone is set to. */
enum class VoiceVolume(
    @StringRes val label: Int,
    val gain: Float,
) {
    Quiet(R.string.volume_quiet, QUIET_GAIN),
    Medium(R.string.volume_medium, MEDIUM_GAIN),
    Loud(R.string.volume_loud, 1f),
}

private const val QUIET_GAIN = 0.35f
private const val MEDIUM_GAIN = 0.65f

/** The margins over the chosen speed a driver can pick, in km/h. The second is the default. */
internal val SPEED_MARGINS_KPH = listOf(0, 3, 5, 10, 15, 20)

/** The same as a share of the limit, in percent. None is on by itself. */
internal val SPEED_MARGINS_PERCENT = listOf(5, 10, 15, 20)

/** The times at the wheel after which a break can be suggested, in minutes. */
internal val BREAKS_AFTER_MIN = listOf(60, 120, 180)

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

/** Which colors the app wears. */
enum class ThemeChoice(
    @StringRes val label: Int,
) {
    /** Light by day and dark by night, by the sun where the driver is. */
    Daylight(R.string.theme_daylight),
    System(R.string.language_system),
    Light(R.string.theme_light),
    Dark(R.string.theme_dark),
}

/** The order of the saved routes. */
enum class RouteOrder(
    @StringRes val label: Int,
) {
    Newest(R.string.order_newest),
    Name(R.string.order_name),
    Length(R.string.order_length),
}

/** The kind of road route the driver wants. */
enum class RouteChoice(
    @StringRes val label: Int,
    /** What is gained with it, and what it costs. */
    @StringRes val about: Int,
    val style: RouteStyle,
) {
    Comfortable(R.string.route_comfortable, R.string.route_comfortable_about, RouteStyle.COMFORTABLE),
    Fastest(R.string.route_fastest, R.string.route_fastest_about, RouteStyle.FASTEST),
    Shortest(R.string.route_shortest, R.string.route_shortest_about, RouteStyle.SHORTEST),
    FewerTurns(R.string.route_fewer_turns, R.string.route_fewer_turns_about, RouteStyle.FEWER_TURNS),
    Curvy(R.string.route_curvy, R.string.route_curvy_about, RouteStyle.CURVY),
}

/** How much longer the driver accepts to drive for the curves of the road. */
enum class CurveStrength(
    @StringRes val label: Int,
    val curves: Curves,
) {
    Few(R.string.curves_few, Curves.FEW),
    Many(R.string.curves_many, Curves.MANY),
    Most(R.string.curves_most, Curves.MOST),
}

/** How much longer the driver accepts to drive to cross at lights. */
enum class LightDetour(
    @StringRes val label: Int,
    val detour: Detour,
) {
    Short(R.string.light_detour_short, Detour.SHORT),
    Medium(R.string.light_detour_medium, Detour.MEDIUM),
    Long(R.string.light_detour_long, Detour.LONG),
}

/** How many people are in the car, the driver included. */
enum class Aboard(
    @StringRes val label: Int,
) {
    One(R.string.aboard_one),
    Two(R.string.aboard_two),
    More(R.string.aboard_more),
    ;

    /** The core takes three for any number above. */
    val people: Int get() = ordinal + 1
}

/**
 * What the driver rides, which decides the roads a calculated route takes. It is not the
 * picture on the map, which is [VehicleShape] and is chosen on its own.
 */
enum class RiddenVehicle(
    @StringRes val label: Int,
    val kind: VehicleKind,
) {
    Car(R.string.ridden_car, VehicleKind.CAR),
    Motorcycle(R.string.vehicle_motorcycle, VehicleKind.MOTORCYCLE),
    Scooter(R.string.vehicle_scooter, VehicleKind.SCOOTER),
}

/** The choices the user made in the menu. Together they are the profile kept on this device. */
data class Preferences(
    /** Null follows the language of the device. */
    val language: AppLanguage? = null,
    val shape: VehicleShape = VehicleShape.Car,
    val color: VehicleColor = VehicleColor.White,
    val decoration: VehicleTheme = VehicleTheme.None,
    /** Null follows the region of the device. */
    val units: UnitSystem? = null,
    val talk: TalkLevel = TalkLevel.Full,
    val muted: Boolean = false,
    val output: VoiceOutput = VoiceOutput.FollowPhone,
    /** What the driver wants to be called. It never leaves the device. */
    val profileName: String? = null,
    /** The voice of the speech engine the driver picked, by the engine's name for it. Null is the engine's own choice. */
    val voiceName: String? = null,
    /** The recorded voice in use, by the id of its pack. Null is the voice of the speech engine. */
    val voicePackId: String? = null,
    val theme: ThemeChoice = ThemeChoice.Daylight,
    val order: RouteOrder = RouteOrder.Newest,
    /** Fewer frames and a flat map while driving. The device's own battery saver does the same. */
    val saveBattery: Boolean = false,
    /** Buildings drawn with their height on the map, while it is tilted. */
    val buildings: Boolean = true,
    /** Blue and orange in place of green and red, for eyes that tell those two apart poorly. */
    val clearColors: Boolean = false,
    /** The map seen from straight above while driving, and not tilted toward the road ahead. */
    val flatMap: Boolean = false,
    /** The speed to warn above, in km/h. Null gives no warning. */
    val speedAlertKph: Int? = null,
    /** Whether going over that speed also makes a sound. Off until asked for: the speed turns red either way. */
    val speedSound: Boolean = false,
    /** Warn above the limit on the signs of the road, also with no speed of one's own chosen. */
    val signWarning: Boolean = true,
    /** Whether the speed is shown while driving. */
    val speedometer: Boolean = true,
    /** Whether the speed limit of the road is shown while driving. */
    val roadLimits: Boolean = true,
    /** Whether an estimate, by country and kind of road, is shown where the map has no limit. */
    val roadLimitEstimates: Boolean = true,
    /** Whether the trip stays on screen over the lock screen. */
    val overLockScreen: Boolean = true,
    /** The next turn stays in a small window over other apps when the driver leaves this one. Off: it is one more thing to look at. */
    val floatingWindow: Boolean = false,
    /** The driver lets the voice service of the phone hear a search, where the phone cannot recognize speech by itself. */
    val phoneVoice: Boolean = false,
    /** Whether the trip screen has buttons for the music another app plays. */
    val musicButtons: Boolean = true,
    /** Whether tips are shown, each one once. */
    val hints: Boolean = true,
    val hintsSeen: Set<Hint> = emptySet(),
    /** How far over the chosen speed the warning starts, in km/h. */
    val speedMarginKph: Int = SPEED_MARGINS_KPH[1],
    /** The same as a share of the limit, in percent. Zero while the margin is one in km/h. */
    val speedMarginPercent: Int = 0,
    /** The limit of the road is shown only while the vehicle is over it. */
    val limitOnlyAbove: Boolean = false,
    /** After this long at the wheel with no stop a break is suggested. Null for never. */
    val breakAfterMin: Int? = BREAKS_AFTER_MIN[1],
    /** A turn missed on an earlier trip is told of from farther away. */
    val missedTurns: Boolean = true,
    /** The trips repeated at one time of the day are offered then. */
    val learnTrips: Boolean = true,
    /** A short vibration on leaving the route and on arriving. */
    val vibrate: Boolean = true,
    /** Speed cameras and traffic lights beside the route are asked of the map service and drawn. */
    val roadMarks: Boolean = true,
    /** The driver is told of a speed camera ahead, where the law of the country allows it. */
    val cameraAlerts: Boolean = true,
    /** The same for cameras that watch a red light. */
    val redLightAlerts: Boolean = true,
    /** The same for stretches where the average speed is checked. */
    val zoneAlerts: Boolean = true,
    /** The driver is told of a speed camera near the route, not on it. */
    val nearbyCameraAlerts: Boolean = true,
    /** A speed camera is said only to a driver over its limit. It is shown either way. */
    val camerasOnlyOver: Boolean = true,
    /** A limit of some hours or days takes the place of the usual one while it holds. */
    val timedLimits: Boolean = true,
    /** The driver is warned of low emission zones. */
    val lowEmissionAlerts: Boolean = true,
    /** The driver is told of a school zone ahead. */
    val schoolAlerts: Boolean = true,
    val tollAlerts: Boolean = true,
    /** The driver is told of the low sun ahead. */
    val sunGlareAlerts: Boolean = true,
    /** Leaving the route and coming back to it is said. The banner shows it either way. */
    val leavingSaid: Boolean = true,
    /** The driver is told of the holes, bumps and cameras they marked, and can mark more. */
    val myAlerts: Boolean = true,
    /** Street names are said only by a voice of the language of the country. The banner always has them. */
    val localNames: Boolean = true,
    /** At night the better lit of the routes offered is marked. */
    val litStreets: Boolean = true,
    /** And it is the one chosen until the driver picks another. */
    val preferLit: Boolean = false,
    /** The kind of route the driver usually takes goes first. */
    val usualFirst: Boolean = true,
    /** What the routes the driver took were offered for, the latest last. They never leave the phone but in a backup. */
    val takenFor: List<ChoiceReason> = emptyList(),
    /** The driver is told of a speed bump ahead. */
    val bumpAlerts: Boolean = true,
    /** The same for level crossings of a railway or a tram line. */
    val crossingAlerts: Boolean = true,
    /** The driver is told of an unpaved or cobbled stretch ahead. */
    val roughAlerts: Boolean = true,
    /** Warn, on a drive with no route, of a road ahead that is closed to cars at this hour. */
    val closedAlerts: Boolean = true,
    /** Places that flood are shown and told of, only where it rains hard. */
    val floodAlerts: Boolean = true,
    /** A picture of the roads at a junction that is easy to get wrong. */
    val junctionView: Boolean = true,
    /** The name of the road the vehicle is on, under it on the map. */
    val roadName: Boolean = true,
    /** Regions are downloaded on Wi-Fi only. */
    val regionsOnWifi: Boolean = true,
    /** A region is downloaded with its map, and not only what routes and searches need. */
    val regionsWithMap: Boolean = true,
    /** A region kept here is brought again, on Wi-Fi, when a newer one is published. */
    val regionsUpdated: Boolean = true,
    /** Off the route, whether a way back to it is asked of the route service. */
    val wayBack: WayBackChoice = WayBackChoice.Automatic,
    /** Near the end of a road route, car parks there are offered. */
    val offerParking: Boolean = true,
    val volume: VoiceVolume = VoiceVolume.Loud,
    /** North stays at the top of the map while driving, instead of the way ahead. */
    val northUp: Boolean = false,
    val zoom: MapZoom = MapZoom.Normal,
    /** Which road route is asked for. */
    val routeChoice: RouteChoice = RouteChoice.Comfortable,
    /** Used with the curvy route only. */
    val curveStrength: CurveStrength = CurveStrength.Many,
    val avoidHighways: Boolean = false,
    val avoidTolls: Boolean = false,
    val avoidFerries: Boolean = false,
    val avoidUnpaved: Boolean = false,
    val avoidLowEmission: Boolean = false,
    /** Where it rains hard, a calculated route that floods less goes first. */
    val avoidFloods: Boolean = true,
    /** How many people are usually in the car, for the carpool lanes a route may take. */
    val aboard: Aboard = Aboard.One,
    /** A comfortable route goes around crossings of a larger road without a light. */
    val lightCrossings: Boolean = true,
    val lightDetour: LightDetour = LightDetour.Medium,
    /** Each route offered says how many of its crossings and turns have no light. */
    val unlitCounts: Boolean = true,
    /** Whether route lines may be sent by the app itself to read about their roads. Off until the driver allows it. */
    val onlineLookups: Boolean = false,
    /** A route with a problem brings the question whether to recalculate that part. */
    val askToRecalculate: Boolean = true,
    /** A stretch with a problem that the driver drives anyway is said before it is reached. */
    val keptWarnings: Boolean = true,
    /** Dangerous weather ahead is told on the way. Off until asked for: it sends rough places of the route by itself. */
    val weatherAhead: Boolean = false,
    /** The licence plate, cleaned. Only its last digit is used, and only on this device. */
    val plate: String? = null,
    /** Whether a route is checked for places where the plate may not drive. */
    val plateWarnings: Boolean = true,
    /** The kind of vehicle calculated routes are for. */
    val ridden: RiddenVehicle = RiddenVehicle.Car,
    /** The size of a van, motorhome or truck. Off for a plain car, which needs none. */
    val largeVehicle: LargeVehicle = LargeVehicle(),
    val electricCar: ElectricCar = ElectricCar(),
    /** The other vehicles of the driver. The one in use is in the fields above. */
    val garage: Garage = Garage(),
    /** The one switch for every kind of road alert. Off, each kind keeps its own choice for later. */
    val roadAlerts: Boolean = true,
    /** The kinds of road alert shown and not said. */
    val quietAlerts: Set<AlertSound> = emptySet(),
    /** The price of a toll said, and not only shown. */
    val tollPricesSaid: Boolean = false,
    val developer: Developer = Developer(),
    /** A road alert drops over other apps while the app is off screen during a trip. */
    val roadAlertPopups: Boolean = true,
    /** What a kilometer costs the driver, in millionths of their currency. Null for no cost log. */
    val tripCostPerKmMicros: Long? = null,
    /** What the driver paid at tolls, used in place of the prices of the map. */
    val ownTolls: List<OwnToll> = emptyList(),
    /** Whether events of the calendar with a place are offered as planned drives. Off until the driver turns it on. */
    val calendarDrives: Boolean = false,
    /** The country the device is set to. Read from it each time, never saved with the choices. */
    val country: String = "",
) {
    /** The limits on the signs are read only where they are shown. */
    val warnsOfSigns: Boolean get() = roadLimits && signWarning

    /** Whether a speed is ever warned of: over the signs of the road, or over the one chosen. */
    val warnsOfSpeed: Boolean get() = speedAlertKph != null || warnsOfSigns

    /** What the core is told when a road route is asked for. */
    val routeOptions: RouteOptions
        get() =
            RouteOptions(
                routeChoice.style,
                avoidHighways,
                avoidTolls,
                ridden.kind,
                largeVehicle.size,
                avoidFerries = avoidFerries,
                avoidUnpaved = avoidUnpaved,
                curves = curveStrength.curves.takeIf { routeChoice == RouteChoice.Curvy },
                aboard = aboard.people.toUByte(),
            )

    /** With another kind of vehicle for the routes. The sizes typed for a large one are kept for the next time. */
    fun riding(
        vehicle: RiddenVehicle,
        large: Boolean = false,
    ): Preferences = copy(ridden = vehicle, largeVehicle = largeVehicle.copy(on = large))

    /** Whether calculated routes look for lights to cross at. They have to be counted for that. */
    val crossesAtLights: Boolean get() = onlineLookups && unlitCounts && lightCrossings && routeChoice == RouteChoice.Comfortable

    /** The plate to check routes for. Null with none typed, or with the warning off. */
    val watchedPlate: String? get() = plate.takeIf { plateWarnings }

    /** The vehicle the plate is checked for. */
    val plateVehicle: PlateVehicle get() = PlateVehicle(ridden.kind, largeVehicle.size)

    /** How the vehicle is drawn. */
    val look: VehicleLook get() = VehicleLook(shape, color, decoration)

    /** The units in use: the chosen ones, or those of the device's country. */
    val unitsInUse: UnitSystem get() = units ?: unitsOf(country)
}

/** A trip that was running, kept so it can be taken up again if the app is closed under it. */
data class TripMarker(
    val routeId: String,
    val reversed: Boolean,
    val startedAtMillis: Long,
    /** The place of a trip straight to one. There is then no route, and [routeId] is empty. */
    val place: PlacePin? = null,
    /** The trip drove the corrected version of the route. */
    val corrected: Boolean = false,
    /** The roads the driver found closed on it. */
    val closed: List<Point> = emptyList(),
) {
    /** A trip started long ago is over, whatever happened to the app. */
    fun freshAt(nowMillis: Long): Boolean = nowMillis - startedAtMillis in 0..RESUME_WINDOW_MS

    /** Names the route and the direction of the trip, to tell it from any other route that opens. */
    fun resumeKey(): String = place?.let { placeKey(it.point) } ?: resumeKey(routeId, reversed, corrected)
}

internal fun resumeKey(
    routeId: String,
    reversed: Boolean,
    corrected: Boolean = false,
): String = if (corrected) "$routeId/$reversed/corrected" else "$routeId/$reversed"

/** The key of a trip straight to a place: the place itself, which is all such a trip has. */
private fun placeKey(place: Point): String = "place:${placeText(place)}"

/** The place of a trip as the text it is kept in, and back. Null for a text that is not one. */
internal fun encodeTripPlace(place: Point): String = "${place.lat},${place.lng}"

internal fun decodeTripPlace(
    text: String?,
    name: String?,
): PlacePin? {
    // Two fields, both numbers. A text with a field that is not one names no place.
    val fields = text?.split(',')?.takeIf { it.size == 2 } ?: return null
    val lat = fields[0].toDoubleOrNull() ?: return null
    val lng = fields[1].toDoubleOrNull() ?: return null
    val onEarth = lat in -MAX_TRIP_LAT..MAX_TRIP_LAT && lng in -MAX_TRIP_LNG..MAX_TRIP_LNG
    return if (onEarth) PlacePin(Point(lat, lng), name?.ifBlank { null }) else null
}

private const val MAX_TRIP_LAT = 90.0
private const val MAX_TRIP_LNG = 180.0

/** Null for a route that is not in the library, which no trip can be taken up on. */
internal fun LoadedRoute.resumeKey(): String? = toPlace?.let(::placeKey) ?: id?.let { resumeKey(it, reversed, corrected) }

private const val RESUME_WINDOW_MS = 12 * 60 * 60 * 1000L

/** The countries whose road signs are in miles. */
private val MILE_COUNTRIES = setOf("US", "GB", "LR", "MM")

internal fun unitsOf(country: String): UnitSystem =
    if (country.uppercase(Locale.ROOT) in MILE_COUNTRIES) UnitSystem.Imperial else UnitSystem.Metric

/**
 * The country the device is set to, as a code. Empty when it has none. From Android 13 a language
 * chosen for this app alone also changes the system resources it sees, so the device is asked.
 */
internal fun deviceCountry(context: Context): String {
    val locales =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(LocaleManager::class.java).systemLocales
        } else {
            Resources.getSystem().configuration.locales
        }
    return if (locales.isEmpty) "" else locales[0].country
}

/**
 * The few choices the shell keeps for itself, in the app's private storage. They never leave
 * the device.
 */
class PreferenceStore(
    private val context: Context,
) {
    private val store = context.getSharedPreferences("preferences", Context.MODE_PRIVATE)

    fun read(): Preferences = preferencesOf(values()).copy(country = deviceCountry(context))

    /** Everything stored, as text. Older versions stored the mute switch as a boolean. */
    private fun values(): Map<String, String> =
        buildMap {
            for ((key, value) in store.all) if (value != null) put(key, value.toString())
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

    /**
     * The version of the terms the driver agreed to, zero before any. Kept apart from the
     * profile: a backup restored on another device does not agree for the person holding it.
     */
    val termsAccepted: Int
        get() = store.getInt(KEY_TERMS_VERSION, 0)

    /**
     * The driver took responsibility for voice packs made by others. Not part of the profile.
     * Kept with the version agreed to and the time of it.
     */
    var voicePackTermsAccepted: Boolean
        get() = store.getInt(KEY_VOICE_PACK_TERMS_VERSION, 0) >= VOICE_PACK_TERMS_VERSION
        set(value) {
            store.edit {
                putInt(KEY_VOICE_PACK_TERMS_VERSION, if (value) VOICE_PACK_TERMS_VERSION else 0)
                putLong(KEY_VOICE_PACK_TERMS_AT, System.currentTimeMillis())
            }
        }

    /** Whether the driver answered the first-run question about online lookups. */
    var lookupsAsked: Boolean
        get() = store.getBoolean(KEY_LOOKUPS_ASKED, false)
        set(value) = store.edit { putBoolean(KEY_LOOKUPS_ASKED, value) }

    /** Records which terms were agreed to, and when. */
    fun acceptTerms(
        version: Int,
        atMs: Long,
    ) {
        store.edit {
            putInt(KEY_TERMS_VERSION, version)
            putLong(KEY_TERMS_AT, atMs)
        }
    }

    /** The driver read what a route link gives away. Not part of the profile. */
    var linkNoteSeen: Boolean
        get() = store.getBoolean(KEY_LINK_NOTE_SEEN, false)
        set(value) = store.edit { putBoolean(KEY_LINK_NOTE_SEEN, value) }

    var tourSeen: Boolean
        get() = store.getBoolean(KEY_TOUR_SEEN, false)
        set(value) = store.edit { putBoolean(KEY_TOUR_SEEN, value) }

    /** Decides once, on the first start that knows of the tour, whether this install is owed one. */
    fun settleTour(used: Boolean) {
        if (!store.contains(KEY_TOUR_SEEN)) tourSeen = used
    }

    fun write(preferences: Preferences) {
        val values = preferences.toValues()
        store.edit {
            for (key in PREFERENCE_KEYS) {
                val value = values[key]
                when {
                    value == null -> remove(key)

                    // Stored as older versions read it, so going back to one does not crash on it.
                    key in BOOLEAN_KEYS -> putBoolean(key, value == "true")

                    else -> putString(key, value)
                }
            }
        }
    }

    /** The charge an electric car was last known to have, for a trip taken up after the app was closed. */
    internal var chargePercent: Int?
        get() = store.getInt(KEY_CHARGE_PERCENT, -1).takeIf { it >= 0 }
        set(value) = store.edit { if (value == null) remove(KEY_CHARGE_PERCENT) else putInt(KEY_CHARGE_PERCENT, value) }

    /** The trip under way, if any. Written when a trip starts and removed when it ends. */
    internal var tripMarker: TripMarker?
        get() {
            val id = store.getString(KEY_TRIP_ROUTE, null) ?: return null
            val place = decodeTripPlace(store.getString(KEY_TRIP_PLACE, null), store.getString(KEY_TRIP_PLACE_NAME, null))
            val corrected = store.getBoolean(KEY_TRIP_CORRECTED, false)
            val closed = decodeClosed(store.getString(KEY_TRIP_CLOSED, null))
            return TripMarker(id, store.getBoolean(KEY_TRIP_REVERSED, false), store.getLong(KEY_TRIP_STARTED, 0), place, corrected, closed)
        }
        set(value) {
            store.edit {
                if (value == null) {
                    remove(KEY_TRIP_ROUTE).remove(KEY_TRIP_REVERSED).remove(KEY_TRIP_STARTED)
                    remove(KEY_TRIP_PLACE)
                        .remove(KEY_TRIP_PLACE_NAME)
                        .remove(KEY_TRIP_CORRECTED)
                        .remove(KEY_TRIP_CLOSED)
                } else {
                    putString(KEY_TRIP_ROUTE, value.routeId)
                    putBoolean(KEY_TRIP_REVERSED, value.reversed)
                    putLong(KEY_TRIP_STARTED, value.startedAtMillis)
                    putString(KEY_TRIP_PLACE, value.place?.point?.let(::encodeTripPlace))
                    putString(KEY_TRIP_PLACE_NAME, value.place?.name)
                    putBoolean(KEY_TRIP_CORRECTED, value.corrected)
                    putString(KEY_TRIP_CLOSED, encodeClosed(value.closed))
                }
            }
        }

    /** Set once the language chosen in the app was given to the system's own per-app setting. */
    var languageHandedOver: Boolean
        get() = store.getBoolean(KEY_LANGUAGE_HANDED_OVER, false)
        set(value) = store.edit { putBoolean(KEY_LANGUAGE_HANDED_OVER, value) }

    private companion object {
        const val KEY_LOCATION_DENIAL = "location_denial"
        const val KEY_NOTIFICATION_OFFER_HANDLED = "notification_offer_handled"
        const val KEY_VOICE_PACK_TERMS_VERSION = "voice_pack_terms_version"
        const val KEY_VOICE_PACK_TERMS_AT = "voice_pack_terms_at"
        const val VOICE_PACK_TERMS_VERSION = 1
        const val KEY_LOOKUPS_ASKED = "lookups_asked"
        const val KEY_TERMS_VERSION = "terms_version"
        const val KEY_TERMS_AT = "terms_accepted_at"
        const val KEY_TOUR_SEEN = "tour_seen"
        const val KEY_LINK_NOTE_SEEN = "link_note_seen"
        const val KEY_TRIP_ROUTE = "trip_route"
        private const val KEY_CHARGE_PERCENT = "charge_percent"
        const val KEY_TRIP_REVERSED = "trip_reversed"
        const val KEY_TRIP_STARTED = "trip_started"
        const val KEY_TRIP_PLACE = "trip_place"
        const val KEY_TRIP_PLACE_NAME = "trip_place_name"
        const val KEY_TRIP_CORRECTED = "trip_corrected"
        const val KEY_TRIP_CLOSED = "trip_closed"
        const val KEY_LANGUAGE_HANDED_OVER = "language_handed_over"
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

/**
 * What is kept of a trip that starts, to take it up again: the route by its entry in the
 * library, or the place of a trip straight to one. Null for a route that is in neither.
 */
internal fun tripMarkerOf(
    route: LoadedRoute,
    nowMillis: Long,
    closed: List<Point> = emptyList(),
): TripMarker? {
    val place = route.toPlace?.let { PlacePin(it, route.name) }
    return when {
        place != null -> TripMarker(routeId = "", reversed = false, startedAtMillis = nowMillis, place = place, closed = closed)
        else -> route.id?.let { TripMarker(it, route.reversed, nowMillis, corrected = route.corrected, closed = closed) }
    }
}
