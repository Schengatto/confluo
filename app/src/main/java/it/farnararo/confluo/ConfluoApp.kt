package it.farnararo.confluo

import android.app.Application
import it.farnararo.confluo.data.MatrixClientManager
import it.farnararo.confluo.data.SessionStore
import it.farnararo.confluo.push.NotificationHelper

class ConfluoApp : Application() {
    lateinit var sessionStore: SessionStore
        private set
    lateinit var matrixManager: MatrixClientManager
        private set

    override fun onCreate() {
        super.onCreate()
        org.matrix.rustsdk.Android.init(this)
        sessionStore = SessionStore(this)
        matrixManager = MatrixClientManager(this, sessionStore)
        NotificationHelper.createChannel(this)
    }
}
