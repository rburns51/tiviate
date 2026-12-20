package app.tiviate

import android.app.Application
import app.tiviate.ui.images.buildImageLoader
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class TiviateApp : Application(), SingletonImageLoader.Factory {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        // The language table's state is made here, before any screen draws: made first by a background thread (a restore)
        // while a screen was drawing, reading it closed Tiviate ("created after the snapshot was taken", restore tests).
        app.tiviate.ui.I18n.current
        app.tiviate.data.Logs.keepCrashes(this)
        app.tiviate.data.EventLog.init(this)
        graph = AppGraph(this)
        // Sedate TV: the account sync idles until this TV is signed in.
        if (BuildConfig.SEDATE) graph.attachAccountSync(graph.account)
        app.tiviate.data.update.AutoUpdater.init(this) // Sedate: quiet updates (Settings → About → Install updates automatically)
        // Owner (0.7.7): useful features on by default, also for earlier installs, once.
        graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { graph.settings.turnOnNewDefaults() }
        // Profiles off (also after a damaged settings file started fresh): no kids profile's groups limit the channels.
        graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { graph.profiles.dropKidsLimitsWhenOff() }
        // Problems Tiviate notices go to the developer when the viewer turned automatic reports on (Settings → About).
        app.tiviate.data.EventLog.onProblem = { note ->
            graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                if (graph.settings.settings.first().autoCrashReports) app.tiviate.data.Reports.sendProblem(this@TiviateApp, graph.http, note)
            }
        }
        // Sedate TV: automatic deletion of recordings runs once at start and after each recording finishes (off when its rules are).
        app.tiviate.data.record.AutoDeleteRunner.start(this)
        // Sedate TV (dvr-storage): uploads to Google Drive carry on after a restart; stopped ones are tried again daily.
        app.tiviate.data.record.DriveRecordings.start(this)
        // "Logos folder": its pictures are read at start and whenever another folder is picked.
        graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            graph.settings.settings.map { it.logoFolder }.distinctUntilChanged().collect { app.tiviate.ui.components.LocalLogos.index(this@TiviateApp, it) }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        app.tiviate.ui.components.LogoUrls.init(this)
        return buildImageLoader(this, graph.http)
    }
}
