package com.higa.resultados

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/**
 * El archivo resultados_higa.csv que queda en Descargas.
 * Separado por comas y con acentos bien vistos (UTF-8 con BOM).
 */
object ArchivoResultados {

    const val NOMBRE = "resultados_higa.csv"

    /** Una fila del CSV: el DNI del paciente y una determinación de su informe. */
    data class Fila(val dni: String, val determinacion: LectorInforme.Determinacion)

    private val encabezados = listOf(
        "DNI", "Fecha de ingreso", "Análisis", "Determinación",
        "Resultado", "Unidad", "Intervalo de referencia", "Interpretación"
    )

    /** Arma el texto del CSV (sin tocar archivos). */
    fun armarCsv(filas: List<Fila>): String {
        fun celda(valor: String) =
            "\"" + valor.replace("\r", " ").replace("\n", " ").trim().replace("\"", "\"\"") + "\""

        val ordenadas = filas.sortedWith(
            compareBy({ it.dni }, { it.determinacion.fechaIngreso }, { it.determinacion.analisis })
        )

        return buildString {
            append(encabezados.joinToString(",") { celda(it) }).append("\r\n")
            for ((dni, d) in ordenadas) {
                val columnas = listOf(
                    dni,
                    d.fechaIngreso.ifEmpty { "SIN DATO" },
                    d.analisis,
                    d.determinacion,
                    d.resultado,
                    d.unidad,
                    d.referencia,
                    d.interpretacion
                )
                append(columnas.joinToString(",") { celda(it) }).append("\r\n")
            }
        }
    }

    /** Guarda (o reemplaza) el CSV en Descargas. Devuelve su dirección, o null si falló. */
    fun guardar(context: Context, filas: List<Fila>): Uri? {
        // Descargas con MediaStore necesita Android 10 o más.
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver
        borrar(context)

        val valores = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, NOMBRE)
            put(MediaStore.Downloads.MIME_TYPE, "text/csv")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores) ?: return null

        return try {
            resolver.openOutputStream(uri)?.use { salida ->
                salida.write(("﻿" + armarCsv(filas)).toByteArray(Charsets.UTF_8))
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

    /** Borra el CSV de Descargas (y versiones viejas en Excel, si quedó alguna). */
    fun borrar(context: Context) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return
        try {
            context.contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.DISPLAY_NAME} IN (?, ?)",
                arrayOf(NOMBRE, "resultados_higa.xlsx")
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
