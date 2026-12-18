package com.subvoz.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private var tts: TextToSpeech? = null
    private val pedirCaptura = 100
    private val pedirNotif = 101

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("subvoz", Context.MODE_PRIVATE)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), pedirNotif)
        }

        val pad = (16 * resources.displayMetrics.density).toInt()
        val raiz = LinearLayout(this)
        raiz.orientation = LinearLayout.VERTICAL
        raiz.setPadding(pad, pad, pad, pad * 2)
        val scroll = ScrollView(this)
        scroll.addView(raiz)
        setContentView(scroll)

        val titulo = TextView(this)
        titulo.text = "SubVoz"
        titulo.textSize = 28f
        titulo.setTypeface(null, Typeface.BOLD)
        raiz.addView(titulo)

        val ayuda = TextView(this)
        ayuda.text = "Lee en voz alta los subtítulos que aparecen en la pantalla. " +
            "Ajusta la zona donde salen los subtítulos, toca Iniciar y, cuando Android pregunte, " +
            "elige pantalla completa. Después abre tu juego o video."
        ayuda.setPadding(0, pad / 2, 0, pad / 2)
        raiz.addView(ayuda)

        agregarControl(raiz, "Zona de subtítulos, desde (% de la altura)", 95, "top", 72) { "$it%" }
        agregarControl(raiz, "Zona de subtítulos, hasta (% de la altura)", 100, "bottom", 96) { "$it%" }
        agregarControl(raiz, "Velocidad de la voz", 15, "rate", 5) {
            String.format(Locale.US, "%.1f", 0.5 + it * 0.1)
        }

        val etiquetaVoz = TextView(this)
        etiquetaVoz.text = "Tipo de voz"
        etiquetaVoz.setPadding(0, 32, 0, 0)
        raiz.addView(etiquetaVoz)

        val selector = Spinner(this)
        selector.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Voz normal", "Voz femenina (más aguda)", "Voz masculina (más grave)")
        )
        selector.setSelection(prefs.getInt("voz", 0))
        selector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                prefs.edit().putInt("voz", pos).apply()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        raiz.addView(selector)

        val probar = Button(this)
        probar.text = "Probar voz"
        probar.setOnClickListener { probarVoz() }
        raiz.addView(probar)

        val iniciar = Button(this)
        iniciar.text = "Iniciar lectura de pantalla"
        iniciar.setOnClickListener { iniciarCaptura() }
        raiz.addView(iniciar)

        val detener = Button(this)
        detener.text = "Detener"
        detener.setOnClickListener { detenerCaptura() }
        raiz.addView(detener)
    }

    private fun agregarControl(
        raiz: LinearLayout,
        titulo: String,
        max: Int,
        clave: String,
        defecto: Int,
        formato: (Int) -> String
    ) {
        val etiqueta = TextView(this)
        val barra = SeekBar(this)
        barra.max = max
        val valor = prefs.getInt(clave, defecto)
        barra.progress = valor
        etiqueta.text = titulo + ": " + formato(valor)
        etiqueta.setPadding(0, 32, 0, 0)
        barra.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, deUsuario: Boolean) {
                prefs.edit().putInt(clave, p).apply()
                etiqueta.text = titulo + ": " + formato(p)
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        raiz.addView(etiqueta)
        raiz.addView(barra)
    }

    private fun hablarPrueba() {
        val t = tts
        if (t != null) {
            aplicarVoz(t, prefs)
            t.speak("Hola, así sonará la lectura de los subtítulos.", TextToSpeech.QUEUE_FLUSH, null, "prueba")
        }
    }

    private fun probarVoz() {
        if (tts == null) {
            tts = TextToSpeech(this) { estado ->
                if (estado == TextToSpeech.SUCCESS) {
                    tts?.language = Locale("es")
                    hablarPrueba()
                }
            }
        } else {
            hablarPrueba()
        }
    }

    private fun iniciarCaptura() {
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mgr.createScreenCaptureIntent(), pedirCaptura)
    }

    private fun detenerCaptura() {
        stopService(Intent(this, CaptureService::class.java))
        Toast.makeText(this, "Lectura detenida.", Toast.LENGTH_SHORT).show()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == pedirCaptura) {
            if (resultCode == RESULT_OK && data != null) {
                val i = Intent(this, CaptureService::class.java)
                i.putExtra("code", resultCode)
                i.putExtra("data", data)
                startForegroundService(i)
                Toast.makeText(this, "Listo. Abre tu juego o video.", Toast.LENGTH_LONG).show()
                moveTaskToBack(true)
            } else {
                Toast.makeText(this, "No se dio permiso para capturar la pantalla.", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}
