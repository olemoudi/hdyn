package es.makensi.hdyn.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import es.makensi.hdyn.R
import es.makensi.hdyn.core.analysis.Variant
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.ui.theme.Numeric
import es.makensi.hdyn.ui.theme.Spacing

/** "Casa → Trabajo", or "Vuelta desde Casa" for a loop. */
@Composable
fun tripTitle(t: Trip, places: Map<String, Place>): String {
    val from = places[t.fromPlace]
    val to = places[t.toPlace]
    return if (t.fromPlace != null && t.fromPlace == t.toPlace) stringResource(R.string.trip_loop_from, placeName(from))
    else stringResource(R.string.route_from_to, placeName(from), placeName(to))
}

@Composable
fun variantName(v: Variant): String = v.name ?: stringResource(R.string.variant_letter, v.letter.toString(), modeName(v.mode))

/** [title]: what tells the trips of this list apart, when it is not the places. [withDay]: the list is not split by days. */
@Composable
fun TripRow(t: Trip, places: Map<String, Place>, title: String = tripTitle(t, places), withDay: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Spacing.touch).clickable(onClick = onClick).padding(vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        ModeBadge(t.effectiveMode)
        Column(Modifier.weight(1f)) {
            Text(
                title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                textDecoration = if (t.excluded) TextDecoration.LineThrough else null,
            )
            Text(
                (if (withDay) tripDay(t.start) + " · " else "") + stringResource(R.string.trip_row_sub, clock(t.start), clock(t.end), distance(t.distanceM)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(duration(t.durationS), style = Numeric, color = if (t.excluded) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
    }
}
