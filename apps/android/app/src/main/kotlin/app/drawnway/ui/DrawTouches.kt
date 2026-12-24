package app.drawnway.ui

import android.graphics.PointF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.drawnway.Drawing
import app.drawnway.core.Point
import app.drawnway.legNear
import app.drawnway.line
import app.drawnway.metersApart
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import kotlin.math.hypot

/** Half of the smallest target a finger can be asked to hit. */
private val REACH = 24.dp

/** A line drawn by hand has at most this many points: a finger that never lifts must not fill the memory. */
private const val MAX_HAND_POINTS = 2_000

/** What a finger does on the map of a drawing. */
internal class DrawGestures(
    val add: (Point) -> Unit,
    val select: (Int) -> Unit,
    val move: (Int, Point) -> Unit,
    /** Puts a point on a leg, where the line was pulled to. */
    val insert: (Int, Point) -> Unit,
    /** Goes on along the line the finger drew. */
    val drawn: (List<Point>) -> Unit,
)

@Composable
internal fun DrawTouches(
    mapView: MapView,
    map: MapLibreMap?,
    style: Style?,
    drawing: Drawing,
    gestures: DrawGestures,
    byHand: Boolean,
) {
    val shown by rememberUpdatedState(drawing)
    val now by rememberUpdatedState(gestures)
    val hand by rememberUpdatedState(byHand)
    val reachPx = with(LocalDensity.current) { REACH.toPx() }
    DisposableEffect(mapView, map, style) {
        if (map == null || style == null) return@DisposableEffect onDispose {}
        val tap =
            MapLibreMap.OnMapClickListener { at ->
                now.add(Point(at.latitude, at.longitude))
                true
            }
        val drag =
            DrawTouch(
                map = map,
                reachPx = reachPx,
                slopPx = ViewConfiguration.get(mapView.context).scaledTouchSlop.toFloat(),
                drawing = { shown },
                byHand = { hand },
                previewPoints = { showPoints(style, POINTS_SOURCE, it) },
                previewLine = { showLine(style, it) },
                gestures = { now },
            )
        map.addOnMapClickListener(tap)
        mapView.setOnTouchListener(drag)
        onDispose {
            map.removeOnMapClickListener(tap)
            mapView.setOnTouchListener(null)
            drag.forget(mapView)
        }
    }
}

/** What the finger that is down has hold of. */
private sealed interface Held {
    data class OnPoint(
        val index: Int,
    ) : Held

    data class OnLeg(
        val index: Int,
    ) : Held

    class Pen(
        val line: MutableList<Point>,
        /** What is drawn already, thinned out: it is given to the map again at every step of the finger. */
        val before: List<Point>,
        var last: PointF,
    ) : Held
}

/**
 * Takes a touch that starts on a point, so the map stays still under it: let go where it was,
 * it picks the point, and let go elsewhere, it moves it. A finger that rests on the line takes
 * hold of it and pulls it to where it is let go. Every other touch is the map's.
 */
private class DrawTouch(
    private val map: MapLibreMap,
    private val reachPx: Float,
    private val slopPx: Float,
    private val drawing: () -> Drawing,
    private val byHand: () -> Boolean,
    private val previewPoints: (List<Point>) -> Unit,
    private val previewLine: (List<Point>) -> Unit,
    private val gestures: () -> DrawGestures,
) : View.OnTouchListener {
    private var held: Held? = null
    private var down = PointF()
    private var dragged = false

    /** A second finger came down: the rest of this touch does nothing. */
    private var given = false

    /** Takes hold of the line if the finger is still resting on it by then. */
    private var resting: Runnable? = null

    fun forget(view: View) {
        resting?.let(view::removeCallbacks)
        resting = null
    }

    override fun onTouch(
        view: View,
        event: MotionEvent,
    ): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) start(view, event)
        dragged = dragged || hypot(event.x - down.x, event.y - down.y) > slopPx
        val hold = held
        if (hold == null) {
            val stays = event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE
            if (dragged || !stays) forget(view)
            return false
        }
        follow(view, event, hold)
        return true
    }

    /** What the finger does with what it [hold]s. */
    private fun follow(
        view: View,
        event: MotionEvent,
        hold: Held,
    ) {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!given && dragged && moved(hold, event)) drag(hold, under(event))
            }

            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                given = true
                restore()
            }

            MotionEvent.ACTION_UP -> {
                if (!given) finish(view, hold, under(event))
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) held = null
    }

    private fun start(
        view: View,
        event: MotionEvent,
    ) {
        forget(view)
        down = PointF(event.x, event.y)
        dragged = false
        given = false
        held =
            if (byHand()) {
                Held.Pen(mutableListOf(under(event)), thinned(drawing().trace.line()), PointF(event.x, event.y))
            } else {
                pointAt(
                    event,
                )?.let(Held::OnPoint)
            }
        if (held != null || !drawing().canAdd) return
        val leg = legAt(event) ?: return
        val hold = Runnable { takeLine(view, leg) }
        resting = hold
        view.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
    }

    /** A pen that hardly moved since its last point draws none. */
    private fun moved(
        hold: Held,
        event: MotionEvent,
    ): Boolean {
        if (hold !is Held.Pen) return true
        if (hypot(event.x - hold.last.x, event.y - hold.last.y) < slopPx / 2) return false
        hold.last = PointF(event.x, event.y)
        return true
    }

    /** The map had this touch until now: it is told that it ended, and the finger has the line. */
    private fun takeLine(
        view: View,
        leg: Int,
    ) {
        resting = null
        held = Held.OnLeg(leg)
        val now = SystemClock.uptimeMillis()
        val end = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, down.x, down.y, 0)
        view.onTouchEvent(end)
        end.recycle()
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        drag(Held.OnLeg(leg), under(down))
    }

    private fun pointAt(event: MotionEvent): Int? =
        drawing()
            .trace.points
            .map { map.projection.toScreenLocation(LatLng(it.lat, it.lng)) }
            .withIndex()
            .map { (index, at) -> index to hypot(at.x - event.x, at.y - event.y) }
            .filter { it.second <= reachPx }
            .minByOrNull { it.second }
            ?.first

    /** The leg under the finger, unless it is locked. */
    private fun legAt(event: MotionEvent): Int? {
        val at = under(event)
        val reach = metersApart(at, under(PointF(event.x + reachPx, event.y)))
        val trace = drawing().trace
        return trace.legNear(at, reach)?.takeIf { !trace.legs[it].locked }
    }

    private fun drag(
        hold: Held,
        to: Point,
    ) {
        val points = drawing().trace.points
        when (hold) {
            is Held.OnPoint -> {
                if (drawing().isFree(hold.index)) previewPoints(points.mapIndexed { at, point -> if (at == hold.index) to else point })
            }

            is Held.OnLeg -> {
                previewPoints(points.take(hold.index + 1) + to + points.drop(hold.index + 1))
            }

            is Held.Pen -> {
                if (hold.line.size < MAX_HAND_POINTS) hold.line += to
                previewLine(hold.before + hold.line)
            }
        }
    }

    private fun finish(
        view: View,
        hold: Held,
        at: Point,
    ) {
        view.performClick()
        when (hold) {
            is Held.OnPoint -> if (dragged) gestures().move(hold.index, at) else gestures().select(hold.index)
            is Held.OnLeg -> gestures().insert(hold.index, at)
            is Held.Pen -> if (dragged) gestures().drawn(hold.line + at) else gestures().add(at)
        }
    }

    private fun restore() {
        previewPoints(drawing().trace.points)
        previewLine(drawing().trace.line())
    }

    private fun under(event: MotionEvent): Point = under(PointF(event.x, event.y))

    private fun under(spot: PointF): Point {
        val at = map.projection.fromScreenLocation(spot)
        return Point(at.latitude, at.longitude)
    }
}

/** The most points of the line shown behind the pen. */
private const val MAX_BEHIND_PEN = 1_000

/** Some of the points of [line], its last one always among them. */
private fun thinned(line: List<Point>): List<Point> {
    if (line.size <= MAX_BEHIND_PEN) return line
    val step = line.size / MAX_BEHIND_PEN + 1
    return line.filterIndexed { index, _ -> index % step == 0 || index == line.lastIndex }
}
