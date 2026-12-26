package es.makensi.hdyn

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import es.makensi.hdyn.ui.HdynRoot
import es.makensi.hdyn.ui.theme.HdynTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Auto: dark icons on the light scheme, light ones on the dark.
        val bars = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) { takeSharedPoint(intent); takeRoute(intent) }
        setContent { HdynTheme { HdynRoot() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeSharedPoint(intent)
        takeRoute(intent)
    }

    /** A finding's notification: straight to its route. */
    private fun takeRoute(intent: Intent?) {
        intent?.getStringExtra(EXTRA_ROUTE)?.let { container.openRoute.value = it }
    }

    companion object { const val EXTRA_ROUTE = "es.makensi.hdyn.route" }

    /** A point shared from a map app ("Share → HDYN") or a `geo:` link opened with HDYN. */
    private fun takeSharedPoint(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND -> container.sharedPoints.accept(
                listOfNotNull(intent.getStringExtra(Intent.EXTRA_SUBJECT), intent.getStringExtra(Intent.EXTRA_TEXT)).joinToString("\n"),
                "share",
            )
            Intent.ACTION_VIEW -> intent.dataString?.let { container.sharedPoints.accept(it, "view") }
        }
    }
}
