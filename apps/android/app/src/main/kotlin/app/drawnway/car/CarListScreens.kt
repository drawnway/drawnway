package app.drawnway.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import app.drawnway.DriveSession
import app.drawnway.Phase
import app.drawnway.PlacePin
import app.drawnway.PlaceSearch
import app.drawnway.R
import app.drawnway.RouteSource
import app.drawnway.core.FoundPlace
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.herePoint
import app.drawnway.ownRoutes
import app.drawnway.placeText
import app.drawnway.shownFor
import kotlinx.coroutines.launch

/** One row of a list in the car: what it is called, a line under it and what a tap does. */
internal class CarRow(
    val title: String,
    val text: String?,
    val pick: () -> Unit,
)

/** A list with a way back. Rows beyond what the car allows while driving are left out. */
internal abstract class CarListScreen(
    carContext: CarContext,
    protected val car: CarSession,
    protected val session: DriveSession,
    private val title: Int,
    private val empty: Int,
) : Screen(carContext) {
    /** What is said in the place of an empty list. */
    protected open fun emptyText(): Int = empty

    /** Null while they are still being looked for. */
    protected abstract fun rows(): List<CarRow>?

    protected fun string(id: Int): String = car.localized(session.state.value).getString(id)

    override fun onGetTemplate(): Template {
        val header =
            Header
                .Builder()
                .setTitle(string(title))
                .setStartHeaderAction(Action.BACK)
                .build()
        val template = ListTemplate.Builder().setHeader(header)
        val rows = rows() ?: return template.setLoading(true).build()
        val list = ItemList.Builder().setNoItemsMessage(string(emptyText()))
        val limit = carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        for (row in rows.take(limit)) {
            val item = Row.Builder().setTitle(row.title).setOnClickListener(row.pick)
            row.text?.takeIf(String::isNotBlank)?.let { item.addText(it) }
            list.addItem(item.build())
        }
        return template.setSingleList(list.build()).build()
    }

    /** Back to the map with the road to [place] asked for. A trip under way is never replaced. */
    protected fun routeTo(place: PlacePin) {
        screenManager.popToRoot()
        if (session.state.value.phase == Phase.Driving) {
            car.toast(R.string.car_stop_first)
            return
        }
        // The route open stays until there is an answer. What was only being looked for goes.
        if (session.state.value.route == null) {
            session.dropDestination()
            // Still on the map when there turns out to be no road to it.
            session.places.look(place)
        }
        session.roadTrips.routeTo(place)
    }
}

/** The saved routes. A tap opens one on the map, ready to start. */
internal class CarRoutesScreen(
    carContext: CarContext,
    car: CarSession,
    session: DriveSession,
) : CarListScreen(carContext, car, session, R.string.your_routes, R.string.car_no_routes) {
    private val words = car.localized(session.state.value)

    override fun rows(): List<CarRow> {
        val state = session.state.value
        return state.ownRoutes.map { route ->
            val length = shownDistanceText(route.lengthMeters)
            CarRow(route.title?.takeIf(String::isNotBlank) ?: string(R.string.unnamed_route), length) {
                screenManager.popToRoot()
                if (!session.open(RouteSource.Saved(route.id))) car.toast(R.string.car_stop_first)
            }
        }
    }

    private fun shownDistanceText(meters: Double): String = written(words, shownFor(meters, session.state.value.preferences))
}

/** Home, work, the saved places and the recent ones, as destinations. */
internal class CarPlacesScreen(
    carContext: CarContext,
    car: CarSession,
    session: DriveSession,
) : CarListScreen(carContext, car, session, R.string.car_places, R.string.car_no_places) {
    override fun rows(): List<CarRow> {
        val state = session.state.value
        return carPlaces(state.places, state.marks, state.recent).map { (kind, place) ->
            val label = kind?.let(::string)
            val told = !place.name.isNullOrBlank() || place.street != null
            CarRow(if (told || label == null) place.title else label, label.takeIf { told }) { routeTo(place) }
        }
    }
}

/** What a voice assistant asked for, looked up as a search typed on the phone is. */
internal class CarSearchScreen(
    carContext: CarContext,
    car: CarSession,
    session: DriveSession,
    query: String,
) : CarListScreen(carContext, car, session, R.string.car_search_results, R.string.car_no_results) {
    private var found: List<FoundPlace>? = null
    private var problem: RoadProblem? = null

    init {
        lifecycleScope.launch {
            val here = herePoint(carContext.applicationContext, approximate = true)
            val answer = session.roads.find(query, here)
            found = (answer as? PlaceSearch.Found)?.places.orEmpty()
            problem = (answer as? PlaceSearch.Failed)?.problem
            invalidate()
        }
    }

    override fun emptyText(): Int =
        when (problem) {
            null, RoadProblem.Nothing -> R.string.car_no_results
            else -> R.string.car_problem_search
        }

    override fun rows(): List<CarRow>? =
        found?.map { place ->
            // First, as the car cuts a long line at its end.
            val note = if (place.approximate) string(R.string.place_approximate) else ""
            val detail = listOf(note, place.detail).filter(String::isNotEmpty).joinToString(" · ")
            CarRow(place.name.ifBlank { placeText(place.point) }, detail) { routeTo(PlacePin(place.point, place.name)) }
        }
}
