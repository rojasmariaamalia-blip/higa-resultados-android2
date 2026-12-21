package com.higa.resultados

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Mails que no pudieron salir porque no había internet (por ejemplo, una red que llega a la
 * intranet pero no a Google). Quedan guardados en la app y salen solos apenas hay conexión:
 * Android los reintenta cada 10 minutos mientras haya red, también con la app cerrada,
 * y avisa con una notificación cuando salieron.
 */
object EnvioPendiente {

    private const val TRABAJO = 4001
    private const val DIAS_MAXIMO = 3

    private fun carpeta(context: Context) = File(context.filesDir, "envios_pendientes").apply { mkdirs() }

    fun cuantos(context: Context): Int = carpeta(context).listFiles()?.size ?: 0

    /** Guarda el pedido para la hoja (mail, planilla y DNI completos) y deja programado el reintento. */
    fun guardar(context: Context, cuerpo: JSONObject, descripcion: String) {
        val envio = JSONObject().put("cuerpo", cuerpo).put("descripcion", descripcion).put("desde", System.currentTimeMillis())
        File(carpeta(context), "envio_${System.currentTimeMillis()}.json").writeText(envio.toString())
        programar(context)
    }

    fun programar(context: Context) {
        if (cuantos(context) == 0) return
        val trabajo = JobInfo.Builder(TRABAJO, ComponentName(context, Reintentar::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setBackoffCriteria(10 * 60_000L, JobInfo.BACKOFF_POLICY_LINEAR)
            .setPersisted(true)
            .build()
        context.getSystemService(JobScheduler::class.java)?.schedule(trabajo)
    }

    /** Intenta mandar todo lo que está esperando. Devuelve true si queda algo por mandar. */
    fun intentarTodo(context: Context): Boolean {
        var quedan = false
        carpeta(context).listFiles()?.sortedBy { it.name }?.forEach { archivo ->
            val envio = try { JSONObject(archivo.readText()) } catch (_: Exception) { archivo.delete(); return@forEach }
            val descripcion = envio.optString("descripcion")
            val r = RevisionDiaria.mandar(context, envio.getJSONObject("cuerpo"))
            when {
                r.optBoolean("ok") -> {
                    archivo.delete()
                    val movidos = r.optInt("movidos")
                    Avisos.mostrar(
                        context, Avisos.ENVIO, "Mail enviado ✔",
                        "$descripcion: ya volvió la conexión y el mail salió." +
                            (if (movidos > 0) " $movidos DNI pasaron a \"Completos\" en la hoja." else "")
                    )
                }
                r.optBoolean("sinConexion") &&
                    System.currentTimeMillis() - envio.optLong("desde") < DIAS_MAXIMO * 24 * 60 * 60_000L -> quedan = true
                else -> {
                    archivo.delete()
                    Avisos.mostrar(
                        context, Avisos.ENVIO, "No se pudo mandar el mail",
                        "$descripcion: ${r.optString("error")} La planilla está en Descargas.", error = true
                    )
                }
            }
        }
        return quedan
    }

    /** Lo corre Android cuando hay red; si todavía no llega a Google, lo vuelve a intentar en 10 minutos. */
    class Reintentar : JobService() {
        override fun onStartJob(params: JobParameters): Boolean {
            Thread {
                val quedan = intentarTodo(applicationContext)
                jobFinished(params, quedan)
            }.start()
            return true
        }

        override fun onStopJob(params: JobParameters): Boolean = true
    }
}
