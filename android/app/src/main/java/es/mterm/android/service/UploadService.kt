package es.mterm.android.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import es.mterm.android.R
import es.mterm.android.ui.MainActivity

/**
 * Servicio en primer plano mientras se sube un fichero, desde que se abre el selector hasta que
 * la subida acaba. No hace nada: está para que Android no trate a la app como «en segundo
 * plano». Android 15 destruye las conexiones de una app unos 5 s después de dejar de verse, y
 * el selector de ficheros es otra app: sin esto, elegir el fichero mataba el shell SSH desde el
 * que se subía (una sesión de mterm se reconecta sola, pero también cortaba una subida larga
 * al salir de la app).
 */
class UploadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Subida de ficheros", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_mterm)
            .setContentTitle("Subiendo un fichero")
            .setContentText("La conexión con el servidor se mantiene mientras dura")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
        // Siempre, aunque ya no haga falta: Android exige `startForeground` tras `startForegroundService`.
        val ok = runCatching {
            ServiceCompat.startForeground(this, ID, n, if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        }.isSuccess
        val wanted = synchronized(lock) {
            running = this
            users > 0
        }
        if (!ok || !wanted) stop()
        return START_NOT_STICKY
    }

    /** Android 15 limita los servicios `dataSync` (6 h al día): si se agota, hay que parar. */
    override fun onTimeout(startId: Int, fgsType: Int) = stop()

    private fun stop() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        synchronized(lock) { if (running === this) running = null }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "upload"
        private const val ID = 3

        private val lock = Any()
        /** Cuántos lo necesitan ahora (el diálogo de subir, una subida en marcha). */
        private var users = 0
        private var running: UploadService? = null

        /** Alguien empieza a necesitarlo. Con la app a la vista (si no, Android no deja arrancarlo). */
        fun acquire(context: Context) {
            val start = synchronized(lock) { users++ == 0 }
            if (start) runCatching { context.startForegroundService(Intent(context, UploadService::class.java)) }
        }

        /** Uno menos; sin nadie, se para (si aún no había arrancado, se para él al arrancar). */
        fun release() {
            val service = synchronized(lock) {
                if (users > 0) users--
                running.takeIf { users == 0 }
            }
            service?.stop()
        }
    }
}
