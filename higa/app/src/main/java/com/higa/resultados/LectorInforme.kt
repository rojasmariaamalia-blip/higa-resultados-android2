package com.higa.resultados

/**
 * Lee el texto de un informe de laboratorio del HIGA (ya extraído del PDF)
 * y devuelve cada determinación como una fila para el CSV.
 *
 * No depende de Android: recibe texto y devuelve datos.
 */
object LectorInforme {

    data class Determinacion(
        val fechaIngreso: String,
        val analisis: String,
        val determinacion: String,
        val resultado: String,
        val unidad: String,
        val referencia: String,
        val interpretacion: String = ""
    )

    fun leer(texto: String): List<Determinacion> {
        val lineas = texto.lines().map { it.trim() }
        val normalizado = texto.replace('\r', '\n')
        val fechaIngreso = leerFechaIngreso(texto)
        val filas = mutableListOf<Determinacion>()

        fun agregar(
            analisis: String,
            determinacion: String,
            resultado: String,
            unidad: String,
            referencia: String,
            interpretacion: String = ""
        ) {
            filas.add(
                Determinacion(
                    fechaIngreso, analisis, determinacion,
                    resultado, unidad, referencia, interpretacion
                )
            )
        }

        leerHivCuartaGeneracion(lineas, ::agregar)
        leerCargaViral(texto, normalizado, lineas, ::agregar)
        leerPerfilLinfocitario(texto, normalizado, ::agregar)
        leerDeterminacionesEspecificas(lineas, filas, ::agregar)
        leerFormatoGenerico(lineas, ::agregar)

        return filas
    }

    // ---------------------------------------------------------------------
    //  Fecha de ingreso
    // ---------------------------------------------------------------------

    /**
     * "Fecha Ingreso 01/12/2026 10:15" del encabezado del informe.
     * 1º: la fecha que sigue a la etiqueta (aunque el PDF la ponga más abajo).
     * 2º: si no, la primera fecha con hora sin segundos (dd/mm/aaaa hh:mm):
     *     la de impresión tiene segundos y la de nacimiento no tiene hora.
     */
    fun leerFechaIngreso(texto: String): String {
        val patronFechaHora = """\d{1,2}/\d{1,2}/\d{4}\s+\d{1,2}:\d{2}(?!:\d)"""
        val textoPlano = texto.replace(' ', ' ')

        val encontrada = Regex(
            """F\s*e\s*c\s*h\s*a\s*(?:de\s*)?I\s*n\s*g\s*r\s*e\s*s\s*o[\s\S]{0,400}?($patronFechaHora)""",
            RegexOption.IGNORE_CASE
        ).find(textoPlano)?.groupValues?.get(1)
            ?: Regex(patronFechaHora).find(textoPlano)?.value

        return encontrada.orEmpty().replace(Regex("""\s+"""), " ").trim()
    }

    // ---------------------------------------------------------------------
    //  HIV
    // ---------------------------------------------------------------------

    private fun leerHivCuartaGeneracion(
        lineas: List<String>,
        agregar: (String, String, String, String, String, String) -> Unit
    ) {
        val indice = lineas.indexOfFirst {
            it.contains("HIV - Quimioluminiscencia", ignoreCase = true)
        }
        if (indice < 0) return

        val resultado = lineas
            .drop(indice + 1)
            .firstOrNull {
                it.isNotBlank() &&
                    !it.startsWith("Validado", ignoreCase = true) &&
                    !it.startsWith("Método", ignoreCase = true)
            }.orEmpty()

        agregar("HIV", "HIV - Quimioluminiscencia 4ta generación", resultado, "", "", "")
    }

    private fun leerCargaViral(
        texto: String,
        normalizado: String,
        lineas: List<String>,
        agregar: (String, String, String, String, String, String) -> Unit
    ) {
        if (!texto.contains("HIV CARGA VIRAL", ignoreCase = true)) return

        // Resultado numérico pegado a la unidad: "COPIAS / ml <20".
        var resultado = Regex(
            """COPIAS\s*/\s*ml\s*((?:<\s*)?[0-9][0-9.,]*)""",
            RegexOption.IGNORE_CASE
        ).find(normalizado)?.groupValues?.get(1)?.trim().orEmpty()

        // Si no, un resultado con palabras o con < / > cerca de "HIV CARGA VIRAL".
        if (resultado.isEmpty()) {
            val inicio = lineas.indexOfFirst { it.contains("HIV CARGA VIRAL", ignoreCase = true) }
            val ventana = lineas
                .drop(maxOf(inicio, 0))
                .takeWhile { !it.contains("Interpretación", ignoreCase = true) }
                .take(10)
                .filterNot { it.contains("Rango", ignoreCase = true) }
                .joinToString(" ")

            resultado = Regex(
                """(no\s+detectable|indetectable|detectable|[<>]\s*[0-9][0-9.,]*)""",
                RegexOption.IGNORE_CASE
            ).find(ventana)?.groupValues?.get(1)?.trim().orEmpty()
        }

        // Nunca dejar la celda vacía: así se nota que hay que mirar el informe.
        if (resultado.isEmpty()) resultado = "VER PDF"

        val rango = Regex(
            """Rango de Cuantificación\s*([0-9][0-9.]*\s*[-–]\s*[0-9][0-9.]*\s*copias\s*/\s*ml)""",
            RegexOption.IGNORE_CASE
        ).find(normalizado)?.groupValues?.get(1)?.trim().orEmpty()

        val interpretacion = lineas
            .dropWhile { !it.contains("Interpretación", ignoreCase = true) }
            .drop(1)
            .takeWhile { !it.contains("cd4", ignoreCase = true) }
            .filter { it.isNotBlank() }
            .joinToString(" | ")

        agregar("HIV", "HIV CARGA VIRAL", resultado, "COPIAS / ml", rango, interpretacion)
    }

    // ---------------------------------------------------------------------
    //  Perfil linfocitario CD3/CD4/CD8
    // ---------------------------------------------------------------------

    private fun leerPerfilLinfocitario(
        texto: String,
        normalizado: String,
        agregar: (String, String, String, String, String, String) -> Unit
    ) {
        val tienePerfil = texto.contains("CD3/CD4/CD8", ignoreCase = true) ||
            Regex("""cd4\s+Resultado\s+Unidad""", RegexOption.IGNORE_CASE).containsMatchIn(texto)
        if (!tienePerfil) return

        fun porcentaje(nombre: String) = Regex(
            """(?m)^$nombre\s+([0-9.,]+)\s*%\s*([0-9.,]+\s*[-–]\s*[0-9.,]+\s*%)?\s*$""",
            RegexOption.IGNORE_CASE
        )

        fun recuento(nombre: String) = Regex(
            """$nombre\s+([0-9.,]+)\s+cel/ul""",
            RegexOption.IGNORE_CASE
        )

        val patrones = listOf(
            Triple("LINFOCITOS TOTALES", recuento("""LINFOCITOS\s+TOTALES"""), "cel/ul"),
            Triple("CD3", porcentaje("CD3"), "%"),
            Triple("RECUENTO CD3", recuento("""RECUENTO\s+CD3"""), "cel/ul"),
            Triple("CD4", porcentaje("CD4"), "%"),
            Triple("RECUENTO CD4", recuento("""RECUENTO\s+CD4"""), "cel/ul"),
            Triple("CD8", porcentaje("CD8"), "%"),
            Triple("RECUENTO CD8", recuento("""RECUENTO\s+CD8"""), "cel/ul"),
            Triple(
                "RELACION CD4/CD8",
                Regex("""RELACION\s+CD4/CD8\s+([0-9.,]+)""", RegexOption.IGNORE_CASE),
                ""
            )
        )

        for ((nombre, patron, unidad) in patrones) {
            val coincidencia = patron.find(normalizado) ?: continue
            val resultado = coincidencia.groupValues[1].trim()
            val referencia = coincidencia.groupValues.getOrNull(2)?.trim().orEmpty()
            agregar("CD3/CD4/CD8", nombre, resultado, unidad, referencia, "")
        }
    }

    // ---------------------------------------------------------------------
    //  Determinaciones con nombre conocido (ANCA, CA 19-9, CA 125, etc.)
    // ---------------------------------------------------------------------

    private val patronesEspecificos = listOf(
        "c-ANCA" to Regex("""(?<![A-Z0-9])(?:C\s*[- ]?\s*ANCA|ANCA\s*[- ]?\s*C)(?![A-Z0-9])""", RegexOption.IGNORE_CASE),
        "p-ANCA" to Regex("""(?<![A-Z0-9])(?:P\s*[- ]?\s*ANCA|ANCA\s*[- ]?\s*P)(?![A-Z0-9])""", RegexOption.IGNORE_CASE),
        "ANCA X" to Regex("""(?<![A-Z0-9])ANCA\s*[- ]?\s*X(?![A-Z0-9])""", RegexOption.IGNORE_CASE),
        "CA 19-9" to Regex("""(?<![A-Z0-9])CA\s*[- ]?\s*19\s*[.\- ]\s*9(?![A-Z0-9])""", RegexOption.IGNORE_CASE),
        "CA 125" to Regex("""(?<![A-Z0-9])CA\s*[- ]?\s*125(?![A-Z0-9])""", RegexOption.IGNORE_CASE),
        "Tiroglobulina" to Regex("""(?<![A-Z0-9])TIRO\s*GLOBULINA(?![A-Z0-9])""", RegexOption.IGNORE_CASE),
        "MPO" to Regex("""(?<![A-Z0-9])(?:ANTI\s*[- ]?\s*)?MPO(?![A-Z0-9])""", RegexOption.IGNORE_CASE),
        "PR3" to Regex("""(?<![A-Z0-9])(?:ANTI\s*[- ]?\s*)?PR3(?![A-Z0-9])""", RegexOption.IGNORE_CASE)
    )

    private fun determinacionEspecifica(nombre: String): String? =
        patronesEspecificos.firstOrNull { (_, patron) -> patron.containsMatchIn(nombre) }?.first

    /** Primera línea que parece el nombre del análisis (para el formato genérico). */
    private fun nombreDelAnalisis(lineas: List<String>): String =
        lineas.firstOrNull {
            it.isNotBlank() &&
                !it.contains("Método:", ignoreCase = true) &&
                !it.contains("Muestra:", ignoreCase = true) &&
                !it.contains("Resultado", ignoreCase = true) &&
                !it.contains("Unidad", ignoreCase = true) &&
                !it.contains("Intervalo de Referencia", ignoreCase = true) &&
                !it.contains("Validado", ignoreCase = true) &&
                !it.matches(Regex("""\d{2}/\d{2}/\d{2,4}.*"""))
        }?.trim().orEmpty()

    private fun leerDeterminacionesEspecificas(
        lineas: List<String>,
        filas: List<Determinacion>,
        agregar: (String, String, String, String, String, String) -> Unit
    ) {
        val analisisGenerico = nombreDelAnalisis(lineas)

        fun valorComparable(valor: String) =
            valor.trim().lowercase().replace(',', '.').replace(Regex("""\s+"""), "")

        val patronResultado = Regex(
            """(?:[<>≤≥]\s*)?(?:[-+]?\d+(?:[.,]\d+)?(?::\d+)?|no\s+(?:reactiv[oa]|detectable)|reactiv[oa]|no\s+reactiv[oa]|positiv[oa]|negativ[oa]|indeterminad[oa]|borderline|detectable|[+-]{1,3})""",
            RegexOption.IGNORE_CASE
        )
        val patronResultadoExplicito = Regex(
            """\bresultado\b\s*[:=]?\s*(${patronResultado.pattern})""",
            RegexOption.IGNORE_CASE
        )
        val patronReferenciaExplicita = Regex(
            """(?:intervalo|valor(?:es)?|rango)\s+de\s+referencia\s*[:=]?\s*([^\n;]+)""",
            RegexOption.IGNORE_CASE
        )
        val patronReferenciaNumerica = Regex(
            """(?<![\w/])(?:[<>≤≥]\s*\d+(?:[.,]\d+)?|\d+(?:[.,]\d+)?\s*(?:-|–|—|a)\s*\d+(?:[.,]\d+)?)(?![\w/])""",
            RegexOption.IGNORE_CASE
        )

        for (indice in lineas.indices) {
            val linea = lineas[indice]
            val coincidencias = patronesEspecificos.flatMap { (nombre, patron) ->
                patron.findAll(linea).map { nombre to it }.toList()
            }.sortedBy { it.second.range.first }

            for ((posicion, coincidencia) in coincidencias.withIndex()) {
                val (nombre, match) = coincidencia
                val fin = coincidencias.getOrNull(posicion + 1)?.second?.range?.first ?: linea.length

                // El resto de la línea y hasta 3 líneas siguientes (si no empieza otra determinación).
                val bloque = mutableListOf(linea.substring(match.range.last + 1, fin))
                for (siguiente in indice + 1 until minOf(indice + 4, lineas.size)) {
                    if (patronesEspecificos.any { (_, p) -> p.containsMatchIn(lineas[siguiente]) }) break
                    bloque.add(lineas[siguiente])
                }
                val textoBloque = bloque.joinToString("\n")

                val resultadoExplicito = patronResultadoExplicito.find(textoBloque)
                val resultadoEncontrado = resultadoExplicito?.let { it to 0 }
                    ?: bloque.withIndex()
                        .asSequence()
                        .filterNot {
                            it.value.contains("referencia", ignoreCase = true) ||
                                it.value.contains("interpretación", ignoreCase = true) ||
                                it.value.contains("metodo", ignoreCase = true) ||
                                it.value.contains("método", ignoreCase = true)
                        }
                        .mapNotNull { (indiceLinea, contenido) ->
                            patronResultado.find(contenido)?.let { m ->
                                m to bloque.take(indiceLinea).sumOf { it.length + 1 }
                            }
                        }
                        .firstOrNull()

                val resultadoMatch = resultadoEncontrado?.first
                val resultado = resultadoExplicito?.groupValues?.get(1)?.trim()
                    ?: resultadoMatch?.value?.trim().orEmpty()
                if (resultado.isBlank()) continue

                val posicionResultado =
                    (resultadoEncontrado?.second ?: 0) + (resultadoMatch?.range?.last?.plus(1) ?: 0)
                val restoResultado = textoBloque.substring(minOf(posicionResultado, textoBloque.length))

                val unidad = Regex("""^\s*([A-Za-zµμ%]+(?:\s*/\s*[A-Za-zµμ]+)?)""")
                    .find(restoResultado)?.groupValues?.get(1)?.trim().orEmpty()
                val referencia = patronReferenciaExplicita.find(textoBloque)?.groupValues?.get(1)?.trim()
                    ?: patronReferenciaNumerica.find(restoResultado)?.value?.trim().orEmpty()
                val interpretacion = textoBloque.lines()
                    .firstOrNull {
                        it.contains("interpretación", ignoreCase = true) ||
                            it.contains("interpretacion", ignoreCase = true)
                    }
                    ?.substringAfter(':')?.trim().orEmpty()

                val yaRegistrada = filas.any {
                    determinacionEspecifica(it.determinacion) == nombre &&
                        valorComparable(it.resultado) == valorComparable(resultado)
                }

                if (!yaRegistrada) {
                    agregar(analisisGenerico.ifBlank { nombre }, nombre, resultado, unidad, referencia, interpretacion)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    //  Formato genérico: DETERMINACIÓN  RESULTADO  UNIDAD  REFERENCIA
    //  y formato de FAN (FLUORESCENCIA NUCLEAR - TÍTULO / PATRÓN)
    // ---------------------------------------------------------------------

    private val nombresYaLeidos = setOf(
        "MÉTODO:", "MUESTRA:", "CD3", "CD4", "CD8",
        "RECUENTO CD3", "RECUENTO CD4", "RECUENTO CD8", "RELACION CD4/CD8"
    )

    private fun leerFormatoGenerico(
        lineas: List<String>,
        agregar: (String, String, String, String, String, String) -> Unit
    ) {
        val analisisGenerico = nombreDelAnalisis(lineas)
        if (analisisGenerico.isBlank()) return

        val patronLinea = Regex(
            """^(.+?)\s+([<>]?\s*[0-9][0-9.,]*(?::[0-9]+)?|Negativo|Positivo)\s+([A-Za-zµμ/%]+(?:\s*/\s*[A-Za-z]+)?)\s+(.+)$""",
            RegexOption.IGNORE_CASE
        )
        val yaAgregado = mutableSetOf<String>()

        for (linea in lineas) {
            if (linea.isBlank()) continue
            val c = patronLinea.find(linea) ?: continue

            val nombre = c.groupValues[1].trim()
            val resultado = c.groupValues[2].trim()
            val unidad = c.groupValues[3].trim()
            val referencia = c.groupValues[4].trim()

            val valido = nombre.length >= 3 &&
                nombre.uppercase() !in nombresYaLeidos &&
                !nombre.contains("Intervalo de Referencia", ignoreCase = true) &&
                determinacionEspecifica(nombre) == null

            if (valido && yaAgregado.add("$nombre|$resultado|$unidad|$referencia")) {
                agregar(analisisGenerico, nombre, resultado, unidad, referencia, "")
            }
        }

        val patronFan = Regex(
            """^(FLUORESCENCIA\s+(?:NUCLEAR|CITOPLASMÁTICA)\s*-\s*)(TÍTULO|PATRÓN)(?:\s+(.+))?$""",
            RegexOption.IGNORE_CASE
        )

        for (i in lineas.indices) {
            val fan = patronFan.find(lineas[i]) ?: continue
            val tipo = fan.groupValues[2].trim()
            val resultado = fan.groupValues.getOrNull(3)?.trim().orEmpty()
                .ifBlank { lineas.getOrNull(i + 1)?.trim().orEmpty() }

            if (resultado.isNotBlank()) {
                agregar(analisisGenerico, "${fan.groupValues[1].trim()}$tipo", resultado, "", "", "")
            }
        }
    }
}
