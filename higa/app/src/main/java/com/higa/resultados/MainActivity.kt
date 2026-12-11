package com.higa.resultados

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private var pdfWeb: WebView? = null
    private lateinit var pdfContainer: FrameLayout
    private lateinit var closePdfButton: Button
    private lateinit var pdfListContainer: View
    private lateinit var dni: EditText
    private lateinit var from: EditText
    private lateinit var to: EditText
    private lateinit var status: TextView
    private lateinit var progreso: ProgressBar
    private lateinit var nextButton: Button
    private lateinit var pdfTable: TableLayout
    private lateinit var preferencias: SharedPreferences

    private var listaDni: List<String> = emptyList()
    private var indiceActual = 0

    /** Último DNI consultado: se usa para registrar a quién pertenece cada PDF. */
    private var dniEnConsulta = ""

    /** Descarga en espera mientras se pide el permiso de almacenamiento (Android 6 a 9). */
    private var descargaPendiente: (() -> Unit)? = null

    private val url =
        "http://higamdp.ddns.net:8070/intranet/higa/index.php?action=laboratorio&subaction=consulta-resultados"

    private val formatoFecha = Regex("""\d{2}/\d{2}/\d{4}""")

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        web = findViewById(R.id.webView)
        pdfContainer = findViewById(R.id.pdfContainer)
        closePdfButton = findViewById(R.id.closePdfButton)
        pdfListContainer = findViewById(R.id.pdfListContainer)
        dni = findViewById(R.id.dniInput)
        from = findViewById(R.id.fromDate)
        to = findViewById(R.id.toDate)
        status = findViewById(R.id.status)
        progreso = findViewById(R.id.progressBar)
        nextButton = findViewById(R.id.nextButton)
        pdfTable = findViewById(R.id.pdfTable)
        preferencias = getSharedPreferences("pdf_descargados", MODE_PRIVATE)

        pdfContainer.visibility = View.GONE
        closePdfButton.visibility = View.GONE
        progreso.visibility = View.GONE

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.javaScriptCanOpenWindowsAutomatically = true
        web.settings.setSupportMultipleWindows(true)

        CookieManager.getInstance().setAcceptCookie(true)

        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                status.text = if (listaDni.isNotEmpty() && indiceActual < listaDni.size) {
                    "Resultados de $dniEnConsulta (${indiceActual + 1}/${listaDni.size})"
                } else {
                    "Página HIGA cargada"
                }
            }
        }

        val descargaPdf = DownloadListener { descargaUrl, userAgent, contentDisposition, mimeType, _ ->
            pedirPermisoYDescargar {
                descargar(descargaUrl, userAgent, contentDisposition, mimeType)
            }
        }

        web.setDownloadListener(descargaPdf)

        web.webChromeClient = object : WebChromeClient() {

            @SuppressLint("SetJavaScriptEnabled")
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val mensaje = resultMsg ?: return false
                val transporte = mensaje.obj as? WebView.WebViewTransport ?: return false

                // Si había un documento abierto, se libera antes de abrir otro.
                pdfWeb?.destroy()

                val nuevoPdfWeb = WebView(this@MainActivity)
                nuevoPdfWeb.settings.javaScriptEnabled = true
                nuevoPdfWeb.settings.domStorageEnabled = true
                nuevoPdfWeb.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, pageUrl: String?) {
                        status.text = "Documento abierto"
                    }
                }
                nuevoPdfWeb.webChromeClient = object : WebChromeClient() {
                    override fun onCloseWindow(window: WebView?) {
                        cerrarDocumento()
                    }
                }
                nuevoPdfWeb.setDownloadListener(descargaPdf)

                pdfContainer.removeAllViews()
                pdfContainer.addView(
                    nuevoPdfWeb,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                pdfWeb = nuevoPdfWeb

                pdfListContainer.visibility = View.GONE
                web.visibility = View.GONE
                pdfContainer.visibility = View.VISIBLE
                closePdfButton.visibility = View.VISIBLE

                transporte.webView = nuevoPdfWeb
                mensaje.sendToTarget()
                return true
            }
        }

        closePdfButton.setOnClickListener { cerrarDocumento() }

        findViewById<Button>(R.id.searchButton).setOnClickListener { iniciarConsultas() }

        nextButton.setOnClickListener { siguienteDni() }

        findViewById<Button>(R.id.pdfListButton).setOnClickListener {
            cerrarDocumento()
            actualizarTablaPdf()
            web.visibility = View.GONE
            pdfListContainer.visibility = View.VISIBLE
        }

        findViewById<Button>(R.id.closePdfListButton).setOnClickListener {
            pdfListContainer.visibility = View.GONE
            web.visibility = View.VISIBLE
        }

        // Botón "atrás" del celular: primero cierra el documento o la lista,
        // después vuelve atrás en la página, y recién al final sale de la app.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    pdfContainer.visibility == View.VISIBLE -> cerrarDocumento()
                    pdfListContainer.visibility == View.VISIBLE -> {
                        pdfListContainer.visibility = View.GONE
                        web.visibility = View.VISIBLE
                    }
                    web.canGoBack() -> web.goBack()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        if (savedInstanceState == null) {
            web.loadUrl(url)
        } else {
            web.restoreState(savedInstanceState)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        pdfWeb?.destroy()
        pdfWeb = null
        web.destroy()
        super.onDestroy()
    }

    private fun cerrarDocumento() {
        pdfWeb?.stopLoading()
        pdfWeb?.destroy()
        pdfWeb = null

        pdfContainer.removeAllViews()
        pdfContainer.visibility = View.GONE
        closePdfButton.visibility = View.GONE
        if (pdfListContainer.visibility != View.VISIBLE) {
            web.visibility = View.VISIBLE
        }
    }

    // ---------- Descargas ----------

    private fun pedirPermisoYDescargar(accion: () -> Unit) {
        // En Android 6 a 9 guardar en "Descargas" requiere permiso de almacenamiento.
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.M..Build.VERSION_CODES.P &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            descargaPendiente = accion
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), PEDIDO_PERMISO)
        } else {
            accion()
        }
    }

    @Deprecated("Se usa por compatibilidad con Android 6 a 9")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PEDIDO_PERMISO) return

        val accion = descargaPendiente
        descargaPendiente = null

        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            accion?.invoke()
        } else {
            aviso("Sin permiso de almacenamiento no se puede guardar el PDF.")
        }
    }

    private fun descargar(
        descargaUrl: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        if (!URLUtil.isHttpUrl(descargaUrl) && !URLUtil.isHttpsUrl(descargaUrl)) {
            aviso("Este documento no se puede descargar directamente. Abrilo y usá la opción de compartir o imprimir.")
            return
        }

        try {
            val tipo = if (mimeType.isNullOrBlank() || mimeType == "application/octet-stream") {
                "application/pdf"
            } else {
                mimeType
            }

            var nombre = URLUtil.guessFileName(descargaUrl, contentDisposition, tipo)
            if (tipo == "application/pdf" && !nombre.endsWith(".pdf", ignoreCase = true)) {
                nombre = nombre.substringBeforeLast('.') + ".pdf"
            }
            // Antepone el DNI para que los archivos de distintos pacientes no se pisen ni confundan.
            if (dniEnConsulta.isNotEmpty() && !nombre.startsWith(dniEnConsulta)) {
                nombre = "${dniEnConsulta}_$nombre"
            }

            val solicitud = DownloadManager.Request(Uri.parse(descargaUrl))

            val cookies = CookieManager.getInstance().getCookie(descargaUrl)
            if (!cookies.isNullOrEmpty()) {
                solicitud.addRequestHeader("Cookie", cookies)
            }
            if (!userAgent.isNullOrEmpty()) {
                solicitud.addRequestHeader("User-Agent", userAgent)
            }

            solicitud.setMimeType(tipo)
            solicitud.setTitle(nombre)
            solicitud.setDescription("Descargando resultado de laboratorio")
            solicitud.setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            solicitud.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, nombre)

            val gestor = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            val downloadId = gestor.enqueue(solicitud)
            guardarPdfRegistro(downloadId, nombre)

            aviso("Descarga iniciada. Revisá Descargas.")
        } catch (e: Exception) {
            aviso("No se pudo iniciar la descarga: ${e.message}")
        }
    }

    private fun guardarPdfRegistro(downloadId: Long, nombre: String) {
        val registros = leerRegistros()
        val registro = JSONObject()

        registro.put("id", downloadId)
        registro.put("dni", dniEnConsulta)
        registro.put("nombre", nombre)
        registro.put(
            "fecha",
            SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        )

        registros.put(registro)
        preferencias.edit().putString("lista", registros.toString()).apply()

        runOnUiThread { actualizarTablaPdf() }
    }

    private fun leerRegistros(): JSONArray =
        try {
            JSONArray(preferencias.getString("lista", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }

    private fun actualizarTablaPdf() {
        pdfTable.removeAllViews()

        val encabezado = TableRow(this)
        listOf("DNI", "Fecha", "Archivo", "Acción").forEach {
            val celda = TextView(this)
            celda.text = it
            celda.setPadding(8, 12, 8, 12)
            celda.gravity = Gravity.CENTER
            celda.textSize = 14f
            encabezado.addView(celda)
        }
        pdfTable.addView(encabezado)

        val registros = leerRegistros()

        for (i in registros.length() - 1 downTo 0) { // Las descargas más nuevas arriba.
            val registro = registros.optJSONObject(i) ?: continue
            val id = registro.optLong("id", -1L)
            if (id < 0) continue
            val fila = TableRow(this)

            fun agregarTexto(valor: String) {
                val texto = TextView(this)
                texto.text = valor
                texto.setPadding(8, 12, 8, 12)
                texto.gravity = Gravity.CENTER
                texto.textSize = 12f
                fila.addView(texto)
            }

            agregarTexto(registro.optString("dni"))
            agregarTexto(registro.optString("fecha"))
            agregarTexto(registro.optString("nombre"))

            val acciones = LinearLayout(this)
            acciones.orientation = LinearLayout.VERTICAL

            val abrir = Button(this)
            abrir.text = "Abrir"
            abrir.setOnClickListener { abrirPdf(id) }

            val eliminar = Button(this)
            eliminar.text = "Eliminar"
            eliminar.setOnClickListener { eliminarPdf(id) }

            acciones.addView(abrir)
            acciones.addView(eliminar)
            fila.addView(acciones)
            pdfTable.addView(fila)
        }

        if (registros.length() == 0) {
            val fila = TableRow(this)
            val texto = TextView(this)
            texto.text = "Todavía no hay PDF registrados."
            texto.setPadding(12, 20, 12, 20)
            fila.addView(texto)
            pdfTable.addView(fila)
        }
    }

    private fun abrirPdf(id: Long) {
        val gestor = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
        val uri = try {
            gestor.getUriForDownloadedFile(id)
        } catch (e: Exception) {
            null
        }

        if (uri == null) {
            aviso("El PDF todavía no está disponible (sigue descargando o falló la descarga).")
            return
        }

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            aviso("No hay ninguna app para ver PDF. Instalá un lector de PDF.")
        } catch (e: Exception) {
            aviso("No se pudo abrir el PDF.")
        }
    }

    private fun eliminarPdf(id: Long) {
        val gestor = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
        try {
            gestor.remove(id)
        } catch (e: Exception) {
            // Si el archivo ya no existe, igual se quita de la lista.
        }

        val registros = leerRegistros()
        val nuevos = JSONArray()
        for (j in 0 until registros.length()) {
            val elemento = registros.optJSONObject(j) ?: continue
            if (elemento.optLong("id", -1L) != id) {
                nuevos.put(elemento)
            }
        }

        preferencias.edit().putString("lista", nuevos.toString()).apply()
        actualizarTablaPdf()
    }

    // ---------- Consultas ----------

    private fun iniciarConsultas() {
        val hoy = Calendar.getInstance()

        // Solo se completan las fechas si quedaron vacías: antes se pisaban siempre
        // y se perdían las fechas que había escrito la persona.
        if (from.text.isBlank()) {
            from.setText(String.format(Locale.US, "01/01/%04d", hoy.get(Calendar.YEAR)))
        }
        if (to.text.isBlank()) {
            to.setText(
                String.format(
                    Locale.US,
                    "%02d/%02d/%04d",
                    hoy.get(Calendar.DAY_OF_MONTH),
                    hoy.get(Calendar.MONTH) + 1,
                    hoy.get(Calendar.YEAR)
                )
            )
        }

        val fechaDesde = from.text.toString().trim()
        val fechaHasta = to.text.toString().trim()
        if (!formatoFecha.matches(fechaDesde) || !formatoFecha.matches(fechaHasta)) {
            status.text = "Revisá las fechas: tienen que ser dd/mm/aaaa"
            return
        }

        listaDni = dni.text.toString()
            .lines()
            // Acepta DNI pegados con puntos o espacios (ej. 30.123.456).
            .map { linea -> linea.filter { it.isDigit() } }
            .filter { it.length in 6..9 }
            .distinct()

        if (listaDni.isEmpty()) {
            status.text = "Ingresá al menos un DNI válido"
            return
        }

        progreso.max = listaDni.size
        progreso.progress = 0
        progreso.visibility = View.VISIBLE

        cerrarDocumento()
        pdfListContainer.visibility = View.GONE
        web.visibility = View.VISIBLE

        indiceActual = 0
        nextButton.isEnabled = false
        consultarActual()
    }

    private fun siguienteDni() {
        indiceActual++

        if (indiceActual >= listaDni.size) {
            status.text = "Consultas terminadas: ${listaDni.size}"
            progreso.progress = listaDni.size
            nextButton.isEnabled = false
            return
        }

        nextButton.isEnabled = false
        consultarActual()
    }

    private fun consultarActual() {
        val documento = listaDni[indiceActual]
        dniEnConsulta = documento
        progreso.progress = indiceActual + 1

        // Los valores se pasan como texto JSON para que una comilla u otro
        // carácter raro no rompa el JavaScript.
        val jsDocumento = JSONObject.quote(documento)
        val jsDesde = JSONObject.quote(from.text.toString().trim())
        val jsHasta = JSONObject.quote(to.text.toString().trim())

        status.text = "Consultando $documento (${indiceActual + 1}/${listaDni.size})"

        val javascript = """
            (function() {

                function setValue(element, value) {
                    if (!element) return;
                    var setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value');
                    if (setter && setter.set) {
                        setter.set.call(element, value);
                    } else {
                        element.value = value;
                    }
                    element.dispatchEvent(new Event('input', {bubbles: true}));
                    element.dispatchEvent(new Event('change', {bubbles: true}));
                }

                function texto(x) {
                    return (x.name || '') + ' ' + (x.id || '') + ' ' + (x.placeholder || '');
                }

                var documentSelect = [].slice.call(document.querySelectorAll('select'))
                    .find(function(select) {
                        return /D\.?N\.?I/i.test(select.innerText || '');
                    });

                if (documentSelect) {
                    var option = [].slice.call(documentSelect.options).find(function(o) {
                        return /D\.?N\.?I/i.test(o.text);
                    });
                    if (option) {
                        documentSelect.value = option.value;
                        documentSelect.dispatchEvent(new Event('change', {bubbles: true}));
                    }
                }

                var inputs = [].slice.call(document.querySelectorAll('input'))
                    .filter(function(x) {
                        var tipo = (x.type || '').toLowerCase();
                        return x.offsetParent !== null &&
                            ['button', 'submit', 'reset', 'checkbox', 'radio', 'hidden', 'image', 'file'].indexOf(tipo) < 0;
                    });

                var dateInputs = inputs.filter(function(x) {
                    return /date|fecha|desde|hasta/i.test(texto(x)) || (x.type || '') === 'date';
                });

                var documentInput = inputs.find(function(x) {
                    return /dni|document|documento|nro/i.test(texto(x)) && dateInputs.indexOf(x) < 0;
                });

                if (!documentInput) {
                    documentInput = inputs.find(function(x) { return dateInputs.indexOf(x) < 0; });
                }

                if (!documentInput) return 'sin-campo-dni';

                setValue(documentInput, $jsDocumento);

                function fechaPara(campo, valor) {
                    // Los campos type="date" esperan aaaa-mm-dd.
                    if ((campo.type || '') === 'date') {
                        var p = valor.split('/');
                        return p.length === 3 ? p[2] + '-' + p[1] + '-' + p[0] : valor;
                    }
                    return valor;
                }

                if (dateInputs[0] && $jsDesde) setValue(dateInputs[0], fechaPara(dateInputs[0], $jsDesde));
                if (dateInputs[1] && $jsHasta) setValue(dateInputs[1], fechaPara(dateInputs[1], $jsHasta));

                setTimeout(function() {
                    var buscar = [].slice.call(document.querySelectorAll('button, input[type=submit], input[type=button], a'))
                        .find(function(x) {
                            return /buscar|consultar/i.test((x.innerText || x.value || '').trim());
                        });
                    if (buscar) buscar.click();
                }, 700);

                return 'ok';
            })();
        """.trimIndent()

        web.evaluateJavascript(javascript) { resultado ->
            runOnUiThread {
                nextButton.isEnabled = true
                if (resultado?.contains("sin-campo-dni") == true) {
                    status.text = "No encontré el campo de DNI. ¿Está abierta la pantalla de consulta y la sesión iniciada?"
                }
            }
        }
    }

    private fun aviso(texto: String) {
        Toast.makeText(this, texto, Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val PEDIDO_PERMISO = 1001
    }
}
