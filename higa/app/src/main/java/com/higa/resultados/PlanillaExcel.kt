package com.higa.resultados

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Escribe una planilla de Excel (.xlsx) simple, sin librerías extra.
 * Se abre con Excel, Google Sheets, WPS y el visor de archivos del celular.
 *
 * - La primera fila (encabezados) va en negrita y queda fija al bajar.
 * - Los valores que son números puros se guardan como número
 *   (así se pueden ordenar y sumar). Todo lo demás, como texto.
 */
object PlanillaExcel {

    /**
     * [columnasTexto]: columnas que siempre van como texto (por ejemplo DNI o fechas).
     * [filasTitulo]: filas (índices de [filas]) que van en negrita, como títulos de grupo.
     */
    fun escribir(
        salida: OutputStream,
        nombreHoja: String,
        encabezados: List<String>,
        filas: List<List<String>>,
        columnasTexto: Set<Int> = emptySet(),
        anchos: List<Int> = emptyList(),
        filasTitulo: Set<Int> = emptySet()
    ) {
        ZipOutputStream(salida).use { zip ->
            fun archivo(nombre: String, contenido: String) {
                zip.putNextEntry(ZipEntry(nombre))
                zip.write(contenido.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }

            archivo("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
</Types>""")

            archivo("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>""")

            archivo("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
<sheets><sheet name="${xml(nombreHoja.take(31))}" sheetId="1" r:id="rId1"/></sheets>
</workbook>""")

            archivo("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>""")

            // Estilo 0: normal. Estilo 1: negrita con fondo gris claro.
            archivo("xl/styles.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts>
<fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFE7E6F2"/><bgColor indexed="64"/></patternFill></fill></fills>
<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
<cellXfs count="2"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/></cellXfs>
<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>
</styleSheet>""")

            val hoja = StringBuilder()
            hoja.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>
""")
            if (anchos.isNotEmpty()) {
                hoja.append("<cols>")
                anchos.forEachIndexed { i, ancho ->
                    hoja.append("""<col min="${i + 1}" max="${i + 1}" width="$ancho" customWidth="1"/>""")
                }
                hoja.append("</cols>")
            }
            hoja.append("<sheetData>")

            fun fila(numero: Int, valores: List<String>, estilo: Int) {
                hoja.append("""<row r="$numero">""")
                valores.forEachIndexed { col, valor ->
                    val ref = columna(col) + numero
                    val esNumero = estilo == 0 && col !in columnasTexto &&
                        valor.matches(Regex("""-?\d+(\.\d+)?"""))
                    if (esNumero) {
                        hoja.append("""<c r="$ref"><v>$valor</v></c>""")
                    } else {
                        hoja.append("""<c r="$ref" t="inlineStr" s="$estilo"><is><t xml:space="preserve">${xml(valor)}</t></is></c>""")
                    }
                }
                hoja.append("</row>")
            }

            fila(1, encabezados, 1)
            filas.forEachIndexed { i, valores -> fila(i + 2, valores, if (i in filasTitulo) 1 else 0) }

            hoja.append("</sheetData></worksheet>")
            archivo("xl/worksheets/sheet1.xml", hoja.toString())
        }
    }

    private fun columna(indice: Int): String {
        var n = indice + 1
        val sb = StringBuilder()
        while (n > 0) {
            val resto = (n - 1) % 26
            sb.insert(0, ('A' + resto))
            n = (n - 1) / 26
        }
        return sb.toString()
    }

    private fun xml(texto: String): String = texto
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .filter { it == '\t' || it == '\n' || it >= ' ' }
}
