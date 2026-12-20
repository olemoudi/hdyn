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
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) takeSharedPoint(intent)
        setContent { HdynTheme { HdynRoot() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeSharedPoint(intent)
    }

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
