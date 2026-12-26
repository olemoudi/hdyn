package es.makensi.hdyn.ui.routes

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Paths
import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.analysis.Trials
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trial
import es.makensi.hdyn.core.model.TrialOutcome
import es.makensi.hdyn.ui.InsightText
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.duration

/** A way being tried and how it goes, or what came of it. [onClick]: null on the route's own screen. */
@Composable
fun TrialCard(t: Trial, route: Route, onClick: (() -> Unit)?) {
    val ctx = LocalContext.current
    HCard(onClick = onClick) {
        if (t.endedAt == null) {
            val done = remember(t, route) { Trials.progress(t, route).tries.size }
            Text(stringResource(R.string.trial_title, InsightText.trialName(ctx, t, route)), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.trial_progress, minOf(done, Trials.TARGET), Trials.TARGET), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (onClick == null) TextButton(onClick = { ctx.container.edit("trial dropped") { dropTrial(t.id) } }) { Text(stringResource(R.string.trial_stop)) }
        } else {
            val (title, body) = InsightText.of(ctx, Insight.TrialResult(route, t))
            Text(title, style = MaterialTheme.typography.titleMedium)
            val saved = remember(t, route) { Trials.saved(t, route) }
            Text(
                saved?.let { pluralStringResource(R.plurals.trial_saved, it.trips, it.trips, duration(it.seconds)) } ?: body,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The route's trial going on, or else the last one that gave an answer. */
fun trialToShow(trials: List<Trial>, r: Route): Trial? = trials.filter { it.from == r.from.id && it.to == r.to.id }.let { l ->
    l.lastOrNull { it.endedAt == null } ?: l.lastOrNull { it.outcome != TrialOutcome.DROPPED }
}

/** "Try it": hidden while the route has a trial going on. */
@Composable
fun TryButton(route: Route, trying: Boolean, mode: Mode, variantKey: String? = null, track: String = "", label: String = "", name: String? = null) {
    if (trying) return
    val c = LocalContext.current.container
    OutlinedButton(onClick = {
        c.edit("trial started") {
            val now = System.currentTimeMillis()
            startTrial(Trial("t$now", route.from.id, route.to.id, Paths.family(mode), now, variantKey, track, label))
        }
    }) { Text(if (name == null) stringResource(R.string.trial_start, Trials.TARGET) else stringResource(R.string.trial_start_way, name)) }
}
