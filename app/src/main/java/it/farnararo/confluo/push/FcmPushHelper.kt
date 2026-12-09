package it.farnararo.confluo.push

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging

/**
 * Wrapper sicuro per Firebase Cloud Messaging: se `google-services.json` non è presente
 * nella build, [isAvailable] restituisce false senza eccezioni.
 */
object FcmPushHelper {
    private const val TAG = "ConfluoFcm"

    fun isAvailable(context: Context): Boolean =
        runCatching { FirebaseApp.getApps(context).isNotEmpty() }.getOrDefault(false)

    fun fetchToken(context: Context, onToken: (String) -> Unit) {
        if (!isAvailable(context)) return
        runCatching {
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { token ->
                    if (!token.isNullOrBlank()) onToken(token)
                }
                .addOnFailureListener { err ->
                    Log.w(TAG, "Impossibile ottenere il token FCM", err)
                }
        }.onFailure { err ->
            Log.w(TAG, "FCM non inizializzato", err)
        }
    }
}
