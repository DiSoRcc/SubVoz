package com.subvoz.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.DisplayMetrics
import android.view.Display
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale

fun aplicarVoz(tts: TextToSpeech, prefs: SharedPreferences) {
    val velocidad = 0.5f + prefs.getInt("rate", 5) * 0.1f
    val tono = when (prefs.getInt("voz", 0)) {
        1 -> 1.3f
        2 -> 0.7f
        else -> 1.0f
    }
    tts.setSpeechRate(velocidad)
    tts.setPitch(tono)
}

class CaptureService : Service() {

    companion object {
        const val ACTION_STOP = "com.subvoz.app.STOP"
        const val CANAL = "subvoz"
    }

    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var tts: TextToSpeech? = null
    private var ttsListo = false
    private val reconocedor = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var anchoActual = 0
    private var altoActual = 0
    private var ocupado = false
    private var corriendo = false
    private var candidato = ""
    private var veces = 0
    private var hablado = ""

    private val tick = object : Runnable {
        override fun run() {
            if (!corriendo) return
            try {
                capturar()
            } catch (e: Exception) {
                ocupado = false
            }
            handler.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("subvoz", Context.MODE_PRIVATE)
        tts = TextToSpeech(this) { estado ->
            if (estado == TextToSpeech.SUCCESS) {
                tts?.language = Locale("es")
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                ttsListo = true
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CANAL, "SubVoz", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = notificacion("Esperando subtítulos…")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notif)
        }

        val codigo = intent?.getIntExtra("code", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val datos = leerDatos(intent)
        if (codigo != Activity.RESULT_OK || datos == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        liberarCaptura()
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val p = mgr.getMediaProjection(codigo, datos)
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                handler.post {
                    if (projection === p) stopSelf()
                }
            }
        }, handler)

        corriendo = true
        val dm = metricas()
        configurarPantalla(dm.widthPixels, dm.heightPixels, dm.densityDpi)
        handler.postDelayed(tick, 800)
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun leerDatos(i: Intent?): Intent? {
        return if (Build.VERSION.SDK_INT >= 33) {
            i?.getParcelableExtra("data", Intent::class.java)
        } else {
            i?.getParcelableExtra<Intent>("data")
        }
    }

    @Suppress("DEPRECATION")
    private fun metricas(): DisplayMetrics {
        val dm = DisplayMetrics()
        val dmgr = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        dmgr.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(dm)
        return dm
    }

    private fun configurarPantalla(ancho: Int, alto: Int, dpi: Int) {
        imageReader?.close()
        val lector = ImageReader.newInstance(ancho, alto, PixelFormat.RGBA_8888, 2)
        imageReader = lector
        val vd = virtualDisplay
        if (vd == null) {
            virtualDisplay = projection?.createVirtualDisplay(
                "subvoz", ancho, alto, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                lector.surface, null, handler
            )
        } else {
            vd.resize(ancho, alto, dpi)
            vd.surface = lector.surface
        }
        anchoActual = ancho
        altoActual = alto
    }

    private fun capturar() {
        val dm = metricas()
        if (dm.widthPixels != anchoActual || dm.heightPixels != altoActual) {
            configurarPantalla(dm.widthPixels, dm.heightPixels, dm.densityDpi)
            return
        }
        if (ocupado) return
        val lector = imageReader ?: return
        val img = lector.acquireLatestImage() ?: return

        var recorte: Bitmap? = null
        try {
            val plano = img.planes[0]
            val ancho = plano.rowStride / plano.pixelStride
            val completo = Bitmap.createBitmap(ancho, altoActual, Bitmap.Config.ARGB_8888)
            completo.copyPixelsFromBuffer(plano.buffer)
            val desde = prefs.getInt("top", 72).coerceIn(0, 95)
            val hasta = maxOf(prefs.getInt("bottom", 96), desde + 4).coerceAtMost(100)
            val y0 = altoActual * desde / 100
            val y1 = altoActual * hasta / 100
            recorte = Bitmap.createBitmap(completo, 0, y0, anchoActual, maxOf(y1 - y0, 8))
            completo.recycle()
        } finally {
            img.close()
        }

        val rec = recorte ?: return
        ocupado = true
        reconocedor.process(InputImage.fromBitmap(rec, 0))
            .addOnSuccessListener { resultado ->
                ocupado = false
                procesar(resultado.text)
            }
            .addOnFailureListener {
                ocupado = false
            }
    }

    private fun procesar(crudo: String) {
        val t = crudo.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
        if (t.length < 3) {
            candidato = ""
            veces = 0
            hablado = ""
            return
        }
        if (parecido(t, candidato)) {
            veces++
        } else {
            candidato = t
            veces = 1
        }
        if (veces >= 2 && !parecido(candidato, hablado)) {
            hablado = candidato
            hablar(candidato)
        }
    }

    private fun parecido(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        val x = a.lowercase().take(200)
        val y = b.lowercase().take(200)
        var previa = IntArray(y.length + 1) { it }
        var actual = IntArray(y.length + 1)
        for (i in 1..x.length) {
            actual[0] = i
            for (j in 1..y.length) {
                val costo = if (x[i - 1] == y[j - 1]) 0 else 1
                actual[j] = minOf(previa[j] + 1, actual[j - 1] + 1, previa[j - 1] + costo)
            }
            val temp = previa
            previa = actual
            actual = temp
        }
        return previa[y.length] <= maxOf(x.length, y.length) * 0.25
    }

    private fun hablar(texto: String) {
        val t = tts ?: return
        if (!ttsListo) return
        aplicarVoz(t, prefs)
        t.speak(texto, TextToSpeech.QUEUE_FLUSH, null, "linea")
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(1, notificacion(texto))
    }

    private fun notificacion(texto: String): Notification {
        val abrir = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val parar = PendingIntent.getService(
            this, 1,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val accion = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Detener", parar
        ).build()
        return Notification.Builder(this, CANAL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("SubVoz está leyendo la pantalla")
            .setContentText(texto)
            .setContentIntent(abrir)
            .addAction(accion)
            .setOngoing(true)
            .build()
    }

    private fun liberarCaptura() {
        handler.removeCallbacks(tick)
        corriendo = false
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        val vieja = projection
        projection = null
        vieja?.stop()
    }

    override fun onDestroy() {
        liberarCaptura()
        tts?.stop()
        tts?.shutdown()
        reconocedor.close()
        super.onDestroy()
    }
}
