package es.makensi.hdyn.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.model.PlaceKind
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.InsightText
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.launch

/** One finding, wherever it belongs ([Insight.where]): Home, its route or Places. */
@Composable
fun InsightCard(i: Insight, nav: Nav) {
    val c = LocalContext.current.container
    val scope = rememberCoroutineScope()
    val target: Detail? = when (i) {
        is Insight.Advice -> Detail.RouteD(i.route.from.id, i.route.to.id)
        is Insight.TrialResult -> Detail.RouteD(i.route.from.id, i.route.to.id)
        is Insight.SuggestPlace -> Detail.PlaceD(i.place.id)
        else -> null // on its route's screen already, or answered with its own buttons
    }
    HCard(onClick = target?.let { t -> { nav.open(t) } }) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(
                Icons.Outlined.Lightbulb, contentDescription = null, tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(top = 2.dp).size(20.dp),
            )
            Spacer(Modifier.size(Spacing.m))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                val (title, body) = InsightText.of(LocalContext.current, i)
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // A guess is answered with its own "No", which does the same.
            if (i !is Insight.PlaceGuess) IconButton(onClick = { scope.launch { c.dismissInsight(i.id) } }) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.dismiss))
            }
        }
        // "Save it": the place's own dialog (name, kind, radius, map), one tap from here.
        if (i is Insight.SuggestPlace || i is Insight.SuggestSpot) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedButton(onClick = {
                    when (i) {
                        is Insight.SuggestPlace -> c.sharedPoints.editPlace(i.place.id)
                        is Insight.SuggestSpot -> c.sharedPoints.newAt(i.spot.lat, i.spot.lon)
                        else -> Unit
                    }
                }) { Text(stringResource(R.string.suggest_save)) }
                TextButton(onClick = {
                    when (i) {
                        is Insight.SuggestPlace -> c.edit("suggested place ignored") { updatePlace(i.place.copy(ignored = true)) }
                        is Insight.SuggestSpot -> c.edit("suggested spot ignored") { ignoreSpot(i.spot.lat, i.spot.lon) }
                        else -> Unit
                    }
                }) { Text(stringResource(R.string.suggest_not_place)) }
            }
        }
        if (i is Insight.PlaceGuess) {
            val name = stringResource(if (i.kind == PlaceKind.HOME) R.string.kind_home else R.string.kind_work)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedButton(onClick = {
                    c.edit("place guess confirmed") { saveAnchor(i.place.copy(kind = i.kind, name = name)); dismissInsight(i.id) }
                }) { Text(stringResource(R.string.guess_yes, stringResource(if (i.kind == PlaceKind.HOME) R.string.kind_home_lower else R.string.kind_work_lower))) }
                TextButton(onClick = { scope.launch { c.dismissInsight(i.id) } }) { Text(stringResource(R.string.guess_no)) }
            }
        }
    }
}
