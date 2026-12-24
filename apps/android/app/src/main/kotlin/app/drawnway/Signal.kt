package app.drawnway

import androidx.annotation.StringRes

/** What to call the signal when no position can be used, or null while the vehicle is seen. */
@StringRes
internal fun UiState.signalTitle(): Int? =
    when {
        !signalLost -> null
        signalWeak -> R.string.signal_weak_title
        else -> R.string.signal_lost_title
    }
