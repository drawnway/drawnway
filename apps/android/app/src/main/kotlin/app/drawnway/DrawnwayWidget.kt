package app.drawnway

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.LocaleList
import android.view.View
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import app.drawnway.ui.label
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.concurrent.thread

private const val DEFAULT_HEIGHT_DP = 110
private val ROUTE_ROWS = listOf(R.id.widget_route_1, R.id.widget_route_2, R.id.widget_route_3)

/** Home, work and the newest routes on the home screen. A tap opens one ready, and never starts it. */
class DrawnwayWidget : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) = redraw(context.applicationContext)

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) = redraw(context.applicationContext)

    /** The library and the places are files, read off the main thread while the system waits. */
    private fun redraw(context: Context) {
        val pending = goAsync()
        thread {
            try {
                updateWidgets(context)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Draws the widgets again when the routes, home, work or the language change. */
@Composable
internal fun FollowWidgets(state: UiState) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(state.saved, state.places, state.marks, state.preferences.language) {
        withContext(Dispatchers.IO) { updateWidgets(context) }
    }
}

/** Reads files: call it off the main thread. Nothing is read with no widget on the home screen. */
private fun updateWidgets(context: Context) {
    // Null on a device with no widgets.
    val manager: AppWidgetManager = AppWidgetManager.getInstance(context) ?: return
    val ids = manager.getAppWidgetIds(ComponentName(context, DrawnwayWidget::class.java))
    if (ids.isEmpty()) return
    val language = PreferenceStore(context).read().language
    val words = language?.let { context.withLocales(LocaleList.forLanguageTags(it.tag)) } ?: context
    val marked = storedMarkedPlaces(context)
    val saved = RouteLibrary(File(context.filesDir, "routes")).list().filterNot(SavedRoute::spare)
    for (id in ids) {
        val height = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
        val content =
            widgetContent(marked, saved, height.takeIf { it > 0 } ?: DEFAULT_HEIGHT_DP, context.resources.configuration.fontScale)
        manager.updateAppWidget(id, views(context, words, content))
    }
}

private fun views(
    context: Context,
    words: Context,
    content: WidgetContent,
): RemoteViews {
    val views = RemoteViews(context.packageName, R.layout.widget_home)
    views.setViewVisibility(R.id.widget_empty, shownIf(content.empty))
    views.setTextViewText(R.id.widget_empty, words.getString(R.string.widget_empty))
    views.setOnClickPendingIntent(R.id.widget_empty, opening(context, Intent(context, MainActivity::class.java), "app"))
    views.setViewVisibility(R.id.widget_places, shownIf(content.places.isNotEmpty()))
    for (mark in PlaceMark.entries) {
        val view = if (mark == PlaceMark.Home) R.id.widget_home else R.id.widget_work
        val place = content.places.firstOrNull { it.first == mark }?.second
        views.setViewVisibility(view, shownIf(place != null))
        if (place == null) continue
        views.setTextViewText(view, words.getString(mark.label()))
        // The same request the shortcuts of home and work send.
        val go = Intent(Intent.ACTION_VIEW, guidanceAddress(place.point).toUri(), context, MainActivity::class.java)
        views.setOnClickPendingIntent(view, opening(context, go, mark.key))
    }
    ROUTE_ROWS.forEachIndexed { index, view ->
        val route = content.routes.getOrNull(index)
        views.setViewVisibility(view, shownIf(route != null))
        if (route == null) return@forEachIndexed
        views.setTextViewText(view, route.title ?: words.getString(R.string.unnamed_route))
        // The address tells the pending intents of two routes apart. Nothing reads it.
        val open = routeOpening(context, route.id).setData("drawnway-widget:${route.id}".toUri())
        views.setOnClickPendingIntent(view, opening(context, open, route.id))
    }
    return views
}

private fun shownIf(shown: Boolean): Int = if (shown) View.VISIBLE else View.GONE

private fun opening(
    context: Context,
    intent: Intent,
    key: String,
): PendingIntent =
    PendingIntent.getActivity(
        context,
        key.hashCode(),
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
