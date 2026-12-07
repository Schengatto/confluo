package it.farnararo.confluo

import android.app.Application
import it.farnararo.confluo.data.MatrixClientManager
import it.farnararo.confluo.data.SessionStore
import it.farnararo.confluo.push.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.matrix.rustcomponents.sdk.LogLevel
import org.matrix.rustcomponents.sdk.TracingConfiguration
import org.matrix.rustcomponents.sdk.initPlatform

class ConfluoApp : Application() {
    /** Scope di processo per lavori brevi avviati da servizi e receiver (es. push). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var sessionStore: SessionStore
        private set
    lateinit var matrixManager: MatrixClientManager
        private set

    override fun onCreate() {
        super.onCreate()
        org.matrix.rustsdk.Android.init(this)
        runCatching {
            initPlatform(
                TracingConfiguration(
                    logLevel = LogLevel.INFO,
                    traceLogPacks = emptyList(),
                    extraTargets = emptyList(),
                    writeToStdoutOrSystem = true,
                    writeToFiles = null,
                    sentryConfig = null,
                ),
                true,
            )
        }
        sessionStore = SessionStore(this)
        matrixManager = MatrixClientManager(this, sessionStore)
        NotificationHelper.createChannel(this)
    }
}
