package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** The two legal texts, readable at any time. Their version is [TERMS_VERSION]. */
internal enum class LegalText(
    val heading: Int,
) {
    Terms(R.string.terms_heading),
    Privacy(R.string.privacy_heading),
}

/** A paragraph of a legal text. [bold] marks the limits the law wants set apart. */
private class Paragraph(
    val text: String,
    val bold: Boolean = false,
)

@Composable
private fun plain(id: Int) = Paragraph(stringResource(id))

@Composable
private fun strong(id: Int) = Paragraph(stringResource(id), bold = true)

@Composable
private fun terms(): List<Paragraph> {
    val name = stringResource(R.string.publisher_name)
    val contact = stringResource(R.string.publisher_contact)
    return listOf(
        Paragraph(stringResource(R.string.terms_01, name, contact)),
        plain(R.string.terms_02),
        plain(R.string.terms_03),
        plain(R.string.terms_04),
        plain(R.string.terms_05),
        plain(R.string.terms_06),
        plain(R.string.terms_07),
        plain(R.string.terms_08),
        plain(R.string.terms_09),
        plain(R.string.terms_10),
        plain(R.string.terms_11),
        plain(R.string.terms_12),
        plain(R.string.terms_13),
        strong(R.string.terms_13_5),
        strong(R.string.terms_13_6),
        plain(R.string.terms_14),
        plain(R.string.terms_15),
        plain(R.string.terms_16),
        plain(R.string.terms_17),
        plain(R.string.terms_17_1),
        plain(R.string.terms_18),
        strong(R.string.terms_19),
        strong(R.string.terms_19_keeps),
        plain(R.string.terms_20),
        plain(R.string.terms_21),
        plain(R.string.terms_22),
        plain(R.string.terms_23),
        Paragraph(stringResource(R.string.terms_24, contact)),
    )
}

/** Every request the app makes has a row here: a new one must add its own. */
@Composable
private fun privacy(): List<Paragraph> {
    val name = stringResource(R.string.publisher_name)
    val contact = stringResource(R.string.publisher_contact)
    return listOf(
        plain(R.string.privacy_intro),
        Paragraph(stringResource(R.string.privacy_responsible, name, contact)),
        plain(R.string.privacy_requests),
        plain(R.string.privacy_row_map),
        plain(R.string.privacy_row_download),
        plain(R.string.privacy_row_regions),
        plain(R.string.privacy_row_search),
        plain(R.string.privacy_row_route),
        plain(R.string.privacy_row_way_back),
        plain(R.string.privacy_row_drawing),
        plain(R.string.privacy_row_heights),
        plain(R.string.privacy_row_weather),
        plain(R.string.privacy_row_line),
        plain(R.string.privacy_row_unlit),
        plain(R.string.privacy_row_squares),
        plain(R.string.privacy_row_around),
        plain(R.string.privacy_row_overpass),
        plain(R.string.privacy_row_lists),
        plain(R.string.privacy_row_rest),
        plain(R.string.privacy_row_chargers),
        plain(R.string.privacy_row_tolls),
        plain(R.string.privacy_row_hours),
        plain(R.string.privacy_row_planned),
        plain(R.string.privacy_row_calendar),
        plain(R.string.privacy_row_recorded),
        plain(R.string.privacy_row_plate),
        plain(R.string.privacy_row_note),
        plain(R.string.privacy_row_tracker),
        plain(R.string.privacy_row_cloud),
        plain(R.string.privacy_row_folder),
        plain(R.string.privacy_row_share),
        plain(R.string.privacy_row_recording),
        plain(R.string.privacy_regions_local),
        plain(R.string.privacy_cameras_alone),
        plain(R.string.privacy_stays),
        plain(R.string.privacy_visible),
        plain(R.string.privacy_microphone),
        plain(R.string.privacy_speech),
        plain(R.string.privacy_basis),
        plain(R.string.privacy_countries),
        plain(R.string.privacy_retention),
        plain(R.string.privacy_rights),
        plain(R.string.privacy_children),
        plain(R.string.privacy_changes),
    )
}

/** One legal text in full, with its version and date. [extra] is a second button beside Close. */
@Composable
internal fun LegalDialog(
    legal: LegalText,
    onDismiss: () -> Unit,
    extra: (@Composable () -> Unit)? = null,
) {
    val paragraphs = if (legal == LegalText.Terms) terms() else privacy()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(legal.heading)) },
        text = {
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        stringResource(R.string.legal_version, TERMS_VERSION, stringResource(R.string.legal_effective_date)),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    for (paragraph in paragraphs) {
                        Text(paragraph.text, fontWeight = if (paragraph.bold) FontWeight.Bold else null)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        dismissButton = extra,
    )
}
