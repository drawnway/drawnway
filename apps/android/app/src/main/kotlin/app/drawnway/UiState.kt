package app.drawnway

import android.content.Context
import android.content.pm.PackageManager
import app.drawnway.core.AvoidedStreet
import app.drawnway.core.CoreEvent
import app.drawnway.core.NearbyPlace
import app.drawnway.core.OwnAlert
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RoadMarks
import app.drawnway.core.RouteFileProblem
import app.drawnway.core.RouteNote
import app.drawnway.core.Tolls
import app.drawnway.core.TripTotals
import app.drawnway.core.Update
import java.time.LocalDate

/** Where the user is in the journey from picking a file to arriving. */
enum class Phase { Idle, Loading, Ready, Driving, Arrived }

/** What went wrong, for the one line of text the panel shows. */
enum class Problem {
    BadFile,
    FileTooLarge,
    FileCompressed,
    FileWithoutLine,
    FileBadPoint,
    FileTooLong,
    NoLocation,
    NoGps,
    LocationOff,

    /** Allowed and on, but no position came in time. */
    NoPosition,
    NavigationStart,
    NameTaken,

    /** A change to the saved routes failed. It goes away when one works. */
    Library,

    /** The opened route can be driven, but no copy of it was saved. */
    RouteNotKept,

    /** A backup could not be written, or the file picked is not one. */
    Backup,

    /** The area asked for is more than the map server lets one download take. */
    MapTooLarge,

    /** A map download failed or stopped bringing anything. */
    MapDownload,

    /** A map download was asked for while one runs, or right after one. */
    MapWait,

    /** What another app handed over as a place is not one the app can read. */
    PlaceUnread,
    PlacesFull,

    /** A route link that is cut short or changed, or one of a version not known yet. */
    LinkUnreadable,
    LinkNewer,

    /** No road leads from here to the place. */
    NoRoad,
    TooFar,

    /** No road leads there without the ones the driver chose to avoid. */
    NoRoadAround,

    /** The road at one of the places lets no car through now, so the route uses the nearest that does. */
    NearestOpenRoad,

    /** A zone cannot be gone around: the way begins or ends in it, or its region is not on the phone. */
    InsideZone,
    ZoneNeedsRegion,

    /** The routes offered enter a low emission zone the driver chose to avoid, or may enter one. */
    LowEmissionInside,
    LowEmissionNeedsRegion,
    LowEmissionNoWay,
    LowEmissionUnknown,

    /** The place search or the route service did not answer, or asked to be left alone. */
    RoadService,

    /** A drive that was to be recorded was too short, or hardly seen. */
    NothingRecorded,

    /** A road was told to be closed with none ahead: off the route, or at its end. */
    NothingToClose,
    NoWayAroundClosure,
    Other,
    ;

    /** Whether this is about keeping maps on the device, and not about the route or the trip. */
    val isOfMaps: Boolean
        get() = this == MapTooLarge || this == MapDownload || this == MapWait
}

/** Something that went well and is worth one line. */
enum class Note {
    BackupSaved,
    BackupSavedPartly,
    BackupRestored,
    BackupRestoredPartly,

    /** The backup on the driver's own server is gone. */
    CloudCopyDeleted,
    SpeakerRefused,
    MapSaved,

    /** Every part of the map along the route was already on the device. */
    MapKept,

    /** The same, for a route too long to keep whole: its map ends before it does. */
    MapKeptPartly,

    /** A place another app handed over cannot show while a route is open. */
    PlaceWaits,

    /** A route another app handed over opens when the trip ends. */
    RouteWaits,

    /** A mark was asked for with no sure position to put it at. */
    NoPlaceToMark,

    /** The road ahead is closed and the route is the driver's own: the way back goes around it. */
    ClosureKept,

    /** The road ahead is closed and a new route goes around it. */
    ClosureAround,

    /** Another way was asked for and there is only the one shown. */
    OnlyWay,
}

/** What the core found wrong with a file, as the problem the panel names. */
internal fun fileProblem(problem: RouteFileProblem?): Problem =
    when (problem) {
        RouteFileProblem.TOO_LARGE -> Problem.FileTooLarge
        RouteFileProblem.COMPRESSED -> Problem.FileCompressed
        RouteFileProblem.NO_LINE -> Problem.FileWithoutLine
        RouteFileProblem.BAD_POINT -> Problem.FileBadPoint
        RouteFileProblem.TOO_LONG -> Problem.FileTooLong
        RouteFileProblem.NOT_ROUTE_FILE, RouteFileProblem.UNUSABLE, null -> Problem.BadFile
    }

/** The route as the screen summarizes it, plus the line the map draws. */
data class LoadedRoute(
    val name: String?,
    val lengthMeters: Double,
    val turns: Int,
    val line: List<Point>,
    /** How far along the route each point of [line] is, in meters, as the core measured it. */
    val along: List<Double> = emptyList(),
    /** Driven from the end of the file to its start. */
    val reversed: Boolean = false,
    /** The named places stored in the file next to the line. */
    val places: List<Point> = emptyList(),
    /** The stops on the way, in the order they are driven. */
    val stops: List<PlacePin> = emptyList(),
    /** Its entry in the library. Null for a route that could not be kept. */
    val id: String? = null,
    /**
     * A place to head straight for, with no line to follow: no road is known to it. The trip
     * then shows how far the place is and in which direction.
     */
    val toPlace: Point? = null,
    /** A calculated road route, so its end is a destination. */
    val calculated: Boolean = false,
    /** The corrected version of the route of [id], not its own file. */
    val corrected: Boolean = false,
    /** Which loading into the core this is. What is read for it is refused once another is loaded. */
    val load: ULong = 0uL,
    /** What the driver wrote along the way, in the order it is driven past. */
    val notes: List<RouteNote> = emptyList(),
    /** How long it takes to drive, for a route planned here with every leg along the roads. */
    val seconds: Double? = null,
    /** The one that comes with the app, open only for its demo trip. */
    val sample: Boolean = false,
    /** The street a calculated route ends on. */
    val endStreet: String? = null,
) {
    /** What to call it on the screen. What a route is known by stays its [name]: many places share a street. */
    internal val title: String? get() = routeTitle(name, endStreet)

    /** Whether [other] is this same loading, though what is known of the route may have grown since. */
    internal fun isStill(other: LoadedRoute?): Boolean = this === other || (load != 0uL && load == other?.load)
}

/** The tolls of the route of a [load]. */
data class RouteTolls(
    val load: ULong,
    val tolls: Tolls,
)

/** The tolls of the open route, or null while they are not known. */
internal val UiState.tollsNow: Tolls? get() = tolls?.takeIf { it.load == route?.load }?.tolls

/** Whether this device has small windows over other apps at all. Some with little memory do not. */
internal fun Context.hasSmallWindows(): Boolean = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

/** The way driven on a trip straight to a place, which has no line of its own to drive again. */
enum class DrivenWay {
    /** Nothing to keep: the trip followed a route, or none has ended. */
    None,
    Offered,
    Keeping,
    Kept,
}

/**
 * The answer to keeping the way driven: kept, not kept, or null when there was none to keep.
 * One that could not be written can be asked for again.
 */

internal fun UiState.keptDriven(kept: Boolean?): UiState =
    when {
        driven != DrivenWay.Keeping -> this

        kept == true -> copy(driven = DrivenWay.Kept)

        // The core has no way to give after all: asking again would fail the same.
        kept == null -> copy(driven = DrivenWay.None, problem = Problem.Other)

        else -> copy(driven = DrivenWay.Offered, problem = Problem.Other)
    }

/** The trip ended at its place. The core says whether it left a way worth keeping: one driven with no route, and seen whole. */
private fun UiState.arrived(totals: TripTotals?) =
    copy(
        phase = Phase.Arrived,
        signalLost = false,
        signalWeak = false,
        breakDue = false,
        totals = totals,
        driven = if (totals?.wayDriven == true) DrivenWay.Offered else DrivenWay.None,
    )

/**
 * Everything the screen shows except the position. The position changes every second and has
 * its own flow, so a new fix does not rebuild this and redraw the whole screen.
 */
data class UiState(
    val phase: Phase = Phase.Idle,
    val route: LoadedRoute? = null,
    val problem: Problem? = null,
    val voiceMissing: Boolean = false,
    /** The speech engine is fetching the voice of the language chosen. */
    val voiceDownloading: Boolean = false,
    /** The routes kept in the app, newest first. */
    val saved: List<SavedRoute> = emptyList(),
    val preferences: Preferences = Preferences(),
    /** The holes, bumps and cameras the driver marked. */
    val ownAlerts: List<OwnAlert> = emptyList(),
    /** The kind of a new mark is being chosen. */
    val markingAlert: Boolean = false,
    /** The mark just kept, told for a while in which it can be taken back. */
    val freshMark: OwnAlert? = null,
    /** Where the vehicle was last seen on a trip stopped on the way, offered as where it is parked. */
    val parkHere: Point? = null,
    /** What the plate rules cover. Null until they were asked for. */
    val plateCoverage: PlateCoverage? = null,
    /** No position has arrived for a while during the trip. */
    val signalLost: Boolean = false,
    /** With the signal lost: positions still arrive, all too vague to use. */
    val signalWeak: Boolean = false,
    /** A break was suggested on this trip and the driver has not stopped since. */
    val breakDue: Boolean = false,
    /** The charger the driver is headed for: off the route, the way asked for leads there and not back to the line. */
    val charger: NearbyPlace? = null,
    /** The driver paused guidance. The trip goes on when they continue. */
    val paused: Boolean = false,
    /** The route drives itself, to try the app with no trip to make. */
    val demo: Boolean = false,
    /** A drive with no route: the vehicle, its speed and what is beside the road ahead. */
    val freeDrive: Boolean = false,
    /** The name the way of this drive is to be kept under. Null when it is not being recorded. */
    val recording: String? = null,
    /** What the trip that just ended came to. */
    val totals: TripTotals? = null,
    /** Whether this device can keep the trip in a small window over other apps. */
    val smallWindows: Boolean = true,
    /** Whether the way just driven to a place can be kept as a route, or was. */
    val driven: DrivenWay = DrivenWay.None,
    /** The trips driven, newest first. */
    val trips: List<TripEntry> = emptyList(),
    /** The parts of the map kept on the device, newest first. */
    val maps: List<OfflineArea> = emptyList(),
    /** How much of a map download is done, from 0 to 1. Null when none is running. */
    val mapDownload: Float? = null,
    /** The route whose map is being downloaded, by its id. */
    val mapRoute: String? = null,
    /** A trip the app was closed under, offered again. */
    val resumable: TripMarker? = null,
    val note: Note? = null,
    /** A place with no address, shown on the map while no route is open. */
    val place: PlacePin? = null,
    /** The lines of a file just picked that holds several. */
    val tracks: TrackQuestion? = null,
    /** How bringing in several routes at once ended, until the driver has seen it. */
    val brought: RoutesBrought? = null,
    /** The hard junctions of the open route, while they are looked at. */
    val rehearsal: Rehearsal? = null,
    /** The places beside the route, while the driver looks for one. */
    val nearby: NearbyState = NearbyState(),
    /** The places to take a break at, when the driver asked for them. */
    val rest: RestState = RestState(),
    /** The places saved, newest first. */
    val places: List<PlacePin> = emptyList(),
    /** The saved places the driver goes to most, each by the id of its place. */
    val marks: Map<PlaceMark, String> = emptyMap(),
    /** Where the vehicle was left, at the end of the last trip that arrived. */
    val parked: Point? = null,
    /** The turns the driver missed on earlier trips, newest first. */
    val missedTurns: List<Point> = emptyList(),
    /** The trips started, the newest first, for the ones the driver repeats. */
    val tripStarts: List<TripStart> = emptyList(),
    /** The day the driver said "not now" to the usual trip. */
    val usualRefused: LocalDate? = null,
    /** The driver's own tracker server, and where it last saw the vehicle. */
    val tracker: TrackerState = TrackerState(),
    /** A road route to a place was asked for and has not come yet. */
    val findingRoad: Boolean = false,
    /** The speed cameras and traffic lights beside the open route, once the map told of them. */
    val roadMarks: RoadMarks? = null,
    /** The tolls of the route last looked into. */
    val tolls: RouteTolls? = null,
    /** The last places a trip was started to, the newest first. Kept on the device only. */
    val recent: List<PlacePin> = emptyList(),
    /** What floods on the way last looked into, while it rains hard there. */
    val floods: WayFloods? = null,
    /** Where the plate may not drive on the open route. */
    val plateNotice: PlateNotice? = null,
    /** The road route being put together or driven, with its stops. */
    val plan: RoadPlan = RoadPlan(),
    /** What a check of the open route against the map found. */
    val routeCheck: RouteCheckState = RouteCheckState(),
    /** The corrected version of the open route, beside the line as drawn. */
    val versions: RouteVersions? = null,
    /** The entries of [refused] let through for this trip only. */
    val lifted: Set<UInt> = emptySet(),
    /** The entries of [refused] the destination or a stop is on, for the driver to be asked about. */
    val endsOn: List<Entered> = emptyList(),
    /** Those of [endsOn] the driver chose to keep off all the same, until the trip ends. */
    val endsKept: Set<UInt> = emptySet(),
    /** The roads the driver found closed on this trip. */
    val closed: List<Point> = emptyList(),
    /** The zones the plate may not enter that the driver asked to have this route go around. */
    val zonesOff: List<ZoneOff> = emptyList(),
    /** A closure was just told of, and a way around it is being looked for. */
    val closing: Boolean = false,
    /** The refused place that left no way, when [problem] says there is none around. */
    val blocked: Entered? = null,
    /** All the driver refuses to drive, also what is switched off. Kept on the device only. */
    val refused: List<RefusedEntry> = emptyList(),
    /** The kept list could not be read, so nothing of it is avoided. */
    val refusedLost: Boolean = false,
    /** The hours of the place looked at last, when the map has them. */
    val placeHours: PlaceHours? = null,
    /** The refused places that hold at other hours than now. */
    val outsideHours: Set<UInt> = emptySet(),
    /** The roads every calculated route stays off: the spots of [refused] that are on. */
    val keptAvoided: List<KeptSpot> = emptyList(),
    /** The streets always avoided, from end to end: those of [refused] that are on. */
    val keptStreets: List<AvoidedStreet> = emptyList(),
) {
    val toCharger: Boolean get() = charger != null

    /** The driver asked for the way to be kept. What a try before it failed with is not said any longer. */
    internal fun keepingDriven(): UiState =
        if (driven == DrivenWay.Offered) copy(driven = DrivenWay.Keeping, problem = problem.takeUnless { it == Problem.Other }) else this
}

/** How opening a route file ended. */
internal sealed interface RouteLoad {
    data class Loaded(
        val route: LoadedRoute,
        /** False when the route can be driven but no copy of it could be saved. */
        val kept: Boolean = true,
    ) : RouteLoad

    /** The file could not be read, or the core found no line to follow in it. */
    data class BadFile(
        val problem: Problem = Problem.BadFile,
    ) : RouteLoad

    /** The file holds several lines, and the driver says which one. */
    class WhichTrack(
        val question: TrackQuestion,
    ) : RouteLoad

    /** The core never started, so no file can be read, whatever it holds. */
    data object Unavailable : RouteLoad
}

/** The state after a file was opened. A failed open keeps the route that was loaded before. */
internal fun UiState.afterRouteLoad(load: RouteLoad): UiState =
    when (load) {
        is RouteLoad.Loaded -> copy(phase = Phase.Ready, route = load.route, problem = if (load.kept) plan.notice else Problem.RouteNotKept)
        is RouteLoad.BadFile -> copy(phase = phaseWithoutLoad(), problem = load.problem)
        is RouteLoad.WhichTrack -> copy(phase = phaseWithoutLoad(), tracks = load.question)
        RouteLoad.Unavailable -> copy(phase = phaseWithoutLoad(), problem = Problem.Other)
    }

/** The state while a file is read, or null when a load or a trip is already under way. */
internal fun UiState.loading(): UiState? =
    if (phase == Phase.Loading ||
        phase == Phase.Driving
    ) {
        null
    } else {
        copy(
            phase = Phase.Loading,
            problem = null,
            note = null,
            tracks = null,
            brought = null,
            rehearsal = null,
            plan = RoadPlan(),
            // They were asked of the route that was wanted before.
            endsOn = emptyList(),
        )
    }

/** The route under the name its library entry has, when it has one. */
internal fun LoadedRoute.named(entry: SavedRoute?): LoadedRoute =
    if (entry?.name == null) this else copy(name = entry.name, endStreet = if (entry.renamed) null else entry.endStreet ?: endStreet)

/** The state after the route was put away. A route being read or driven stays where it is. */
internal fun UiState.withoutRoute(): UiState =
    if (phase == Phase.Ready || phase == Phase.Arrived) {
        // What stands beside a route goes with it, or the next map shows the cameras of this one.
        copy(phase = Phase.Idle, route = null, problem = null, plan = RoadPlan(), roadMarks = null)
    } else {
        this
    }

internal fun UiState.phaseWithoutLoad(): Phase = if (route == null) Phase.Idle else Phase.Ready

/**
 * The state after the core answered. An answer that comes after the driver stopped belongs to a
 * trip that is over and changes nothing.
 */
internal fun UiState.afterUpdate(
    update: Update,
    totals: TripTotals? = null,
): UiState {
    if (phase != Phase.Driving) return this
    val events = update.events
    // One answer can say two things, as a break that fell due while the signal was away: each
    // is read on its own, and only an arrival overrides them all.
    val lost =
        when {
            CoreEvent.SIGNAL_LOST in events -> true
            CoreEvent.SIGNAL_BACK in events -> false
            else -> signalLost
        }
    val due =
        when {
            CoreEvent.BREAK_SUGGESTED in events -> true

            // The vehicle stood long enough with the trip left on: that was the break.
            CoreEvent.BREAK_TAKEN in events -> false

            else -> breakDue
        }
    val next =
        when {
            CoreEvent.ARRIVED in events -> {
                arrived(totals)
            }

            lost != signalLost || due != breakDue || update.signalWeak != signalWeak -> {
                copy(signalLost = lost, signalWeak = update.signalWeak, breakDue = due)
            }

            else -> {
                this
            }
        }
    val paused = update.paused && next.phase == Phase.Driving
    // A pause is the stop that was suggested, however short: the note has done its work.
    return if (next.paused == paused) next else next.copy(paused = paused, breakDue = next.breakDue && !paused)
}

/** The trip to offer again: one whose route is still in the library. */
internal fun UiState.resumableRoute(): SavedRoute? = resumable?.let { marker -> saved.firstOrNull { it.id == marker.routeId } }
