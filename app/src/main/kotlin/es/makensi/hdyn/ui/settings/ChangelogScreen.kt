package es.makensi.hdyn.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import es.makensi.hdyn.BuildConfig
import es.makensi.hdyn.R
import es.makensi.hdyn.core.model.Changelog
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.loaded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Every release's notes, bundled with the app (`changelog.json`, built from `release-notes/`): newest first, offline. */
@Composable
fun ChangelogScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val lang = LocalConfiguration.current.locales[0].language
    val entries by loaded("changelog") {
        withContext(Dispatchers.IO) {
            runCatching { ctx.assets.open("changelog.json").use { String(it.readBytes()) } }
                .map { Changelog.parse(it, BuildConfig.VERSION_NAME) }.getOrDefault(emptyList())
        }
    }
    SettingsPage(stringResource(R.string.news_title), onBack) {
        for (e in entries ?: return@SettingsPage) {
            SectionTitle(e.version)
            HCard { Text(e.text(lang), style = MaterialTheme.typography.bodyMedium) }
        }
    }
}
