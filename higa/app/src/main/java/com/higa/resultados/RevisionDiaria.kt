package com.higa.resultados

import android.app.ActivityOptions
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Revisión diaria de la hoja "Resultados pendientes": de lunes a viernes a las 6:00
 * una alarma abre la app, que consulta los DNI pendientes, baja los que tienen todas
 * sus órdenes terminadas (FIN) y le avisa a la hoja cuáles se completaron.
 *
 * La hoja se conecta con un Apps Script (carpeta apps-script del repositorio):
 * la app guarda el enlace de ese script y la clave que le da al vincularse.
 */
object RevisionDiaria {

    const val EXTRA = "revision_diaria"
    const val HORA = 6
    const val MINUTO = 0

    private const val PREFERENCIAS = "revision_diaria"
    private const val CODIGO_ALARMA = 3001
    private const val CODIGO_PRUEBA = 3002
    private const val CODIGO_ABRIR = 3003
    private const val CANAL_ALARMA = "revision_alarma"
    const val AVISO_ALARMA = 5

    /** Un DNI pendiente de la hoja y desde qué fecha buscarlo. */
    data class Pendiente(val dni: String, val desde: String)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFERENCIAS, Context.MODE_PRIVATE)

    fun enlace(context: Context): String = prefs(context).getString("enlace", "").orEmpty()
    fun activa(context: Context): Boolean = prefs(context).getBoolean("activa", false)
    private fun clave(context: Context): String = prefs(context).getString("clave", "").orEmpty()

    /** Hay enlace del Apps Script y clave: se puede mandar el mail sin abrir el correo. */
    fun vinculada(context: Context): Boolean = enlace(context).isNotEmpty() && clave(context).isNotEmpty()

    fun desactivar(context: Context) {
        prefs(context).edit().putBoolean("activa", false).apply()
        cancelar(context)
    }

    /**
     * Saca el enlace del Apps Script de lo que se pegó (aunque venga con texto alrededor o con ?…).
     * Acepta cuentas comunes (script.google.com/macros/s/…/exec) y de institución
     * (script.google.com/a/macros/dominio/s/…/exec). Devuelve null si no hay uno /exec.
     */
    fun limpiarEnlace(pegado: String): String? {
        Regex("""https://script\.google\.com/(?:a/macros/[^/\s]+/|macros/)s/[\w-]+/exec""").find(pegado)?.let { return it.value }
        // También sirve el "ID de implementación" solo (empieza con AKfy…).
        if (!pegado.contains("/dev")) Regex("""\bAKfy[\w-]{20,}""").find(pegado)?.let { return "https://script.google.com/macros/s/${it.value}/exec" }
        return null
    }

    // ---------------------------------------------------------------------
    //  Alarma: lunes a viernes a las 6:00
    // ---------------------------------------------------------------------

    /** Próximo día hábil (lunes a viernes) a las 6:00, contando desde [desde]. */
    fun proximaVez(desde: Calendar = Calendar.getInstance()): Calendar {
        val c = (desde.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, HORA)
            set(Calendar.MINUTE, MINUTO)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (!c.after(desde)) c.add(Calendar.DAY_OF_MONTH, 1)
        while (c.get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY || c.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY) {
            c.add(Calendar.DAY_OF_MONTH, 1)
        }
        return c
    }

    fun textoProximaVez(): String {
        val dias = arrayOf("", "domingo", "lunes", "martes", "miércoles", "jueves", "viernes", "sábado")
        val c = proximaVez()
        return dias[c.get(Calendar.DAY_OF_WEEK)] + " " + SimpleDateFormat("dd/MM 'a las' HH:mm", Locale.US).format(c.time)
    }

    /** Abre la app en modo revisión (también con el celular bloqueado). */
    private fun intentoDeApertura(context: Context, codigo: Int = CODIGO_ABRIR): PendingIntent {
        val abrir = Intent(context, MainActivity::class.java).apply {
            putExtra(EXTRA, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val opciones = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ActivityOptions.makeBasic()
                .setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                .toBundle()
        } else {
            null
        }
        return PendingIntent.getActivity(
            context, codigo, abrir, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT, opciones
        )
    }

    /**
     * Lo que hace la alarma: avisa a [AlSonar], que abre la app. Así funciona igual que un
     * despertador aunque la app lleve horas en segundo plano y el celular esté bloqueado.
     */
    private fun intentoDeAlarma(context: Context, codigo: Int): PendingIntent = PendingIntent.getBroadcast(
        context, codigo, Intent(context, AlSonar::class.java).putExtra("prueba", codigo == CODIGO_PRUEBA),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /**
     * Suena la alarma: abre la app con una notificación de pantalla completa (como un despertador:
     * Android la muestra aunque el celular esté bloqueado) y además intenta abrirla directo.
     * Deja programada la próxima, por si la app no llegara a abrirse.
     */
    class AlSonar : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            prefs(context).edit().putLong("ultima_alarma", System.currentTimeMillis()).apply()
            if (!intent.getBooleanExtra("prueba", false)) programar(context, desdeManiana = true)
            if (!activa(context)) return
            avisoDePantallaCompleta(context)
            try {
                context.startActivity(Intent(context, MainActivity::class.java).apply {
                    putExtra(EXTRA, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                })
            } catch (_: Exception) {
                // Si Android no deja abrirla directo, la abre la notificación de pantalla completa.
            }
        }
    }

    private fun avisoDePantallaCompleta(context: Context) {
        val gestor = context.getSystemService(NotificationManager::class.java) ?: return
        gestor.createNotificationChannel(
            NotificationChannel(CANAL_ALARMA, "Revisión diaria (abre la app)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Abre la app a las 6 para revisar la hoja de pendientes"
                setSound(null, null)
            }
        )
        val abrir = intentoDeApertura(context)
        val aviso = Notification.Builder(context, CANAL_ALARMA)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("Revisión diaria HIGA")
            .setContentText("Revisando la hoja de pendientes… Tocá si no se abrió la app.")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(abrir, true)
            .setContentIntent(abrir)
            .setAutoCancel(true)
            .setTimeoutAfter(30 * 60_000L)
            .build()
        try {
            gestor.notify(AVISO_ALARMA, aviso)
        } catch (_: SecurityException) {
            // Sin permiso de notificaciones: queda solo el intento de abrirla directo.
        }
    }

    /** La app se abrió para la revisión: anota la hora y saca la notificación de la alarma. */
    fun seAbrio(context: Context) {
        prefs(context).edit().putLong("ultima_apertura", System.currentTimeMillis()).apply()
        context.getSystemService(NotificationManager::class.java)?.cancel(AVISO_ALARMA)
    }

    /** "Última alarma: jue 18/12 06:00 · la app se abrió ✔" (para ver si anduvo). */
    fun textoUltimaVez(context: Context): String {
        val alarma = prefs(context).getLong("ultima_alarma", 0)
        if (alarma == 0L) return ""
        val apertura = prefs(context).getLong("ultima_apertura", 0)
        val formato = SimpleDateFormat("EEE dd/MM HH:mm", Locale("es", "AR"))
        val abrio = apertura >= alarma && apertura - alarma < 30 * 60_000L
        return "Última alarma: ${formato.format(Date(alarma))} · " +
            (if (abrio) "la app se abrió ✔" else "la app NO se abrió ⚠ (revisá los permisos de abajo)")
    }

    /** ¿Android deja mostrar la app en pantalla completa con el celular bloqueado? (Android 14 o más). */
    fun puedePantallaCompleta(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true

    /** ¿El ahorro de batería deja tranquila a la app? */
    fun sinAhorroDeBateria(context: Context): Boolean =
        context.getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    /** ¿Android deja programar alarmas a horario exacto? (en Android 12 puede pedir permiso). */
    fun puedeProgramar(context: Context): Boolean {
        val alarmas = context.getSystemService(AlarmManager::class.java) ?: return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmas.canScheduleExactAlarms()
    }

    /** Programa la próxima revisión (si está activa). Se llama al abrir la app, al reiniciar el celular y tras cada revisión. */
    fun programar(context: Context, desdeManiana: Boolean = false) {
        if (!activa(context) || !puedeProgramar(context)) return
        val alarmas = context.getSystemService(AlarmManager::class.java) ?: return
        // Recién sonó la de hoy: la próxima es desde dentro de un rato (no la misma).
        val desde = Calendar.getInstance().apply { if (desdeManiana) add(Calendar.MINUTE, 5) }
        val cuando = proximaVez(desde).timeInMillis
        alarmas.cancel(intentoDeApertura(context, CODIGO_ALARMA)) // la de versiones anteriores
        alarmas.setAlarmClock(AlarmManager.AlarmClockInfo(cuando, intentoDeApertura(context)), intentoDeAlarma(context, CODIGO_ALARMA))
    }

    /** Para probar: una revisión dentro de [minutos] minutos (no cambia la de las 6). */
    fun programarPrueba(context: Context, minutos: Int) {
        val alarmas = context.getSystemService(AlarmManager::class.java) ?: return
        val cuando = System.currentTimeMillis() + minutos * 60_000L
        alarmas.setAlarmClock(AlarmManager.AlarmClockInfo(cuando, intentoDeApertura(context)), intentoDeAlarma(context, CODIGO_PRUEBA))
    }

    private fun cancelar(context: Context) {
        val alarmas = context.getSystemService(AlarmManager::class.java) ?: return
        alarmas.cancel(intentoDeAlarma(context, CODIGO_ALARMA))
        // La alarma de versiones anteriores (abría la app directo).
        alarmas.cancel(intentoDeApertura(context, CODIGO_ALARMA))
    }

    /** Al reiniciar el celular o actualizar la app, las alarmas se borran: se vuelven a programar. */
    class AlArrancar : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                programar(context)
            }
        }
    }

    // ---------------------------------------------------------------------
    //  Conexión con la hoja (Apps Script)
    // ---------------------------------------------------------------------

    /** Se vincula con la hoja y, si sale bien, guarda enlace y clave y activa la revisión. */
    fun vincular(context: Context, enlace: String, alTerminar: (String?) -> Unit) = enSegundoPlano(alTerminar) {
        val anterior = if (enlace.trim() == enlace(context)) clave(context) else ""
        val r = pedir(enlace.trim() + "?accion=vincular" + if (anterior.isNotEmpty()) "&k=" + codificar(anterior) else "", null)
        if (!r.optBoolean("ok")) return@enSegundoPlano r.optString("error", "No se pudo conectar con la hoja.")
        prefs(context).edit()
            .putString("enlace", enlace.trim())
            .putString("clave", r.optString("clave"))
            .putBoolean("activa", true)
            .apply()
        programar(context)
        null
    }

    /** La lista de DNI pendientes de la hoja. Si un DNI está repetido, se busca desde la fecha más vieja. */
    fun pedirPendientes(context: Context, alTerminar: (List<Pendiente>?, String?) -> Unit) {
        Thread {
            try {
                val r = pedir(enlace(context) + "?accion=pendientes&k=" + codificar(clave(context)), null)
                if (!r.optBoolean("ok")) {
                    alTerminar(null, r.optString("error", "La hoja no respondió."))
                    return@Thread
                }
                val lista = r.optJSONArray("pendientes") ?: JSONArray()
                val formato = SimpleDateFormat("dd/MM/yyyy", Locale.US).apply { isLenient = false }
                val porDni = linkedMapOf<String, String>()
                for (i in 0 until lista.length()) {
                    val o = lista.getJSONObject(i)
                    val dni = o.optString("dni").filter(Char::isDigit)
                    if (dni.length !in 7..8) continue
                    val fecha = o.optString("fecha").trim()
                    val nueva = try { formato.parse(fecha) } catch (_: Exception) { null }
                    val actual = porDni[dni]?.let { try { formato.parse(it) } catch (_: Exception) { null } }
                    if (dni !in porDni || (nueva != null && (actual == null || nueva.before(actual)))) {
                        porDni[dni] = if (nueva != null) formato.format(nueva) else ""
                    }
                }
                alTerminar(porDni.map { (dni, desde) -> Pendiente(dni, desde) }, null)
            } catch (e: Exception) {
                alTerminar(null, "Sin conexión con la hoja (${e.message}).")
            }
        }.start()
    }

    /**
     * Le avisa a la hoja qué DNI se completaron (pasan a "Completos") y le manda la planilla
     * para que la guarde en Drive y la envíe por mail.
     */
    fun enviarResultado(
        context: Context,
        completos: List<Pair<String, String>>,
        nombreArchivo: String,
        archivoBase64: String?,
        mail: String,
        asunto: String,
        texto: String,
        alTerminar: (JSONObject) -> Unit
    ) {
        Thread {
            val cuerpo = JSONObject()
                    .put("k", clave(context))
                    .put("completos", JSONArray().apply {
                        completos.forEach { (dni, paciente) -> put(JSONObject().put("dni", dni).put("paciente", paciente)) }
                    })
                    .put("archivo", if (archivoBase64 != null) JSONObject().put("nombre", nombreArchivo).put("base64", archivoBase64) else JSONObject.NULL)
                    .put("mail", mail)
                    .put("asunto", asunto)
                    .put("texto", texto)
            val respuesta = mandar(context, cuerpo)
            // Sin internet: queda guardado y sale solo cuando vuelva la conexión.
            if (respuesta.optBoolean("sinConexion")) {
                EnvioPendiente.guardar(context, cuerpo, asunto)
                respuesta.put("enEspera", true)
            }
            alTerminar(respuesta)
        }.start()
    }

    /** Manda a la hoja un pedido ya armado (también lo usan los reintentos sin conexión). */
    fun mandar(context: Context, cuerpo: JSONObject): JSONObject = try {
        pedir(enlace(context), cuerpo.put("k", clave(context)).toString())
    } catch (e: java.io.IOException) {
        JSONObject().put("ok", false).put("sinConexion", true).put("error", "Sin conexión a internet (${e.message}).")
    } catch (e: Exception) {
        JSONObject().put("ok", false).put("error", "Sin conexión con la hoja (${e.message}).")
    }

    fun hoy(): String = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date())

    private fun codificar(texto: String) = URLEncoder.encode(texto, "UTF-8")

    /**
     * Pedido a Google Apps Script. Google contesta con una redirección a otra dirección
     * donde está la respuesta: se sigue a mano (con GET, como hace el navegador).
     */
    private fun pedir(direccion: String, cuerpoJson: String?): JSONObject {
        var url = URL(direccion)
        var cuerpo = cuerpoJson
        repeat(5) {
            val conexion = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 90_000
                instanceFollowRedirects = false
                if (cuerpo != null) {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    outputStream.use { it.write(cuerpo!!.toByteArray(Charsets.UTF_8)) }
                }
            }
            val codigo = conexion.responseCode
            if (codigo in 300..399) {
                val destino = conexion.getHeaderField("Location") ?: error("redirección sin destino")
                conexion.disconnect()
                url = URL(url, destino)
                cuerpo = null // después de la redirección, se pide la respuesta con GET
                return@repeat
            }
            val texto = (if (codigo in 200..299) conexion.inputStream else conexion.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            conexion.disconnect()
            return try {
                JSONObject(texto)
            } catch (_: Exception) {
                JSONObject().put("ok", false).put("error", explicarPaginaDeGoogle(texto, url.host.orEmpty()))
            }
        }
        error("demasiadas redirecciones")
    }

    /** Google contestó con una página en vez de la respuesta del script: dice qué pasó, con lo que dice la página. */
    private fun explicarPaginaDeGoogle(html: String, servidor: String): String {
        val titulo = Regex("""<title>(.*?)</title>""", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1).orEmpty()
        val visible = html
            .replace(Regex("""<(script|style)[^>]*>.*?</\1>""", RegexOption.DOT_MATCHES_ALL), " ")
            .let { android.text.Html.fromHtml(it, android.text.Html.FROM_HTML_MODE_LEGACY).toString() }
            .replace(Regex("""\s+"""), " ").trim()
        val dice = (if (visible.isNotEmpty()) visible else titulo).take(160)
        val consejo = when {
            servidor.contains("accounts.google") || dice.contains("Iniciar sesión", true) || dice.contains("Sign in", true) ->
                "Google pide iniciar sesión: en Implementar → Administrar implementaciones → ✏, \"Ejecutar como\" tiene que ser \"Yo\" y el acceso \"Cualquier usuario\"."
            dice.contains("doGet") ->
                "La implementación no tiene el código nuevo: en Apps Script guardá (💾) y después Implementar → Administrar implementaciones → ✏ → Versión: Nueva versión → Implementar."
            else ->
                "Revisá que esté guardado el código y que la implementación sea \"Aplicación web\", ejecutar como \"Yo\", acceso \"Cualquier usuario\"."
        }
        return "Google no devolvió la respuesta del script. $consejo" + if (dice.isNotEmpty()) " Google dice: «$dice»" else ""
    }

    private fun enSegundoPlano(alTerminar: (String?) -> Unit, tarea: () -> String?) {
        Thread {
            val error = try { tarea() } catch (e: Exception) { "Sin conexión con la hoja (${e.message})." }
            alTerminar(error)
        }.start()
    }
}
