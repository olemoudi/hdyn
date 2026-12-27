package es.makensi.hdyn

import es.makensi.hdyn.diag.Cpu
import es.makensi.hdyn.core.detect.Phase
import android.app.Application
import android.os.Build
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.diag.Redactor
import es.makensi.hdyn.net.Http
import es.makensi.hdyn.tracking.TripNotifications
import es.makensi.hdyn.update.Distribution
import es.makensi.hdyn.update.PrivateRepoSource
import es.makensi.hdyn.update.SharedPrefsUpdatePrefs
import es.makensi.hdyn.update.UpdateChannel
import es.makensi.hdyn.update.Updates
import kotlinx.coroutines.launch
import java.io.File

class HdynApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        DiagLog.init(this) // everything after this is caught, crashes included
        DiagLog.i("App", "process start ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.GIT_SHA} api ${Build.VERSION.SDK_INT}")
        container = AppContainer(this)
        val secrets = container.secrets
        Redactor.knownSecrets = { secrets.decryptedValues() }
        File(filesDir, "exit_seen").delete() // DiagLog.init logs the exits; until 0.1.8 they were logged here too
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                DiagLog.i("App", "shown")
                container.scope.launch { container.onAppShown() }
            }
            override fun onStop(owner: LifecycleOwner) = DiagLog.i("App", "hidden, ${Cpu.since()}")
        })
        Updates.init(
            this, SharedPrefsUpdatePrefs(this, UpdateChannel.ALPHA),
            PrivateRepoSource(Http.client, token = { secrets.githubToken() }, repo = Distribution.REPO), Http.client,
        )
        Updates.busy = { container.tracker.state.value.phase == Phase.MOVING }
        TripNotifications.channels(this)
        container.scheduleBackground()
        container.scope.launch {
            container.knowledge.ensureLoaded()
            container.armTracking()
        }
    }
}
