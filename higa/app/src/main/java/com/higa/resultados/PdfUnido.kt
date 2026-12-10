package com.higa.resultados

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.json.JSONArray
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Une en un solo PDF todos los informes descargados en la tanda actual.
 *
 * Lee la lista que la app ya guarda en SharedPreferences ("pdf_descargados" -> "lista"),
 * donde cada PDF tiene su downloadId y el DNI al que pertenece.
 *
 * El PDF final tiene:
 *  - una carátula con la fecha y la lista de DNI (con cuántos informes tiene cada uno,
 *    o "sin informes" si no apareció nada),
 *  - después, todos los informes, en el mismo orden en que se pegaron los DNI.
 *
 * Se guarda en Descargas como resultados_higa_AAAA-MM-DD_HH-MM.pdf
 *
 * Llamar SIEMPRE desde un hilo de fondo (no desde el hilo principal).
 */
object PdfUnido {

    data class Resultado(val uri: Uri?, val mensaje: String)

    private data class Informe(val dni: String, val downloadId: Long, val posicion: Int)

    fun generar(context: Context, ordenDni: List<String>): Resultado {
        val preferencias = context.getSharedPreferences("pdf_descargados", Context.MODE_PRIVATE)
        val lista = JSONArray(preferencias.getString("lista", "[]"))

        val informes = mutableListOf<Informe>()
        for (i in 0 until lista.length()) {
            val registro = lista.optJSONObject(i) ?: continue
            val id = registro.optLong("id", -1L)
            if (id > 0) informes.add(Informe(registro.optString("dni"), id, i))
        }

        if (informes.isEmpty()) {
            return Resultado(null, "No hay PDF descargados para unir.")
        }

        // Mismo orden en que se pegaron los DNI; dentro de cada DNI, orden de descarga.
        val ordenados = informes.sortedWith(
            compareBy<Informe>({ inf ->
                ordenDni.indexOf(inf.dni).let { if (it < 0) Int.MAX_VALUE else it }
            }, { it.posicion })
        )

        val gestor = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val abiertos = mutableListOf<PDDocument>()
        val unidos = mutableListOf<Informe>()
        val fallidos = mutableListOf<String>()

        val destino = PDDocument(MemoryUsageSetting.setupTempFileOnly())

        try {
            // Primero se cargan los informes, para saber cuáles se pudieron leer.
            for (informe in ordenados) {
                val uri = gestor.getUriForDownloadedFile(informe.downloadId)
                if (uri == null) {
                    fallidos.add(informe.dni)
                    continue
                }
                try {
                    val documento = context.contentResolver.openInputStream(uri)?.use { entrada ->
                        PDDocument.load(entrada, MemoryUsageSetting.setupTempFileOnly())
                    }
                    if (documento != null) {
                        abiertos.add(documento)
                        unidos.add(informe)
                    } else {
                        fallidos.add(informe.dni)
                    }
                } catch (e: Exception) {
                    fallidos.add(informe.dni)
                }
            }

            if (abiertos.isEmpty()) {
                return Resultado(null, "No se pudo leer ningún PDF.")
            }

            agregarCaratula(destino, ordenDni, unidos, fallidos)

            val merger = PDFMergerUtility()
            for (documento in abiertos) {
                merger.appendDocument(destino, documento)
            }

            val sello = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
            val nombre = "resultados_higa_$sello.pdf"
            val (uriFinal, salida) = crearArchivoEnDescargas(context, nombre)
                ?: return Resultado(null, "No se pudo crear el archivo en Descargas.")

            salida.use { destino.save(it) }
            terminarArchivo(context, uriFinal)

            val aviso = if (fallidos.isEmpty()) "" else " (no se pudieron unir ${fallidos.size})"
            return Resultado(
                uriFinal,
                "Listo: Descargas/$nombre con ${unidos.size} informes$aviso"
            )
        } catch (e: Exception) {
            return Resultado(null, "Error al unir los PDF: ${e.message}")
        } finally {
            abiertos.forEach { runCatching { it.close() } }
            runCatching { destino.close() }
        }
    }

    // ---------- Carátula ----------

    private fun agregarCaratula(
        destino: PDDocument,
        ordenDni: List<String>,
        unidos: List<Informe>,
        fallidos: List<String>
    ) {
        val pagina = PDPage(PDRectangle.A4)
        destino.addPage(pagina)

        val fecha = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        val porDni = unidos.groupingBy { it.dni }.eachCount()

        // Todos los DNI consultados (aunque no tengan informes) y cualquier otro que aparezca.
        val dnis = (ordenDni + unidos.map { it.dni }).distinct()

        PDPageContentStream(destino, pagina).use { cs ->
            var y = 780f

            fun linea(texto: String, tam: Float, negrita: Boolean = false, salto: Float = tam + 8f) {
                cs.beginText()
                cs.setFont(if (negrita) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, tam)
                cs.newLineAtOffset(56f, y)
                cs.showText(texto)
                cs.endText()
                y -= salto
            }

            linea("Resultados de laboratorio - HIGA", 20f, negrita = true, salto = 30f)
            linea("Generado: $fecha", 11f)
            linea("Informes incluidos: ${unidos.size}", 11f, salto = 28f)

            linea("DNI consultados", 13f, negrita = true, salto = 22f)

            for (dni in dnis) {
                if (y < 70f) break // no se sale de la hoja
                val cantidad = porDni[dni] ?: 0
                val detalle = when {
                    cantidad == 1 -> "1 informe"
                    cantidad > 1 -> "$cantidad informes"
                    fallidos.contains(dni) -> "no se pudo leer el PDF"
                    else -> "sin informes en el rango de fechas"
                }
                linea("$dni  -  $detalle", 11f)
            }
        }
    }

    // ---------- Guardado en Descargas ----------

    private fun crearArchivoEnDescargas(context: Context, nombre: String): Pair<Uri, OutputStream>? {
        // Igual que el CSV: necesita Android 10 o más.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val valores = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, nombre)
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores
        ) ?: return null
        val salida = context.contentResolver.openOutputStream(uri) ?: return null
        return uri to salida
    }

    private fun terminarArchivo(context: Context, uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val valores = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            context.contentResolver.update(uri, valores, null, null)
        }
    }
}
