package app.drawnway.ui

import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalFocusManager
import app.drawnway.Preferences
import app.drawnway.core.FoundPlace

/** Tells the clock over the menu that what is under it is dark, for as long as the menu is open. */
@Composable
internal fun DarkTopUnder(drawer: DrawerState) {
    val darkTop = LocalDarkTop.current
    val menuShown = drawer.targetValue == DrawerValue.Open
    val focus = LocalFocusManager.current
    LaunchedEffect(menuShown) {
        darkTop(menuShown)
        // Closed while a field was written in, the menu would leave the keyboard over the map.
        if (!menuShown && drawer.isOpen) focus.clearFocus()
    }
}

/** The same for a screen of its own with a dark title, for as long as it is there. */
@Composable
internal fun DarkTopHere() {
    val darkTop = LocalDarkTop.current
    DisposableEffect(Unit) {
        darkTop(true)
        onDispose { darkTop(false) }
    }
}

/** The menu, which gets out of the way of a place it shows on the map. */
@Composable
internal fun MenuOverMap(
    preferences: Preferences,
    menu: MenuActions,
    lists: MenuLists,
    library: LibraryActions,
    places: PlaceActions,
    inSight: Boolean,
    close: () -> Unit,
) {
    val showPlace = { place: FoundPlace ->
        close()
        library.close()
        places.showFound(place)
    }
    CompositionLocalProvider(LocalShowPlace provides showPlace, LocalInSight provides inSight) {
        Menu(preferences, preferences.unitsInUse, menu, lists, onLearn = close)
    }
}
