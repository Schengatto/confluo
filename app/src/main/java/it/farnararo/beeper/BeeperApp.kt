package it.farnararo.beeper

import android.app.Application
import it.farnararo.beeper.data.MatrixClientManager
import it.farnararo.beeper.data.SessionStore
import it.farnararo.beeper.push.NotificationHelper

class BeeperApp : Application() {
    lateinit var sessionStore: SessionStore
        private set
    lateinit var matrixManager: MatrixClientManager
        private set

    override fun onCreate() {
        super.onCreate()
        sessionStore = SessionStore(this)
        matrixManager = MatrixClientManager(this, sessionStore)
        NotificationHelper.createChannel(this)
    }
}
