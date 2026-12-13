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

    /** Las filas de la planilla, ordenadas por DNI y fecha. */
    fun armarFilas(filas: List<Fila>): List<List<String>> {
        // Si en algún informe no se encontró el nombre, usa el de otro informe del mismo DNI.
        val nombrePorDni = filas.filter { it.paciente.isNotBlank() }.associate { it.dni to it.paciente }
        return filas.sortedWith(compareBy({ it.dni }, { it.determinacion.fechaIngreso }, { it.determinacion.analisis }))
            .map { (dni, paciente, d) ->
                listOf(
                    dni,
                    paciente.ifBlank { nombrePorDni[dni] ?: "SIN DATO" },
                    d.fechaIngreso.ifEmpty { "SIN DATO" },
                    d.analisis,
                    d.determinacion,
                    d.resultado,
                    d.unidad,
                    d.referencia,
                    d.interpretacion
                ).map { it.replace("\r", " ").replace("\n", " ").trim() }
            }
    }

    /** Guarda (o reemplaza) la planilla en Descargas. Devuelve su dirección, o null si falló. */
    fun guardar(context: Context, filas: List<Fila>, nombre: String): Uri? {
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
            resolver.openOutputStream(uri)?.use { salida ->
                PlanillaExcel.escribir(
                    salida,
                    nombreHoja = "Resultados HIGA",
                    encabezados = encabezados,
                    filas = armarFilas(filas),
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

    /** Borra todas las planillas que dejó la app en Descargas (y el CSV de versiones anteriores). */
    fun borrar(context: Context) {
        try {
            context.contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.DISPLAY_NAME} LIKE ? OR ${MediaStore.Downloads.DISPLAY_NAME} = ?",
                arrayOf("resultados_higa%.xlsx", "resultados_higa.csv")
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
