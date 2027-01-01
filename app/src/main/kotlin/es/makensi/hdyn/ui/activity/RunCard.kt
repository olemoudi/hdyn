package es.makensi.hdyn.ui.activity

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import es.makensi.hdyn.R
import es.makensi.hdyn.core.activity.Run
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.distance
import es.makensi.hdyn.ui.components.minSec
import es.makensi.hdyn.ui.theme.Hdyn
import es.makensi.hdyn.ui.theme.Numeric
import es.makensi.hdyn.ui.theme.Spacing

/** The numbers of a run: length, time, pace, and each kilometre. */
@Composable
fun RunCard(r: Run) {
    Column {
        SectionTitle(stringResource(R.string.run_title))
        HCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                Figure(stringResource(R.string.run_distance), distance(r.info.distanceM), Modifier.weight(1f))
                Figure(stringResource(if (r.info.pausedS > 0) R.string.run_time_moving else R.string.run_time), minSec(r.info.movingS), Modifier.weight(1f))
                Figure(stringResource(R.string.run_pace), minSec(r.paceS), Modifier.weight(1.4f))
            }
            if (r.info.pausedS > 0) Text(
                stringResource(R.string.run_paused, minSec(r.info.pausedS), minSec(r.info.durationS)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val splits = r.info.splits
            if (splits.isEmpty()) return@HCard
            Text(stringResource(R.string.run_splits), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = Spacing.s))
            val slowest = splits.max().coerceAtLeast(1)
            splits.forEachIndexed { i, s ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                    Text(stringResource(R.string.run_km, i + 1), style = MaterialTheme.typography.bodyMedium.merge(Numeric), modifier = Modifier.widthIn(min = Spacing.touch))
                    Box(Modifier.weight(1f).height(Spacing.s)) {
                        Box(
                            Modifier.fillMaxWidth(s.toFloat() / slowest).fillMaxHeight()
                                .background(Hdyn.modes.of(Mode.RUN), RoundedCornerShape(topEnd = Spacing.xs, bottomEnd = Spacing.xs)),
                        )
                    }
                    Text(minSec(s), style = MaterialTheme.typography.bodyMedium.merge(Numeric))
                }
            }
        }
    }
}
