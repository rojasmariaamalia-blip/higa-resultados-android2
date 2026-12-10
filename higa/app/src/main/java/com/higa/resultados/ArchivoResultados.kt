package com.higa.resultados

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/**
 * La planilla resultados_higa.xlsx que queda en Descargas.
 * Se abre con Excel, Google Sheets, LibreOffice o el visor del celular.
 */
object ArchivoResultados {

    const val NOMBRE = "resultados_higa.xlsx"
    const val TIPO = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    /** Una fila de la planilla: el DNI del paciente y una determinación de su informe. */
    data class Fila(val dni: String, val determinacion: LectorInforme.Determinacion)

    private val encabezados = listOf(
        "DNI", "Fecha de ingreso", "Análisis", "Determinación",
        "Resultado", "Unidad", "Intervalo de referencia", "Interpretación"
    )

    // Ancho de cada columna (en caracteres aproximados).
    private val anchos = listOf(11, 17, 30, 34, 16, 11, 24, 50)

    /**
     * Columnas que van siempre como texto, para que la planilla no las cambie:
     * DNI, fecha ("16/06/2026 09:34") y resultado ("1:160" no es una hora, "11.0" no es 11).
     */
    private val columnasTexto = setOf(0, 1, 4)

    /** Las filas de la planilla, ordenadas por DNI y fecha. */
    fun armarFilas(filas: List<Fila>): List<List<String>> =
        filas.sortedWith(compareBy({ it.dni }, { it.determinacion.fechaIngreso }, { it.determinacion.analisis }))
            .map { (dni, d) ->
                listOf(
                    dni,
                    d.fechaIngreso.ifEmpty { "SIN DATO" },
                    d.analisis,
                    d.determinacion,
                    d.resultado,
                    d.unidad,
                    d.referencia,
                    d.interpretacion
                ).map { it.replace("\r", " ").replace("\n", " ").trim() }
            }

    /** Guarda (o reemplaza) la planilla en Descargas. Devuelve su dirección, o null si falló. */
    fun guardar(context: Context, filas: List<Fila>): Uri? {
        // Descargas con MediaStore necesita Android 10 o más.
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return null

        val resolver = context.contentResolver
        borrar(context)

        val valores = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, NOMBRE)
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

    /** Borra la planilla de Descargas (y el CSV de versiones anteriores, si quedó). */
    fun borrar(context: Context) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return
        try {
            context.contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.DISPLAY_NAME} IN (?, ?)",
                arrayOf(NOMBRE, "resultados_higa.csv")
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
