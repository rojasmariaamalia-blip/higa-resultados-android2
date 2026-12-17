package com.higa.resultados

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * La planilla que queda en Descargas, con la fecha y hora de la tanda en el nombre
 * (resultados_higa_12-12-2026_15-30.xlsx): así no se confunde con la de otra tanda.
 * Se abre con Excel, Google Sheets, LibreOffice o el visor del celular.
 */
object ArchivoResultados {

    /** Nombre para la planilla de una tanda nueva. */
    fun nombreNuevo(): String =
        "resultados_higa_" + SimpleDateFormat("dd-MM-yyyy_HH-mm", Locale.US).format(Date()) + ".xlsx"
    const val TIPO = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    /** Una fila de la planilla: DNI y nombre del paciente, y una determinación de su informe. */
    data class Fila(val dni: String, val paciente: String, val determinacion: LectorInforme.Determinacion)

    private val encabezados = listOf(
        "DNI", "Apellido y nombre", "Fecha de ingreso", "Análisis", "Determinación",
        "Resultado", "Unidad", "Intervalo de referencia", "Interpretación"
    )

    // Ancho de cada columna (en caracteres aproximados).
    private val anchos = listOf(11, 30, 17, 30, 34, 16, 11, 24, 50)

    /**
     * Columnas que van siempre como texto, para que la planilla no las cambie:
     * DNI, nombre, fecha ("16/06/2026 09:34") y resultado ("1:160" no es una hora, "11.0" no es 11).
     */
    private val columnasTexto = setOf(0, 1, 2, 5)

    /** Las filas de la planilla y cuáles son títulos de día (van en negrita). */
    class Armado(val filas: List<List<String>>, val titulos: Set<Int>)

    /** "16/06/2026 09:34" → 20260616, para ordenar los días. Sin fecha: al final. */
    private fun claveDia(fecha: String): Int {
        val m = Regex("""(\d{1,2})/(\d{1,2})/(\d{2,4})""").find(fecha) ?: return Int.MAX_VALUE
        val (d, mes, a) = m.destructured
        val anio = a.toInt().let { if (it < 100) 2000 + it else it }
        return anio * 10000 + mes.toInt() * 100 + d.toInt()
    }

    private fun diaDe(fecha: String): String =
        Regex("""\d{1,2}/\d{1,2}/\d{2,4}""").find(fecha)?.value ?: "SIN DATO"

    /**
     * Las filas de la planilla, separadas por día de ingreso (del más viejo al más nuevo)
     * y, dentro de cada día, con los DNI en el mismo orden que la lista (la hoja de pendientes
     * o lo que se pegó). Las determinaciones de cada informe quedan en el orden del informe.
     * Antes de cada día va un renglón en negrita "Ingreso dd/mm/aaaa".
     */
    fun armarFilas(filas: List<Fila>, ordenDni: List<String> = emptyList()): Armado {
        // Si en algún informe no se encontró el nombre, usa el de otro informe del mismo DNI.
        val nombrePorDni = filas.filter { it.paciente.isNotBlank() }.associate { it.dni to it.paciente }
        val posicion = ordenDni.withIndex().associate { it.value to it.index }
        val ordenadas = filas.sortedWith(compareBy(
            { claveDia(it.determinacion.fechaIngreso) },
            { posicion[it.dni] ?: Int.MAX_VALUE },
            { it.dni },
            { it.determinacion.fechaIngreso }
        ))

        val salida = mutableListOf<List<String>>()
        val titulos = mutableSetOf<Int>()
        var diaAnterior: String? = null
        for ((dni, paciente, d) in ordenadas) {
            val dia = diaDe(d.fechaIngreso)
            if (dia != diaAnterior) {
                if (diaAnterior != null) salida.add(emptyList())
                titulos.add(salida.size)
                salida.add(listOf(if (dia == "SIN DATO") "Ingreso: sin fecha" else "Ingreso $dia"))
                diaAnterior = dia
            }
            salida.add(listOf(
                dni,
                paciente.ifBlank { nombrePorDni[dni] ?: "SIN DATO" },
                d.fechaIngreso.ifEmpty { "SIN DATO" },
                d.analisis,
                d.determinacion,
                d.resultado,
                d.unidad,
                d.referencia,
                d.interpretacion
            ).map { it.replace("\r", " ").replace("\n", " ").trim() })
        }
        return Armado(salida, titulos)
    }

    /** Guarda (o reemplaza) la planilla en Descargas. Devuelve su dirección, o null si falló. */
    fun guardar(context: Context, filas: List<Fila>, nombre: String, ordenDni: List<String> = emptyList()): Uri? {
        val resolver = context.contentResolver
        // Reemplaza solo la planilla de esta tanda (las de tandas anteriores quedan hasta cerrar la app).
        try {
            resolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "${MediaStore.Downloads.DISPLAY_NAME} = ?", arrayOf(nombre))
        } catch (e: Exception) {
            e.printStackTrace()
        }

        val valores = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, nombre)
            put(MediaStore.Downloads.MIME_TYPE, TIPO)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores) ?: return null

        return try {
            val armado = armarFilas(filas, ordenDni)
            resolver.openOutputStream(uri)?.use { salida ->
                PlanillaExcel.escribir(
                    salida,
                    nombreHoja = "Resultados HIGA",
                    encabezados = encabezados,
                    filas = armado.filas,
                    filasTitulo = armado.titulos,
                    columnasTexto = columnasTexto,
                    anchos = anchos
                )
            }
            valores.clear()
            valores.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, valores, null, null)
            uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            null
        }
    }

    /** La planilla más nueva que dejó la app en Descargas, o null si no hay. */
    fun ultima(context: Context): Uri? = try {
        context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
            arrayOf("resultados_higa%.xlsx"),
            "${MediaStore.Downloads.DATE_ADDED} DESC"
        )?.use { c ->
            if (c.moveToFirst()) android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)) else null
        }
    } catch (e: Exception) {
        null
    }

    /** Días que se guardan las planillas en Descargas. Después se borran solas (tienen datos de pacientes). */
    const val DIAS_GUARDADA = 30

    /**
     * Borra las planillas de la app con más de [DIAS_GUARDADA] días (y el CSV de versiones anteriores).
     * Las más nuevas quedan en Descargas aunque se cierre la app.
     */
    fun borrarViejas(context: Context) {
        val limite = System.currentTimeMillis() / 1000 - DIAS_GUARDADA * 24L * 60 * 60
        try {
            context.contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "(${MediaStore.Downloads.DISPLAY_NAME} LIKE ? AND ${MediaStore.Downloads.DATE_ADDED} < ?) OR " +
                    "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                arrayOf("resultados_higa%.xlsx", limite.toString(), "resultados_higa.csv")
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
