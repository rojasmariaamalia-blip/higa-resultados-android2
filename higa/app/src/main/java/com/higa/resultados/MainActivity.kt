package com.higa.resultados

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Patterns
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * App "HIGA Resultados".
 *
 * Flujo:
 *  1. Se pegan los DNI y se toca INICIAR CONSULTAS.
 *  2. Para cada DNI la app busca en la intranet del HIGA, abre cada orden,
 *     toca PDF, lee el informe y lo borra.
 *  3. Los resultados se juntan en la planilla Descargas/resultados_higa_<fecha_hora>.xlsx.
 *  4. Al terminar se abre el correo con la planilla adjunta.
 *  5. Al cerrar (y al abrir) la app se borran los PDF y los datos de la sesión. Las planillas quedan
 *     en Descargas y se borran solas a los 30 días.
 *
 * El archivo está ordenado en secciones:
 *  - Pantalla y botones
 *  - Acceso HIGA (usuario y contraseña)
 *  - Consulta automática
 *  - Descarga y lectura de informes
 *  - Resultados (planilla Excel), ver y mandar por mail
 *  - Limpieza
 */
class MainActivity : ComponentActivity() {

    companion object {
        private const val URL_BUSQUEDA =
            "http://higamdp.ddns.net:8070/intranet/higa/index.php?action=laboratorio&subaction=consulta-resultados"

        // La limpieza al abrir se hace una sola vez por ejecución de la app.
        private var limpiezaInicialHecha = false
    }

    // Pantalla
    private lateinit var web: WebView
    private lateinit var ventanaInforme: FrameLayout
    private lateinit var botonVolver: Button
    private lateinit var campoDni: EditText
    private lateinit var campoDesde: EditText
    private lateinit var campoHasta: EditText
    private lateinit var estado: TextView
    private lateinit var botonSiguiente: Button
    private var webInforme: WebView? = null

    // Datos guardados
    private lateinit var credenciales: CredentialVault
    private val datos by lazy { getSharedPreferences("sesion", MODE_PRIVATE) }
    private val configuracion by lazy { getSharedPreferences("configuracion", MODE_PRIVATE) }

    // Consulta en curso
    private var listaDni: List<String> = emptyList()
    private var indiceActual = 0
    private var loginCompletado = false
    private var ultimoCsv: Uri? = null

    // Informes que se están descargando o leyendo. El mail se abre recién cuando queda vacío.
    private val informesPendientes = mutableSetOf<Long>()

    // Informes leídos en la consulta actual (para el aviso de planilla completa).
    private var informesLeidos = 0

    // Planilla de esta tanda (cada tanda tiene la suya, con fecha y hora en el nombre).
    private var nombrePlanilla = ArchivoResultados.nombreNuevo()

    /** Control por DNI: cuántas órdenes derivadas (CEMA o centro de salud) tenía y cuántos informes se leyeron. */
    private class ControlDni {
        var ordenes = -1        // -1: no se llegó a ver la lista
        var leidos = 0
        var nota = ""
        var masPaginas = false
        var paciente = ""
        var pendiente = false   // revisión diaria: tiene órdenes que todavía no están en FIN
        var sinTerminar = false // consulta a mano: alguna orden derivada todavía no está en FIN, VALIDADO o LIBERADO
    }
    private val control = linkedMapOf<String, ControlDni>()
    private fun controlDe(dni: String) = control.getOrPut(dni) { ControlDni() }

    private val principal = Handler(Looper.getMainLooper())

    // Revisión diaria (la abre la alarma de lunes a viernes a las 6)
    private var modoRevision = false
    private var errorRevision: String? = null
    private val desdePorDni = mutableMapOf<String, String>()

    // =====================================================================
    //  PANTALLA Y BOTONES
    // =====================================================================

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PDFBoxResourceLoader.init(applicationContext)
        setContentView(R.layout.activity_main)

        web = findViewById(R.id.webView)
        ventanaInforme = findViewById(R.id.pdfContainer)
        botonVolver = findViewById(R.id.closePdfButton)
        campoDni = findViewById(R.id.dniInput)
        campoDesde = findViewById(R.id.fromDate)
        campoHasta = findViewById(R.id.toDate)
        estado = findViewById(R.id.status)
        botonSiguiente = findViewById(R.id.nextButton)
        credenciales = CredentialVault(this)

        if (!limpiezaInicialHecha) {
            limpiarTodo()
            limpiezaInicialHecha = true
        }

        // Las fechas se escriben solo con números: las barras se ponen solas (dd/mm/aaaa).
        ponerBarrasAutomaticas(campoDesde)
        ponerBarrasAutomaticas(campoHasta)
        completarFechasPorDefecto(soloVacias = false)

        findViewById<Button>(R.id.accessHigaButton).setOnClickListener { mostrarDialogoAcceso() }
        findViewById<Button>(R.id.revisionButton).setOnClickListener { mostrarDialogoRevision() }
        findViewById<Button>(R.id.searchButton).setOnClickListener { iniciarConsultas() }
        botonSiguiente.setOnClickListener { siguienteDni() }
        botonVolver.setOnClickListener { cerrarVentanaInforme() }

        findViewById<Button>(R.id.mailButton).apply {
            setOnClickListener { enviarPorMail() }
            setOnLongClickListener { pedirMailDestino { }; true }
        }
        findViewById<Button>(R.id.viewResultsButton).apply {
            setOnClickListener { verResultados() }
            // Mantener apretado: guarda el texto de los informes leídos (para revisar la lectura).
            setOnLongClickListener { guardarTextosDeInformes(); true }
        }

        configurarWeb()
        web.loadUrl(URL_BUSQUEDA)

        // Botón "atrás": cierra el informe abierto. Para salir pide confirmación,
        // así no se corta una consulta sin querer.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (ventanaInforme.visibility == View.VISIBLE) cerrarVentanaInforme() else confirmarSalida()
            }
        })

        // Si quedó algún mail esperando conexión, lo intenta de nuevo.
        EnvioPendiente.programar(this)

        // Deja programada la próxima revisión diaria (si está activa).
        RevisionDiaria.programar(this)
        if (intent?.getBooleanExtra(RevisionDiaria.EXTRA, false) == true) {
            intent.removeExtra(RevisionDiaria.EXTRA)
            RevisionDiaria.seAbrio(this)
            iniciarRevisionDiaria()
        }
    }

    /** La alarma abre la app que ya estaba abierta: llega acá. */
    override fun onNewIntent(nuevo: Intent) {
        super.onNewIntent(nuevo)
        if (nuevo.getBooleanExtra(RevisionDiaria.EXTRA, false)) {
            RevisionDiaria.seAbrio(this)
            iniciarRevisionDiaria()
        }
    }

    private fun confirmarSalida() {
        AlertDialog.Builder(this)
            .setTitle("¿Salir de HIGA Resultados?")
            .setMessage("La planilla queda guardada en Descargas (se borra sola a los ${ArchivoResultados.DIAS_GUARDADA} días).")
            .setPositiveButton("Salir") { _, _ -> finish() }
            .setNegativeButton("Quedarme", null)
            .show()
    }

    override fun onDestroy() {
        if (isFinishing) limpiarTodo()
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configurarWeb() {
        CookieManager.getInstance().setAcceptCookie(true)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
        }

        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                if (paso == Paso.NADA && !volviendoABusqueda) estado.text = "Página HIGA cargada"
                completarLogin(pageUrl)
                alTerminarCarga(pageUrl)
            }
        }

        web.setDownloadListener(descargarInforme)

        // El botón PDF del informe abre una ventana nueva: se muestra adentro de la app.
        web.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?
            ): Boolean {
                val transporte = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                abrirVentanaInforme().also { transporte.webView = it }
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) = cerrarVentanaInforme()
        }
    }

    /** Fechas por defecto: desde hace dos meses hasta hoy. */
    private fun completarFechasPorDefecto(soloVacias: Boolean) {
        val formato = SimpleDateFormat("dd/MM/yyyy", Locale.US)
        val hoy = Calendar.getInstance()
        val haceDosMeses = (hoy.clone() as Calendar).apply { add(Calendar.MONTH, -2) }
        if (!soloVacias || campoDesde.text.isBlank()) campoDesde.setText(formato.format(haceDosMeses.time))
        if (!soloVacias || campoHasta.text.isBlank()) campoHasta.setText(formato.format(hoy.time))
    }

    /** Mientras se escribe, deja solo números y pone las barras: 1012 → 10/12, 101226 → 10/12/26. */
    private fun ponerBarrasAutomaticas(campo: EditText) {
        campo.addTextChangedListener(object : TextWatcher {
            private var acomodando = false

            override fun afterTextChanged(texto: Editable?) {
                if (acomodando || texto == null) return
                val numeros = texto.filter { it.isDigit() }.take(8).toString()
                val conBarras = buildString {
                    numeros.forEachIndexed { i, c ->
                        if (i == 2 || i == 4) append('/')
                        append(c)
                    }
                }
                if (conBarras != texto.toString()) {
                    acomodando = true
                    texto.replace(0, texto.length, conBarras)
                    acomodando = false
                }
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
    }

    /**
     * Pasa la fecha escrita a dd/mm/aaaa (la que pide el HIGA).
     * Acepta dd/mm/aa (año 26 → 2026) o dd/mm/aaaa. Devuelve null si está incompleta o no existe.
     */
    private fun fechaCompleta(escrita: String): String? {
        val numeros = escrita.filter { it.isDigit() }
        val (dia, mes, anio) = when (numeros.length) {
            6 -> Triple(numeros.substring(0, 2), numeros.substring(2, 4), "20" + numeros.substring(4, 6))
            8 -> Triple(numeros.substring(0, 2), numeros.substring(2, 4), numeros.substring(4, 8))
            else -> return null
        }
        val formato = SimpleDateFormat("dd/MM/yyyy", Locale.US).apply { isLenient = false }
        val texto = "$dia/$mes/$anio"
        return try {
            formato.parse(texto)
            texto
        } catch (_: Exception) {
            null
        }
    }

    /** Mientras consulta, la pantalla no se apaga (si se apaga, Android puede frenar la consulta). */
    private fun mantenerPantallaPrendida(prendida: Boolean) {
        if (prendida) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun aviso(texto: String) = Toast.makeText(this, texto, Toast.LENGTH_LONG).show()

    // =====================================================================
    //  ACCESO HIGA (usuario y contraseña, guardados cifrados en el celular)
    // =====================================================================

    private fun mostrarDialogoAcceso() {
        val guardadas = credenciales.load()
        val recordar = CheckBox(this).apply {
            text = "Recordar usuario y contraseña"
            isChecked = guardadas != null
        }
        val usuario = EditText(this).apply {
            hint = "Usuario"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(guardadas?.first.orEmpty())
        }
        val clave = EditText(this).apply {
            hint = "Contraseña"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(guardadas?.second.orEmpty())
        }
        val contenido = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val margen = (24 * resources.displayMetrics.density).toInt()
            setPadding(margen, 0, margen, 0)
            addView(recordar)
            addView(usuario)
            addView(clave)
        }

        val dialogo = AlertDialog.Builder(this)
            .setTitle("Acceso HIGA")
            .setView(contenido)
            .setPositiveButton("Guardar", null)
            .setNeutralButton("Borrar", null)
            .setNegativeButton("Cerrar", null)
            .create()

        dialogo.setOnShowListener {
            dialogo.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!recordar.isChecked) {
                    credenciales.clear()
                    estado.text = "Credenciales eliminadas."
                    dialogo.dismiss()
                    return@setOnClickListener
                }
                val nombre = usuario.text.toString()
                val contrasena = clave.text.toString()
                if (nombre.isBlank() || contrasena.isEmpty()) {
                    estado.text = "Completá usuario y contraseña antes de guardar."
                    return@setOnClickListener
                }
                try {
                    credenciales.save(nombre, contrasena)
                    estado.text = "Credenciales guardadas cifradas."
                    loginCompletado = false
                    completarLogin(web.url)
                    dialogo.dismiss()
                } catch (_: Exception) {
                    estado.text = "No se pudieron cifrar las credenciales."
                }
            }
            dialogo.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                credenciales.clear()
                recordar.isChecked = false
                usuario.text.clear()
                clave.text.clear()
                loginCompletado = false
                estado.text = "Credenciales eliminadas."
            }
        }
        dialogo.show()
    }

    /** Si estamos en la página de login de la intranet, completa usuario y contraseña. */
    private fun completarLogin(pageUrl: String?) {
        val uri = pageUrl?.let { Uri.parse(it) }
        val esLogin = uri != null &&
            uri.host.equals("higamdp.ddns.net", ignoreCase = true) &&
            uri.port == 8070 &&
            uri.path == "/intranet/higa/login.php"

        if (!esLogin) {
            loginCompletado = false
            if (reanudarTrasLogin) {
                // Volvió a entrar: retoma desde el DNI en el que iba.
                reanudarTrasLogin = false
                loginsSeguidos = 0
                estado.text = "Sesión renovada. Sigo con el DNI ${indiceActual + 1} de ${listaDni.size}…"
                val t = turno
                principal.postDelayed({ if (t == turno) consultarDniActual() }, 1500)
            }
            return
        }

        // La sesión venció en medio de una consulta: vuelve a entrar sola y sigue.
        if (consultaActiva) {
            reingresarAutomaticamente()
            return
        }
        if (loginCompletado) return

        val (usuario, clave) = credenciales.load() ?: return
        web.evaluateJavascript(ScriptsWeb.completarLogin(usuario, clave)) { resultado ->
            if (resultado?.contains("CAMPOS_COMPLETADOS") == true) {
                loginCompletado = true
                estado.text = "Usuario y contraseña preparados."
            }
        }
    }

    /**
     * Completa usuario y contraseña y toca "Ingresar". Hasta 2 intentos seguidos:
     * si vuelve a aparecer el login (por ejemplo, contraseña cambiada), se frena y avisa.
     */
    private fun reingresarAutomaticamente() {
        if (reingresoEnCurso) return
        // Frena los pasos pendientes de la consulta mientras vuelve a entrar.
        turno++
        temporizador.removeCallbacksAndMessages(null)
        paso = Paso.NADA
        volviendoABusqueda = false
        cerrarVentanaInforme()

        if (loginsSeguidos >= 2) {
            fallo("No pude volver a entrar a la intranet: revisá usuario y contraseña en Acceso HIGA e ingresá a mano.", sesion = true)
            return
        }
        val guardadas = credenciales.load()
        if (guardadas == null) {
            fallo("Se venció la sesión del HIGA y no hay usuario guardado en Acceso HIGA: ingresá a mano.", sesion = true)
            return
        }

        loginsSeguidos++
        reanudarTrasLogin = true
        reingresoEnCurso = true
        estado.text = "Se venció la sesión del HIGA: vuelvo a entrar…"
        if (!modoRevision) aviso("Se venció la sesión del HIGA. Vuelvo a entrar sola y sigo con la consulta.")
        if (!modoRevision) Avisos.mostrar(
            this, Avisos.SESION, "Se venció la sesión del HIGA",
            "Estoy volviendo a entrar con el usuario guardado. La consulta sigue sola desde el DNI " +
                "${indiceActual + 1} de ${listaDni.size}."
        )
        val (usuario, clave) = guardadas
        web.evaluateJavascript(ScriptsWeb.completarLogin(usuario, clave)) { resultado ->
            if (resultado?.contains("CAMPOS_COMPLETADOS") == true) {
                web.evaluateJavascript(ScriptsWeb.TOCAR_INGRESAR) { reingresoEnCurso = false }
            } else {
                reingresoEnCurso = false
                fallo("Se venció la sesión del HIGA y no encontré el formulario para volver a entrar: ingresá a mano.", sesion = true)
            }
        }
    }

    // =====================================================================
    //  CONSULTA AUTOMÁTICA
    //  La lista de órdenes está en un recuadro (iframe) de otro servidor del
    //  HIGA, y desde la página principal no se puede tocar nada adentro.
    //  Por eso la app abre directamente la dirección de ese recuadro y ahí
    //  toca sola: ícono PDF de cada orden -> botón PDF -> orden siguiente.
    // =====================================================================

    private enum class Paso { NADA, ESPERANDO_LISTA, LISTA, ESPERANDO_INFORME, ESPERANDO_DESCARGA }

    private var paso = Paso.NADA
    private var direccionLista = ""
    private var direccionAntesDeBuscar = ""
    private var ordenActual = 0
    private var totalOrdenes = -1
    private var intentos = 0
    private var toquesPdf = 0
    private var momentoToque = 0L
    private var ultimaDescarga = 0L
    private var volviendoABusqueda = false

    // true desde que arranca la consulta hasta que termina o falla.
    private var consultaActiva = false
    private var reanudarTrasLogin = false
    private var loginsSeguidos = 0
    private var reingresoEnCurso = false // completando el login: ignora avisos repetidos de la misma página

    // Cada DNI nuevo cambia este número: así se ignoran temporizadores del DNI anterior.
    private var turno = 0
    private val temporizador = Handler(Looper.getMainLooper())

    private fun iniciarConsultas() {
        completarFechasPorDefecto(soloVacias = true)

        // Revisa que las fechas estén completas (dd/mm/aa o dd/mm/aaaa).
        val desde = fechaCompleta(campoDesde.text.toString())
        val hasta = fechaCompleta(campoHasta.text.toString())
        if (desde == null || hasta == null) {
            estado.text = "Revisá las fechas: tienen que ser dd/mm/aa o dd/mm/aaaa"
            return
        }
        val formatoFecha = SimpleDateFormat("dd/MM/yyyy", Locale.US)
        if (formatoFecha.parse(desde)!!.after(formatoFecha.parse(hasta))) {
            estado.text = "Revisá las fechas: \"desde\" es posterior a \"hasta\""
            return
        }
        campoDesde.setText(desde)
        campoHasta.setText(hasta)

        listaDni = campoDni.text.toString()
            .split(Regex("[\\r\\n\\t ,;|]+"))
            .map { it.filter(Char::isDigit) }
            .filter { it.length in 7..8 }
            .distinct()

        if (listaDni.isEmpty()) {
            estado.text = "Ingresá al menos un DNI"
            return
        }

        // Muestra los DNI ordenados, uno por línea.
        campoDni.setText(listaDni.joinToString("\n"))
        Avisos.pedirPermisoSiHaceFalta(this)
        if (modoRevision) salirDeModoRevision()
        desdePorDni.clear()
        empezarTanda()
    }

    /** Tanda nueva: planilla nueva, solo con los DNI de esta tanda. */
    private fun empezarTanda() {
        listOf(Avisos.SESION, Avisos.PLANILLA, Avisos.CONSULTA_FRENADA, Avisos.REVISION).forEach { Avisos.quitar(this, it) }
        informesLeidos = 0
        nombrePlanilla = ArchivoResultados.nombreNuevo()
        ultimoCsv = null
        datos.edit().remove("resultados").remove("textos").apply()
        control.clear()
        listaDni.forEach { controlDe(it) }
        indiceActual = 0
        loginsSeguidos = 0
        consultarDniActual()
    }

    private fun siguienteDni() {
        indiceActual++
        if (indiceActual < listaDni.size) {
            consultarDniActual()
            return
        }

        // Terminaron todos los DNI.
        consultaActiva = false
        turno++
        paso = Paso.NADA
        botonSiguiente.isEnabled = false
        estado.text = "Listo: ${listaDni.size} DNI consultados. Preparando el mail…"
        esperarInformesYMandarMail(turno)
    }

    /**
     * Abre el correo recién cuando terminaron de descargarse y leerse todos los informes,
     * así la planilla va completa. Si a los 3 minutos alguno sigue pendiente, la manda igual y avisa.
     */
    private fun esperarInformesYMandarMail(t: Int, segundos: Int = 0) {
        if (t != turno) return // empezó otra consulta
        when {
            informesPendientes.isEmpty() -> {
                // Pausa breve por si la última orden todavía estaba por empezar a bajar.
                if (segundos < 2) {
                    principal.postDelayed({ esperarInformesYMandarMail(t, segundos + 1) }, 1000)
                } else {
                    terminarTanda(faltan = 0)
                }
            }
            segundos < 180 -> {
                estado.text = "Terminando de leer ${informesPendientes.size} informe(s) antes de mandar el mail…"
                principal.postDelayed({ esperarInformesYMandarMail(t, segundos + 1) }, 1000)
            }
            else -> terminarTanda(faltan = informesPendientes.size)
        }
    }

    private fun terminarTanda(faltan: Int) {
        if (modoRevision) {
            terminarRevision(faltan)
            return
        }
        avisarPlanillaCompleta(faltan)
        mantenerPantallaPrendida(false)
        enviarPorMail()
    }

    /** Avisa (en pantalla y con una notificación con sonido) que la planilla ya tiene todo lo consultado. */
    private fun avisarPlanillaCompleta(faltan: Int) {
        val dni = "${listaDni.size} DNI"
        val (detalleControl, revisar) = textoControl()
        val (titulo, resumen) = when {
            informesLeidos == 0 && faltan == 0 && revisar == 0 ->
                "Consulta terminada" to "Se consultaron $dni y no se encontraron órdenes del CEMA ni de centros de salud para descargar."
            faltan == 0 && revisar == 0 ->
                "Planilla completa ✔" to "Ya podés descargarla: $nombrePlanilla está en Descargas con " +
                    "$informesLeidos informe(s) de $dni. Ahora sale el mail."
            else ->
                (if (revisar > 0) "Planilla lista: revisar $revisar DNI" else "Planilla lista, con faltantes") to "$nombrePlanilla está en Descargas con $informesLeidos " +
                    "informe(s) de $dni." +
                    (if (faltan > 0) " $faltan informe(s) no terminaron de bajar." else "") +
                    " Los DNI marcados con ⚠ hay que revisarlos en la intranet."
        }
        // En la pantalla, solo los DNI para revisar (la lista completa va en el mail y en la notificación).
        val paraRevisar = detalleControl.lines().filter { it.startsWith("⚠") }
        estado.text = buildString {
            append("$titulo: $resumen")
            paraRevisar.take(5).forEach { append("\n").append(it) }
            if (paraRevisar.size > 5) append("\n… y ${paraRevisar.size - 5} más (ver el mail)")
        }
        aviso(resumen)
        Avisos.mostrar(this, Avisos.PLANILLA, titulo, "$resumen\n\n$detalleControl", error = faltan > 0 || revisar > 0)
    }

    private fun consultarDniActual() {
        consultaActiva = true
        mantenerPantallaPrendida(true)
        turno++
        paso = Paso.NADA
        temporizador.removeCallbacksAndMessages(null)
        botonSiguiente.isEnabled = true // por si hay que seguir a mano
        estado.text = "Consultando DNI ${indiceActual + 1} de ${listaDni.size}"

        // Si estamos en la lista del laboratorio, primero vuelve a la búsqueda.
        if (web.url?.contains("consulta-resultados") != true) {
            volviendoABusqueda = true
            web.visibility = View.VISIBLE
            web.loadUrl(URL_BUSQUEDA)
            return
        }
        buscarDniActual()
    }

    private fun buscarDniActual() {
        val dni = listaDni[indiceActual]
        val script = if (modoRevision) {
            // Revisión diaria: desde la fecha que dice la hoja para ese DNI, hasta hoy.
            ScriptsWeb.buscarDni(documento = dni, desde = desdePorDni[dni].orEmpty(), hasta = RevisionDiaria.hoy())
        } else {
            ScriptsWeb.buscarDni(
                documento = dni,
                desde = fechaCompleta(campoDesde.text.toString()).orEmpty(),
                hasta = fechaCompleta(campoHasta.text.toString()).orEmpty()
            )
        }
        // Guarda la dirección de la lista antes de buscar, para notar cuando cambia.
        leerDireccionLista { antes ->
            direccionAntesDeBuscar = antes
            web.evaluateJavascript(script) {
                cambiarPaso(Paso.ESPERANDO_LISTA)
                programarPaso(2500)
            }
        }
    }

    private fun alTerminarCarga(pageUrl: String?) {
        val direccion = pageUrl ?: return

        if (volviendoABusqueda && direccion.contains("consulta-resultados")) {
            volviendoABusqueda = false
            val t = turno
            principal.postDelayed({ if (t == turno) buscarDniActual() }, 1500)
            return
        }

        if (paso == Paso.LISTA && direccion.contains("consultaresultadoexterno", ignoreCase = true)) {
            intentos = 0
            programarPaso(1500)
        }
    }

    /** true mientras la consulta automática está recorriendo órdenes de un DNI. */
    private fun consultaEnCurso() = paso != Paso.NADA || volviendoABusqueda

    private fun cambiarPaso(nuevo: Paso) {
        paso = nuevo
        intentos = 0
    }

    private fun programarPaso(ms: Long) {
        val t = turno
        temporizador.removeCallbacksAndMessages(null)
        temporizador.postDelayed({ if (t == turno) pasoSiguiente() }, ms)
    }

    private fun pasoSiguiente() {
        intentos++
        when (paso) {
            Paso.NADA -> Unit
            Paso.ESPERANDO_LISTA -> esperarLista()
            Paso.LISTA -> tocarOrden()
            Paso.ESPERANDO_INFORME -> tocarPdf()
            Paso.ESPERANDO_DESCARGA -> confirmarDescarga()
        }
    }

    /** 1. Espera a que aparezca la lista de órdenes del paciente y la abre. */
    private fun esperarLista() = leerDireccionLista { direccion ->
        val esLista = direccion.contains("consultaresultadoexterno", ignoreCase = true)
        val esNueva = direccion != direccionAntesDeBuscar || intentos >= 4

        when {
            esLista && esNueva -> {
                direccionLista = direccion
                ordenActual = 0
                totalOrdenes = -1
                cambiarPaso(Paso.LISTA)
                web.loadUrl(direccionLista)
                programarPaso(8000) // por si la página no avisa que terminó de cargar
            }
            intentos < 12 -> programarPaso(1500)
            else -> fallo("No apareció la lista de análisis.")
        }
    }

    /** 2. Toca el ícono PDF de la orden que sigue. */
    private fun tocarOrden() = web.evaluateJavascript(ScriptsWeb.tocarOrden(ordenActual, soloCompletos = modoRevision)) { r ->
        val respuesta = respuestaJs(r)
        when (respuesta.optString("estado")) {
            "CLIC" -> {
                totalOrdenes = respuesta.optInt("total", 1)
                anotarOrdenes(totalOrdenes, respuesta)
                estado.text = "DNI ${indiceActual + 1} de ${listaDni.size}: " +
                    "abriendo orden ${ordenActual + 1} de $totalOrdenes (CEMA / centro de salud)"
                momentoToque = System.currentTimeMillis()
                toquesPdf = 0
                cambiarPaso(Paso.ESPERANDO_INFORME)
                programarPaso(2500)
            }
            "FIN" -> {
                anotarOrdenes(respuesta.optInt("total", totalOrdenes), respuesta)
                terminarDni()
            }
            // Revisión diaria: alguna orden derivada todavía no está en FIN. No se baja nada;
            // el DNI sigue en la hoja y se vuelve a revisar mañana.
            "PENDIENTE" -> {
                val derivadas = respuesta.optInt("derivadas")
                val terminadas = respuesta.optInt("terminadas")
                val nota = if (respuesta.optBoolean("masPaginas") && terminadas >= derivadas) "la lista tiene más páginas"
                    else "en proceso: $terminadas de $derivadas orden(es) terminada(s)"
                anotarOrdenes(derivadas, respuesta, nota)
                listaDni.getOrNull(indiceActual)?.let { controlDe(it).pendiente = true }
                terminarDni(nota)
            }
            // Tiene órdenes, pero ninguna derivada desde el CEMA o un centro de salud: no se descarga nada.
            "SIN_CEMA" -> {
                anotarOrdenes(0, respuesta, "sin órdenes del CEMA ni de centro de salud")
                terminarDni("sin órdenes del CEMA ni de centro de salud")
            }
            "SIN_ORDENES" ->
                if (intentos >= 4) {
                    anotarOrdenes(0, respuesta, "sin análisis en esas fechas")
                    terminarDni("sin análisis en esas fechas")
                } else {
                    programarPaso(1500)
                }
            else ->
                if (intentos < 10) programarPaso(1500) else fallo("No encontré las órdenes en la lista.")
        }
    }

    private fun anotarOrdenes(total: Int, respuesta: JSONObject, nota: String = "") {
        val dni = listaDni.getOrNull(indiceActual) ?: return
        controlDe(dni).apply {
            ordenes = total
            if (nota.isNotEmpty()) this.nota = nota
            if (respuesta.optBoolean("masPaginas")) masPaginas = true
            if (respuesta.has("terminadas") && respuesta.optInt("terminadas") < total) sinTerminar = true
        }
    }

    /**
     * El control de la tanda, un renglón por DNI, y cuántos hay para revisar.
     * ✔ leyó todas las órdenes derivadas · ⚠ falta alguna, la lista tenía más páginas o se frenó.
     */
    private fun textoControl(): Pair<String, Int> {
        var revisar = 0
        val renglones = control.map { (dni, c) ->
            val problemas = mutableListOf<String>()
            val detalle = when {
                c.ordenes < 0 -> {
                    problemas.add("no se llegó a ver la lista de órdenes")
                    if (c.leidos > 0) "${c.leidos} leída(s)" else ""
                }
                c.pendiente -> c.nota
                c.ordenes == 0 && c.leidos == 0 -> c.nota.ifEmpty { "sin órdenes del CEMA ni de centro de salud" }
                c.leidos >= c.ordenes -> "${c.ordenes} orden(es) derivada(s), ${c.leidos} leída(s)"
                else -> {
                    problemas.add("faltan ${c.ordenes - c.leidos}")
                    "${c.leidos} de ${c.ordenes} orden(es) derivada(s) leídas"
                }
            }
            if (c.masPaginas) problemas.add("la lista tenía más páginas: revisar las otras")
            val enProceso = if (c.sinTerminar && !c.pendiente) "alguna orden todavía en proceso" else ""
            if (c.nota.startsWith("se frenó")) problemas.add(c.nota)
            if (problemas.isNotEmpty()) revisar++
            val marca = when {
                problemas.isNotEmpty() -> "⚠"
                // En la revisión diaria, ⏳ = sigue en la hoja (en proceso o todavía sin órdenes derivadas).
                c.pendiente || c.sinTerminar || (modoRevision && !completo(c)) -> "⏳"
                else -> "✔"
            }
            listOf(detalle, enProceso, problemas.joinToString(", "))
                .filter { it.isNotEmpty() }
                .joinToString(" · ", prefix = "$marca $dni" + (if (c.paciente.isNotEmpty()) " ${c.paciente}" else "") + ": ")
        }
        return renglones.joinToString("\n") to revisar
    }

    /** Revisión diaria: todas sus órdenes derivadas en FIN, VALIDADO o LIBERADO y todos los informes leídos. */
    private fun completo(c: ControlDni) =
        c.ordenes > 0 && !c.pendiente && !c.sinTerminar && !c.masPaginas && c.leidos >= c.ordenes &&
            !c.nota.startsWith("se frenó")

    /** 3. En "Seleccionar Pruebas a Imprimir", toca el botón PDF. */
    private fun tocarPdf() {
        // Algunos íconos descargan directo, sin pasar por esa ventana.
        if (ultimaDescarga >= momentoToque) {
            informeDescargado()
            return
        }
        web.evaluateJavascript(ScriptsWeb.TOCAR_PDF) { r ->
            when {
                respuestaJs(r).optString("estado") == "CLIC" -> {
                    toquesPdf++
                    momentoToque = System.currentTimeMillis()
                    cambiarPaso(Paso.ESPERANDO_DESCARGA)
                    estado.text = "Descargando informe ${ordenActual + 1} de $totalOrdenes…"
                    programarPaso(2000)
                }
                intentos < 15 -> programarPaso(2000)
                else -> fallo("No apareció el botón PDF del informe.")
            }
        }
    }

    /** 4. Confirma que empezó la descarga; si no, vuelve a tocar PDF (hasta 3 veces). */
    private fun confirmarDescarga() = when {
        ultimaDescarga >= momentoToque -> informeDescargado()
        intentos < 5 -> programarPaso(2000)
        toquesPdf < 3 -> {
            // La página seguía "Procesando": vuelve a tocar PDF.
            cambiarPaso(Paso.ESPERANDO_INFORME)
            momentoToque = System.currentTimeMillis()
            programarPaso(500)
        }
        else -> fallo("Toqué PDF pero no empezó la descarga.")
    }

    private fun informeDescargado() {
        // La descarga ya empezó: se cierra la ventana de esta orden antes de pasar a la siguiente.
        cerrarVentanaInforme()
        ordenActual++
        if (totalOrdenes in 1..ordenActual) {
            terminarDni()
            return
        }
        // Espera a que se lea el informe y vuelve a la lista para la orden siguiente.
        cambiarPaso(Paso.LISTA)
        val t = turno
        temporizador.removeCallbacksAndMessages(null)
        temporizador.postDelayed({
            if (t == turno) {
                web.loadUrl(direccionLista)
                programarPaso(8000)
            }
        }, 4000)
    }

    private fun terminarDni(detalle: String = "") {
        paso = Paso.NADA
        val extra = if (detalle.isNotEmpty()) " ($detalle)" else ""
        estado.text = "DNI ${indiceActual + 1} de ${listaDni.size} listo$extra"
        val t = turno
        temporizador.removeCallbacksAndMessages(null)
        temporizador.postDelayed({ if (t == turno) siguienteDni() }, 3000)
    }

    /** Si algo falla: avisa, deja seguir a mano y guarda un diagnóstico en Descargas. */
    private fun fallo(motivo: String, sesion: Boolean = false) {
        if (modoRevision) {
            falloEnRevision(motivo, sesion)
            return
        }
        consultaActiva = false
        reanudarTrasLogin = false
        loginsSeguidos = 0
        mantenerPantallaPrendida(false)
        paso = Paso.NADA
        temporizador.removeCallbacksAndMessages(null)
        botonSiguiente.isEnabled = true
        estado.text = "$motivo Tocá los botones a mano y después SIGUIENTE DNI."

        listaDni.getOrNull(indiceActual)?.let { controlDe(it).nota = "se frenó: revisar a mano" }

        val dniActual = "DNI ${indiceActual + 1} de ${listaDni.size}"
        if (sesion) {
            Avisos.mostrar(this, Avisos.SESION, "Se venció la sesión del HIGA", "$motivo La consulta quedó frenada en el $dniActual.", error = true)
            AlertDialog.Builder(this)
                .setTitle("Se venció la sesión del HIGA")
                .setMessage("$motivo\n\nLa consulta quedó frenada en el $dniActual. Cuando vuelvas a entrar, " +
                    "buscá ese DNI a mano y después tocá SIGUIENTE DNI.")
                .setPositiveButton("Entendido", null)
                .show()
        } else {
            Avisos.mostrar(this, Avisos.CONSULTA_FRENADA, "La consulta se frenó", "$motivo ($dniActual)", error = true)
        }

        web.evaluateJavascript(ScriptsWeb.DIAGNOSTICO) { r ->
            guardarDiagnostico("Paso fallido: $motivo\nURL: ${web.url}\n" + textoJs(r))
        }
    }

    private fun leerDireccionLista(alTerminar: (String) -> Unit) =
        web.evaluateJavascript(ScriptsWeb.LEER_DIRECCION_LISTA) { alTerminar(textoJs(it)) }

    /** evaluateJavascript devuelve el texto entre comillas: esto lo desarma. */
    private fun textoJs(resultado: String?): String = try {
        org.json.JSONTokener(resultado ?: "null").nextValue() as? String ?: ""
    } catch (_: Exception) {
        ""
    }

    private fun respuestaJs(resultado: String?): JSONObject = try {
        JSONObject(textoJs(resultado))
    } catch (_: Exception) {
        JSONObject()
    }

    // =====================================================================
    //  REVISIÓN DIARIA (lunes a viernes 6:00, con la hoja "Resultados pendientes")
    //  La alarma abre la app; la app pide a la hoja los DNI pendientes, baja solo
    //  los que tienen todas sus órdenes derivadas en FIN y le devuelve a la hoja
    //  cuáles se completaron, con la planilla (la hoja la guarda en Drive y la manda por mail).
    // =====================================================================

    private fun mostrarDialogoRevision() {
        val margen = (24 * resources.displayMetrics.density).toInt()
        val info = TextView(this).apply { setPadding(0, 0, 0, margen / 2) }
        fun mostrarEstado() {
            info.text = if (RevisionDiaria.activa(this)) {
                "Activa ✔ Próxima revisión: ${RevisionDiaria.textoProximaVez()}.\n" +
                    "De lunes a viernes a las 6 la app se abre sola, revisa los DNI de la hoja y manda la planilla por mail." +
                    RevisionDiaria.textoUltimaVez(this).let { if (it.isEmpty()) "" else "\n\n$it" }
            } else {
                "Desactivada. Pegá el enlace del Apps Script de la hoja (termina en /exec) y el mail, y tocá Activar."
            }
        }
        mostrarEstado()
        val enlace = EditText(this).apply {
            hint = "Pegá acá el enlace del Apps Script"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(RevisionDiaria.enlace(this@MainActivity))
        }
        val mail = EditText(this).apply {
            hint = "Mail donde llega la planilla"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(configuracion.getString("mail_destino", ""))
        }
        val permiso = Button(this).apply {
            text = "Permitir que se abra sola"
            visibility = if (Settings.canDrawOverlays(this@MainActivity)) View.GONE else View.VISIBLE
            setOnClickListener {
                aviso("Buscá HIGA Resultados y activá \"Mostrar sobre otras apps\"")
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        val pantallaCompleta = Button(this).apply {
            text = "Permitir que se abra con el celular bloqueado"
            visibility = if (RevisionDiaria.puedePantallaCompleta(this@MainActivity)) View.GONE else View.VISIBLE
            setOnClickListener {
                aviso("Activá \"Notificaciones de pantalla completa\" para HIGA Resultados")
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            }
        }
        val bateria = Button(this).apply {
            text = "Que el ahorro de batería no la frene"
            visibility = if (RevisionDiaria.sinAhorroDeBateria(this@MainActivity)) View.GONE else View.VISIBLE
            setOnClickListener {
                try {
                    @SuppressLint("BatteryLife")
                    val pedir = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                    startActivity(pedir)
                } catch (_: Exception) {
                    aviso("Buscá HIGA Resultados en Batería y elegí \"Sin restricciones\"")
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            }
        }
        val probar = Button(this).apply {
            text = "Probar en 2 minutos"
            setOnClickListener {
                if (!RevisionDiaria.activa(this@MainActivity)) {
                    aviso("Primero tocá Activar")
                } else {
                    RevisionDiaria.programarPrueba(this@MainActivity, 2)
                    aviso("Listo: salí de la app, abrí otra y bloqueá el celular. En 2 minutos la app se abre sola y hace la revisión.")
                }
            }
        }
        val contenido = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margen, margen / 2, margen, 0)
            addView(info)
            addView(enlace)
            addView(mail)
            addView(permiso)
            addView(pantallaCompleta)
            addView(bateria)
            addView(probar)
        }
        val dialogo = AlertDialog.Builder(this)
            .setTitle("Revisión diaria")
            .setView(android.widget.ScrollView(this).apply { addView(contenido) })
            .setPositiveButton("Activar", null)
            .setNeutralButton("Desactivar", null)
            .setNegativeButton("Cerrar", null)
            .create()

        dialogo.setOnShowListener {
            // Cada mensaje se ve arriba del cuadro y también como cartel, por si el teclado tapa el texto.
            fun mensaje(texto: String) {
                info.text = texto
                (contenido.parent as? android.widget.ScrollView)?.smoothScrollTo(0, 0)
                aviso(texto)
            }
            dialogo.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val pegado = enlace.text.toString()
                    val direccion = RevisionDiaria.limpiarEnlace(pegado)
                    val destino = mail.text.toString().trim()
                    if (direccion == null) {
                        val muestra = pegado.trim().take(70)
                        mensaje(
                            when {
                                pegado.isBlank() -> "Falta pegar el enlace del Apps Script (el gris que se ve es solo un ejemplo)."
                                pegado.contains("/dev") -> "Ese es el enlace de prueba (/dev). Copiá la URL de la aplicación web de Implementar → Administrar implementaciones (termina en /exec)."
                                pegado.contains("docs.google.com") -> "Ese es el enlace de la hoja. Hace falta el del Apps Script: en la hoja, Extensiones → Apps Script → Implementar (termina en /exec)."
                                pegado.contains("googleusercontent") -> "Ese enlace es el que aparece después de abrir el script en el navegador. Copiá el de Implementar → Administrar implementaciones → URL de la aplicación web (termina en /exec)."
                                pegado.contains("/projects/") || pegado.contains("/edit") -> "Ese es el enlace del editor del Apps Script. Hace falta el de Implementar → Administrar implementaciones → URL de la aplicación web (termina en /exec)."
                                else -> "No encuentro el enlace del Apps Script (tiene que terminar en /exec). Pegaste: $muestra"
                            }
                        )
                        return@setOnClickListener
                    }
                    enlace.setText(direccion)
                    if (!Patterns.EMAIL_ADDRESS.matcher(destino).matches()) {
                        mensaje("Revisá el mail.")
                        return@setOnClickListener
                    }
                    configuracion.edit().putString("mail_destino", destino).apply()
                    Avisos.pedirPermisoSiHaceFalta(this)
                    if (!RevisionDiaria.puedeProgramar(this) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        mensaje("Permití \"Alarmas y recordatorios\" para HIGA Resultados y volvé a tocar Activar.")
                        try {
                            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                        } catch (_: Exception) {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                        }
                        return@setOnClickListener
                    }
                    mensaje("Conectando con la hoja…")
                    dialogo.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    RevisionDiaria.vincular(this, direccion) { error ->
                        runOnUiThread {
                            dialogo.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                            if (error == null) {
                                mostrarEstado()
                                aviso("Revisión diaria activada ✔")
                            } else {
                                mensaje("No se pudo activar: $error")
                            }
                        }
                    }
                } catch (e: Exception) {
                    mensaje("No se pudo activar: ${e.message}")
                }
            }
            dialogo.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                RevisionDiaria.desactivar(this)
                mostrarEstado()
            }
        }
        dialogo.show()
    }

    /** La abre la alarma: pide los pendientes a la hoja y arranca la consulta sola. */
    private fun iniciarRevisionDiaria() {
        if (!RevisionDiaria.activa(this)) return
        RevisionDiaria.programar(this) // la de mañana (o el lunes)
        if (consultaActiva || modoRevision) {
            if (!modoRevision) {
                Avisos.mostrar(
                    this, Avisos.REVISION, "Revisión diaria salteada",
                    "A las 6 había una consulta en curso, así que hoy no se revisó la hoja.", error = true
                )
            }
            return
        }
        modoRevision = true
        errorRevision = null
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        mantenerPantallaPrendida(true)
        cerrarVentanaInforme()
        estado.text = "Revisión diaria: leyendo la hoja de pendientes…"

        RevisionDiaria.pedirPendientes(this) { lista, error ->
            runOnUiThread {
                if (!modoRevision || consultaActiva) return@runOnUiThread
                when {
                    lista == null -> {
                        Avisos.mostrar(this, Avisos.REVISION, "La revisión diaria no pudo leer la hoja", error.orEmpty(), error = true)
                        estado.text = "Revisión diaria: no pude leer la hoja. $error"
                        salirDeModoRevision()
                    }
                    lista.isEmpty() -> {
                        Avisos.mostrar(this, Avisos.REVISION, "Revisión diaria", "No hay DNI pendientes en la hoja.")
                        estado.text = "Revisión diaria: no hay DNI pendientes en la hoja."
                        salirDeModoRevision()
                    }
                    else -> {
                        // Sin fecha en la hoja: desde hace dos meses.
                        val dosMeses = SimpleDateFormat("dd/MM/yyyy", Locale.US)
                            .format(Calendar.getInstance().apply { add(Calendar.MONTH, -2) }.time)
                        desdePorDni.clear()
                        lista.forEach { desdePorDni[it.dni] = it.desde.ifEmpty { dosMeses } }
                        listaDni = lista.map { it.dni }
                        campoDni.setText(listaDni.joinToString("\n"))
                        estado.text = "Revisión diaria: ${listaDni.size} DNI pendientes en la hoja."
                        empezarTanda()
                    }
                }
            }
        }
    }

    /**
     * Si algo falla en la revisión, no se queda esperando a que alguien toque botones:
     * anota el DNI para revisar a mano y sigue con el próximo. Si se cayó la sesión
     * y no pudo volver a entrar, termina y avisa con lo que tenga.
     */
    private fun falloEnRevision(motivo: String, sesion: Boolean) {
        listaDni.getOrNull(indiceActual)?.let { controlDe(it).nota = "se frenó: revisar a mano" }
        temporizador.removeCallbacksAndMessages(null)
        cerrarVentanaInforme()
        web.evaluateJavascript(ScriptsWeb.DIAGNOSTICO) { r ->
            guardarDiagnostico("Revisión diaria. Paso fallido: $motivo\nURL: ${web.url}\n" + textoJs(r))
        }
        if (!sesion && consultaActiva) {
            terminarDni("se frenó: $motivo")
            return
        }
        errorRevision = motivo
        consultaActiva = false
        reanudarTrasLogin = false
        loginsSeguidos = 0
        paso = Paso.NADA
        turno++
        estado.text = "Revisión diaria frenada: $motivo"
        esperarInformesYMandarMail(turno)
    }

    /** Le manda a la hoja los DNI completos y la planilla; la hoja los pasa a "Completos" y manda el mail. */
    private fun terminarRevision(faltan: Int) {
        val completos = control.filter { completo(it.value) }.map { it.key to it.value.paciente }
        val siguen = control.size - completos.size
        val (detalle, revisar) = textoControl()
        val fecha = RevisionDiaria.hoy()

        val uri = if (informesLeidos > 0) ultimoCsv ?: guardarCsv() else null
        val base64 = uri?.let {
            try {
                contentResolver.openInputStream(it)?.use { entrada -> Base64.encodeToString(entrada.readBytes(), Base64.NO_WRAP) }
            } catch (_: Exception) {
                null
            }
        }
        val asunto = "Revisión diaria HIGA $fecha: ${completos.size} completo(s), $siguen pendiente(s)"
        val texto = buildString {
            append("Revisión automática de la hoja \"Resultados pendientes\" ($fecha): ${control.size} DNI revisados.\n")
            errorRevision?.let { append("\n⚠ La revisión se frenó antes de terminar: $it\n") }
            if (completos.isEmpty()) {
                append("\nHoy no se completó ningún DNI.\n")
            } else {
                append("\nCompletos (pasan a la pestaña \"Completos\" de la hoja):\n")
                completos.forEach { (dni, paciente) -> append("✔ $dni").append(if (paciente.isNotEmpty()) " $paciente" else "").append("\n") }
            }
            if (base64 != null) append("\nPlanilla adjunta: $nombrePlanilla\n")
            if (faltan > 0) append("$faltan informe(s) no terminaron de bajar.\n")
            append("\nControl por DNI:\n$detalle\n")
            append("\n✔ completo · ⏳ sigue pendiente en la hoja · ⚠ revisar a mano en la intranet\n")
        }

        estado.text = "Revisión diaria: enviando a la hoja…"
        val mail = configuracion.getString("mail_destino", "").orEmpty()
        RevisionDiaria.enviarResultado(this, completos, nombrePlanilla, base64, mail, asunto, texto) { r ->
            runOnUiThread {
                val ok = r.optBoolean("ok")
                val (titulo, resumen) = if (r.optBoolean("enEspera")) {
                    "Revisión diaria: falta internet para mandar el mail" to
                        "Ahora no hay conexión a internet. El mail, la planilla y los ${completos.size} DNI completos quedan en espera y salen solos apenas vuelva la conexión."
                } else if (ok) {
                    "Revisión diaria: ${completos.size} completo(s)" to
                        "${r.optInt("movidos")} DNI pasaron a \"Completos\" en la hoja; $siguen siguen pendientes." +
                        (if (r.optBoolean("mail")) " La planilla llegó por mail a $mail." else "") +
                        (if (revisar > 0) " Hay $revisar DNI para revisar a mano (⚠)." else "")
                } else {
                    "La revisión diaria no pudo avisar a la hoja" to
                        "${r.optString("error")} La hoja no se cambió." +
                        (if (uri != null) " La planilla quedó en Descargas: $nombrePlanilla." else "")
                }
                estado.text = "$titulo. $resumen"
                Avisos.mostrar(this, Avisos.REVISION, titulo, "$resumen\n\n$detalle", error = !ok || revisar > 0 || errorRevision != null)
                salirDeModoRevision()
            }
        }
    }

    private fun salirDeModoRevision() {
        modoRevision = false
        errorRevision = null
        consultaActiva = false
        setShowWhenLocked(false)
        setTurnScreenOn(false)
        mantenerPantallaPrendida(false)
    }

    // =====================================================================
    //  VENTANA DEL INFORME (la que abre el botón PDF)
    // =====================================================================

    @SuppressLint("SetJavaScriptEnabled")
    private fun abrirVentanaInforme(): WebView {
        val ventana = WebView(this)
        ventana.settings.javaScriptEnabled = true
        ventana.settings.domStorageEnabled = true
        ventana.setDownloadListener(descargarInforme)

        // Si la ventana muestra otra vez el botón PDF, lo toca (hasta que empiece la descarga).
        val apertura = System.currentTimeMillis()
        var vecesBuscado = 0
        fun tocarPdfEnVentana() {
            if (ultimaDescarga > apertura || webInforme !== ventana || vecesBuscado >= 12) return
            vecesBuscado++
            ventana.evaluateJavascript(ScriptsWeb.TOCAR_PDF) {
                principal.postDelayed({ tocarPdfEnVentana() }, 2500)
            }
        }
        ventana.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                if (vecesBuscado == 0) principal.postDelayed({ tocarPdfEnVentana() }, 1500)
            }
        }

        ventanaInforme.removeAllViews()
        ventanaInforme.addView(
            ventana,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        webInforme = ventana
        web.visibility = View.GONE
        ventanaInforme.visibility = View.VISIBLE
        botonVolver.visibility = View.VISIBLE

        // Por las dudas, se cierra sola a los 45 segundos.
        principal.postDelayed({ if (webInforme === ventana) cerrarVentanaInforme() }, 45000)
        return ventana
    }

    private fun cerrarVentanaInforme() {
        webInforme?.stopLoading()
        webInforme?.destroy()
        webInforme = null
        ventanaInforme.removeAllViews()
        ventanaInforme.visibility = View.GONE
        botonVolver.visibility = View.GONE
        web.visibility = View.VISIBLE
    }

    // =====================================================================
    //  DESCARGA Y LECTURA DE INFORMES
    // =====================================================================

    /** Se usa cuando la página del HIGA inicia la descarga de un informe en PDF. */
    private val descargarInforme = DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
        try {
            val nombre = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val solicitud = DownloadManager.Request(Uri.parse(url)).apply {
                CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                if (!userAgent.isNullOrEmpty()) addRequestHeader("User-Agent", userAgent)
                setMimeType(mimeType ?: "application/pdf")
                setTitle(nombre)
                setDescription("Descargando resultado de laboratorio")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, nombre)
            }

            ultimaDescarga = System.currentTimeMillis()
            val id = gestorDescargas().enqueue(solicitud)

            // Recuerda de qué DNI es este informe.
            val dniDelInforme = listaDni.getOrNull(indiceActual) ?: ""
            datos.edit().putString("dni_$id", dniDelInforme).apply()

            informesPendientes.add(id)
            esperarYLeer(id)
        } catch (e: Exception) {
            aviso("No se pudo iniciar la descarga: ${e.message}")
        }
    }

    private fun gestorDescargas() = getSystemService(DOWNLOAD_SERVICE) as DownloadManager

    /** Revisa cada segundo (hasta 2 minutos) si terminó la descarga, y ahí lee el informe. */
    private fun esperarYLeer(id: Long, intento: Int = 0) {
        val estadoDescarga = gestorDescargas().query(DownloadManager.Query().setFilterById(id))?.use { c ->
            val columna = c.getColumnIndex(DownloadManager.COLUMN_STATUS)
            if (c.moveToFirst() && columna >= 0) c.getInt(columna) else -1
        }

        when {
            estadoDescarga == DownloadManager.STATUS_SUCCESSFUL -> leerInforme(id)
            estadoDescarga == DownloadManager.STATUS_FAILED || intento >= 120 -> {
                val dni = datos.getString("dni_$id", "").orEmpty()
                val motivo = if (estadoDescarga == DownloadManager.STATUS_FAILED) "falló" else "tardó demasiado"
                aviso("La descarga de un informe del DNI $dni $motivo. Revisalo en la intranet.")
                estado.text = "Un informe del DNI $dni no se pudo bajar ($motivo)."
                gestorDescargas().remove(id)
                informesPendientes.remove(id)
            }
            else -> principal.postDelayed({ esperarYLeer(id, intento + 1) }, 1000)
        }
    }

    /** Lee el texto del PDF, guarda sus resultados en la planilla y borra el PDF. */
    private fun leerInforme(id: Long) {
        val uri = gestorDescargas().getUriForDownloadedFile(id)
        if (uri == null) {
            informesPendientes.remove(id)
            return
        }
        val dniDelInforme = datos.getString("dni_$id", "").orEmpty()

        Thread {
            val texto = try {
                contentResolver.openInputStream(uri)?.use { entrada ->
                    PDDocument.load(entrada).use { documento ->
                        // Ordenado por posición: cada renglón del informe queda en una línea,
                        // con sus columnas de izquierda a derecha.
                        PDFTextStripper().apply { setSortByPosition(true) }.getText(documento)
                    }
                }.orEmpty()
            } catch (e: Exception) {
                ""
            }

            runOnUiThread {
                when {
                    texto.isBlank() -> aviso("No se pudo leer el informe del DNI $dniDelInforme.")
                    // El mismo PDF bajado dos veces (la app reintenta tocar PDF): no se suma de nuevo.
                    yaSeLeyo(dniDelInforme, texto) -> Unit
                    else -> {
                        guardarTextoDelInforme(dniDelInforme, texto)
                        val paciente = LectorInforme.leerPaciente(texto)
                        agregarResultados(dniDelInforme, paciente, LectorInforme.leer(texto))
                        if (paciente.isNotEmpty()) controlDe(dniDelInforme).paciente = paciente
                        informesLeidos++
                        controlDe(dniDelInforme).leidos++
                        estado.text = "Informe del DNI $dniDelInforme leído."
                    }
                }
                // El PDF ya no hace falta: se borra para no llenar Descargas.
                gestorDescargas().remove(id)
                informesPendientes.remove(id)
                // Consultando a mano: se cierra la ventana del informe. En la automática
                // la cierra el recorrido, para no cerrar la ventana de la orden siguiente.
                if (!consultaEnCurso()) cerrarVentanaInforme()
            }
        }.start()
    }

    // =====================================================================
    //  RESULTADOS (PLANILLA EXCEL), VER Y MANDAR POR MAIL
    // =====================================================================

    /** Suma las determinaciones de un informe y vuelve a escribir la planilla. */
    private fun agregarResultados(dni: String, paciente: String, nuevas: List<LectorInforme.Determinacion>) {
        val guardadas = JSONArray(datos.getString("resultados", "[]"))
        for (d in nuevas) {
            guardadas.put(
                JSONObject()
                    .put("dni", dni)
                    .put("paciente", paciente)
                    .put("fechaIngreso", d.fechaIngreso)
                    .put("analisis", d.analisis)
                    .put("determinacion", d.determinacion)
                    .put("resultado", d.resultado)
                    .put("unidad", d.unidad)
                    .put("referencia", d.referencia)
                    .put("interpretacion", d.interpretacion)
            )
        }
        datos.edit().putString("resultados", guardadas.toString()).apply()
        guardarCsv()
    }

    /** Escribe en Descargas la planilla de la tanda con todo lo leído hasta ahora. */
    private fun guardarCsv(): Uri? {
        val guardadas = JSONArray(datos.getString("resultados", "[]"))
        if (guardadas.length() == 0) return null

        val filas = (0 until guardadas.length()).map { i ->
            val o = guardadas.getJSONObject(i)
            ArchivoResultados.Fila(
                dni = o.optString("dni"),
                paciente = o.optString("paciente"),
                determinacion = LectorInforme.Determinacion(
                    fechaIngreso = o.optString("fechaIngreso"),
                    analisis = o.optString("analisis"),
                    determinacion = o.optString("determinacion"),
                    resultado = o.optString("resultado"),
                    unidad = o.optString("unidad"),
                    referencia = o.optString("referencia"),
                    interpretacion = o.optString("interpretacion")
                )
            )
        }

        ultimoCsv = ArchivoResultados.guardar(this, filas, nombrePlanilla, listaDni)
        if (ultimoCsv == null) aviso("No se pudo guardar la planilla.")
        return ultimoCsv
    }

    /** Abre la planilla en una app de planillas del celular. */
    private fun verResultados() {
        // Si la app se volvió a abrir, muestra la última planilla guardada en Descargas.
        val uri = ultimoCsv ?: guardarCsv() ?: ArchivoResultados.ultima(this)
        if (uri == null) {
            aviso("Todavía no hay resultados descargados")
            return
        }
        val abrir = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, ArchivoResultados.TIPO)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(abrir, "Ver resultados con…"))
        } catch (_: ActivityNotFoundException) {
            aviso("No hay ninguna app para abrir planillas. Instalá Google Sheets o Excel.")
        }
    }

    /**
     * Manda la planilla por mail. Si la app está vinculada con la hoja (Revisión diaria),
     * el mail sale solo a través del Apps Script, como en la revisión de las 6.
     * Si no está vinculada o falla la conexión, abre el correo listo para tocar Enviar.
     */
    private fun enviarPorMail() {
        val uri = ultimoCsv ?: guardarCsv()
        if (uri == null) {
            aviso("Todavía no hay resultados para enviar")
            return
        }

        val mail = configuracion.getString("mail_destino", "").orEmpty()
        if (mail.isEmpty()) {
            pedirMailDestino { enviarPorMail() }
            return
        }

        if (RevisionDiaria.vinculada(this)) {
            enviarPorMailSolo(uri, mail)
            return
        }
        abrirCorreo(uri, mail)
    }

    /** Envía el mail sin tocar nada, con el Apps Script de la hoja (sale desde la cuenta de Google de la hoja). */
    private fun enviarPorMailSolo(uri: Uri, mail: String) {
        val base64 = try {
            contentResolver.openInputStream(uri)?.use { Base64.encodeToString(it.readBytes(), Base64.NO_WRAP) }
        } catch (_: Exception) {
            null
        }
        if (base64 == null) {
            abrirCorreo(uri, mail)
            return
        }
        val (asunto, cuerpo) = textoMailConsulta()
        // Los DNI con todo terminado y leído también salen de la hoja de pendientes (pasan a "Completos"),
        // igual que en la revisión de las 6. Los que no están en la hoja no cambian nada.
        val completos = control.filter { completo(it.value) }.map { it.key to it.value.paciente }
        estado.text = "Enviando el mail a $mail…"
        RevisionDiaria.enviarResultado(this, completos, nombrePlanilla, base64, mail, asunto, cuerpo) { r ->
            runOnUiThread {
                if (r.optBoolean("enEspera")) {
                    estado.text = "Ahora no hay internet: el mail queda en espera y sale solo apenas vuelva la conexión (te aviso con una notificación). La planilla está en Descargas."
                    aviso("Sin internet: el mail sale solo cuando vuelva la conexión")
                } else if (r.optBoolean("ok") && r.optBoolean("mail")) {
                    val movidos = r.optInt("movidos")
                    val hoja = if (movidos > 0) " · $movidos DNI pasaron a \"Completos\" en la hoja" else ""
                    estado.text = "Mail enviado a $mail ✔ (planilla $nombrePlanilla)$hoja"
                    aviso("Mail enviado a $mail ✔$hoja")
                } else {
                    estado.text = "No pude mandar el mail solo (${r.optString("error")}). Se abre el correo para enviarlo a mano."
                    abrirCorreo(uri, mail)
                }
            }
        }
    }

    /** Asunto y texto del mail de una consulta hecha a mano. */
    private fun textoMailConsulta(): Pair<String, String> {
        val fecha = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date())
        val (detalleControl, revisar) = textoControl()
        val cuerpo = buildString {
            append("Resultados de laboratorio del HIGA ($fecha): ${listaDni.size} DNI consultados.\n")
            append("Planilla adjunta: $nombrePlanilla\n")
            if (control.isNotEmpty()) {
                append("\nControl por DNI")
                append(if (revisar == 0) " (todo leído ✔):\n" else " ($revisar para revisar ⚠):\n")
                append(detalleControl).append("\n")
            }
        }
        return "Resultados HIGA $fecha" to cuerpo
    }

    /** Abre el correo con la planilla adjunta, listo para tocar Enviar. */
    private fun abrirCorreo(uri: Uri, mail: String) {
        val fecha = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date())
        val mensaje = Intent(Intent.ACTION_SEND).apply {
            type = ArchivoResultados.TIPO
            putExtra(Intent.EXTRA_EMAIL, arrayOf(mail))
            putExtra(Intent.EXTRA_SUBJECT, "Resultados HIGA $fecha")
            val (detalleControl, revisar) = textoControl()
            val cuerpo = buildString {
                append("Resultados de laboratorio del HIGA ($fecha): ${listaDni.size} DNI consultados.\n")
                append("Planilla adjunta: $nombrePlanilla\n")
                if (control.isNotEmpty()) {
                    append("\nControl por DNI")
                    append(if (revisar == 0) " (todo leído ✔):\n" else " ($revisar para revisar ⚠):\n")
                    append(detalleControl).append("\n")
                }
            }
            putExtra(Intent.EXTRA_TEXT, cuerpo)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("resultados", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        // Solo apps de correo (Gmail, Outlook…); si no hay, deja elegir.
        val soloCorreo = Intent(mensaje).apply { selector = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")) }
        try {
            startActivity(soloCorreo)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent.createChooser(mensaje, "Enviar resultados"))
        }
    }

    /** Pide el mail de destino y lo recuerda para las próximas veces. */
    private fun pedirMailDestino(alGuardar: (String) -> Unit) {
        val campo = EditText(this).apply {
            hint = "nombre@ejemplo.com"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(configuracion.getString("mail_destino", ""))
        }
        AlertDialog.Builder(this)
            .setTitle("¿A qué mail mando los resultados?")
            .setView(campo)
            .setPositiveButton("Guardar") { _, _ ->
                val mail = campo.text.toString().trim()
                if (Patterns.EMAIL_ADDRESS.matcher(mail).matches()) {
                    configuracion.edit().putString("mail_destino", mail).apply()
                    aviso("Mail guardado: $mail")
                    alGuardar(mail)
                } else {
                    aviso("Ese mail no parece válido")
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------- Texto de los informes (para revisar cómo se leyeron) ----------

    /** true si ese mismo informe (mismo DNI y mismo texto) ya se había leído. */
    private fun yaSeLeyo(dni: String, texto: String): Boolean {
        val textos = JSONArray(datos.getString("textos", "[]"))
        return (0 until textos.length()).any { i ->
            val t = textos.getJSONObject(i)
            t.optString("dni") == dni && t.optString("texto") == texto
        }
    }

    private fun guardarTextoDelInforme(dni: String, texto: String) {
        val textos = JSONArray(datos.getString("textos", "[]"))
        textos.put(JSONObject().put("dni", dni).put("texto", texto))
        datos.edit().putString("textos", textos.toString()).apply()
    }

    /** Guarda en Descargas el texto tal como se leyó de cada informe. Se borra al cerrar la app. */
    private fun guardarTextosDeInformes() {
        val textos = JSONArray(datos.getString("textos", "[]"))
        if (textos.length() == 0) {
            aviso("Todavía no se leyó ningún informe")
            return
        }
        val contenido = buildString {
            for (i in 0 until textos.length()) {
                val t = textos.getJSONObject(i)
                append("===== DNI ${t.optString("dni")} =====\n")
                append(t.optString("texto")).append("\n\n")
            }
        }
        guardarEnDescargas("textos_informes_higa.txt", contenido)
        aviso("Guardado en Descargas/textos_informes_higa.txt (se borra al cerrar la app)")
    }

    // =====================================================================
    //  LIMPIEZA Y DIAGNÓSTICO
    // =====================================================================

    /** Borra lo que creó la app (PDF, diagnósticos, datos de la sesión) y las planillas de más de 30 días. */
    private fun limpiarTodo() {
        // PDF descargados por la app.
        try {
            val ids = mutableListOf<Long>()
            gestorDescargas().query(DownloadManager.Query())?.use { c ->
                val columna = c.getColumnIndex(DownloadManager.COLUMN_ID)
                while (c.moveToNext()) if (columna >= 0) ids.add(c.getLong(columna))
            }
            if (ids.isNotEmpty()) gestorDescargas().remove(*ids.toLongArray())
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // Diagnósticos, textos de informes y PDF unidos de versiones anteriores.
        try {
            contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.DISPLAY_NAME} LIKE ? OR ${MediaStore.Downloads.DISPLAY_NAME} LIKE ? OR " +
                    "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
                arrayOf("diagnostico_higa_%", "resultados_higa_%.pdf", "textos_informes_higa%")
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }

        ArchivoResultados.borrarViejas(this)
        ultimoCsv = null
        datos.edit().clear().apply()
        getSharedPreferences("pdf_descargados", MODE_PRIVATE).edit().clear().apply() // de versiones viejas
    }

    /** Guarda un archivo de texto en Descargas para revisar por qué falló la consulta automática. */
    private fun guardarDiagnostico(contenido: String) =
        guardarEnDescargas("diagnostico_higa_${System.currentTimeMillis()}.txt", contenido)

    /** Guarda (o reemplaza) un archivo de texto en Descargas. */
    private fun guardarEnDescargas(nombre: String, contenido: String) {
        try {
            contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                arrayOf(nombre)
            )
            val valores = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, nombre)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores) ?: return
            contentResolver.openOutputStream(uri)?.use { it.write(contenido.toByteArray(Charsets.UTF_8)) }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
