package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.drawnway.R

/** Told in words when there is none: some languages count zero as one, which reads wrong here. */
@Composable
internal fun turnsText(turns: Int): String =
    if (turns == 0) stringResource(R.string.no_turns) else pluralStringResource(R.plurals.turns, turns, turns)
