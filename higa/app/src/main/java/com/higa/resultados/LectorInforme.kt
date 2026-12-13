package com.higa.resultados

/**
 * Lee el texto de un informe de laboratorio del HIGA (ya extraído del PDF,
 * ordenado por posición: cada renglón del PDF es una línea) y devuelve cada
 * determinación como una fila para el CSV.
 *
 * Los informes del HIGA tienen siempre la misma forma, para cualquier análisis:
 *
 *     NOMBRE DEL ANÁLISIS
 *     Método: ... / Muestra: ...                 (opcional)
 *     Resultado   Unidad   Intervalo de Referencia
 *     DETERMINACIÓN   RESULTADO   UNIDAD   REFERENCIA      (una o varias)
 *     Negativo: < 20 U/ml                        (notas de referencia, opcional)
 *     Validado por: ...
 *
 * Si el análisis tiene una sola determinación, el renglón viene sin nombre
 * ("2.57 ng/ml Hasta 7.00 ng/ml") y se usa el nombre del análisis.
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

    /** Se usa cuando no se pudo leer un análisis: así queda a la vista que hay que mirar el PDF. */
    const val VER_PDF = "VER PDF"

    fun leer(texto: String): List<Determinacion> {
        val fechaIngreso = leerFechaIngreso(texto)
        val lineas = texto.lines()
            .map { it.replace(' ', ' ').replace(Regex("""\s+"""), " ").trim() }
            .filter { it.isNotEmpty() }

        val filas = mutableListOf<Determinacion>()
        var i = 0

        while (i < lineas.size) {
            val encabezado = encabezadoDeColumnas(lineas[i])
            if (encabezado == null) {
                i++
                continue
            }

            val analisis = encabezado.ifEmpty { nombreDelAnalisis(lineas, i) }

            // El análisis sigue hasta "Validado por", el pie de página o el próximo encabezado.
            val cuerpo = mutableListOf<String>()
            var j = i + 1
            while (j < lineas.size && !esFinDeAnalisis(lineas[j]) && encabezadoDeColumnas(lineas[j]) == null) {
                cuerpo.add(lineas[j])
                j++
            }
            // Si terminó porque empieza otro análisis, el nombre de ese análisis no es parte de este.
            if (j < lineas.size && encabezadoDeColumnas(lineas[j]) != null) {
                while (cuerpo.isNotEmpty() && (esMetodoOMuestra(cuerpo.last()) || cuerpo.last() == nombreDelAnalisis(lineas, j))) {
                    cuerpo.removeAt(cuerpo.size - 1)
                }
            }

            val leidas = leerAnalisis(analisis, cuerpo)
            if (leidas.isEmpty()) {
                filas.add(Determinacion(fechaIngreso, analisis, analisis, VER_PDF, "", ""))
            } else {
                leidas.forEach { filas.add(it.copy(fechaIngreso = fechaIngreso)) }
            }
            i = j
        }

        // Si no se reconoció nada, igual queda una fila para revisar el PDF.
        if (filas.isEmpty()) filas.add(Determinacion(fechaIngreso, "Informe", "Informe", VER_PDF, "", ""))
        return filas
    }

    // ---------------------------------------------------------------------
    //  Paciente (apellido y nombre)
    // ---------------------------------------------------------------------

    // Rótulos con los que el informe puede presentar al paciente.
    // En los informes del HIGA el renglón empieza con "Nombre" sin dos puntos:
    // "Nombre  PÉREZ  ANA MARÍA   Sexo F   Identificación DNI-20111111 ...".
    private val rotuloPaciente = Regex(
        """^\s*(?:Paciente|Apellidos?\s*(?:y|,)\s*Nombres?|Nombres?\s*(?:y|,)\s*Apellidos?|Nombres?)\s*:?\s+|""" +
            """(?:Paciente|Apellidos?\s*(?:y|,)\s*Nombres?|Nombres?\s*(?:y|,)\s*Apellidos?|Nombre)\s*:\s*""",
        RegexOption.IGNORE_CASE
    )

    // Otros datos que suelen venir en el mismo renglón, después del nombre.
    private val siguienteDato = Regex(
        """\s(?:DNI|D\.\s?N\.\s?I|Documento|Doc\.|Tipo\s+Doc|H\.?\s?C\.?\b|Historia|Edad|Sexo|Identificaci[oó]n|Fecha|F\.\s?Nac|Nac\.|Nro|N[°º]|Protocolo|Orden|Servicio|M[ée]dico|Solicitante|Obra\s+Social|Cobertura|Procedencia|Origen)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Apellido y nombre del paciente, tal como figura en el encabezado del informe
     * ("Paciente: PÉREZ, JUAN CARLOS   DNI: ..."). Devuelve "" si no lo encuentra.
     */
    fun leerPaciente(texto: String): String {
        for (linea in texto.replace('\u00A0', ' ').lines()) {
            val rotulo = rotuloPaciente.find(linea) ?: continue
            // (Con un espacio adelante, para cortar también si el nombre está vacío: "Nombre Sexo F".)
            var nombre = " " + linea.substring(rotulo.range.last + 1)
            // Corta donde empieza el dato siguiente (sexo, DNI, edad, fecha…) o en una tabulación.
            siguienteDato.find(nombre)?.let { nombre = nombre.substring(0, it.range.first) }
            nombre = nombre.trimStart(' ')
            nombre = nombre.split('\t').first()
                .replace(Regex("""\s+"""), " ")
                .trim().trim(',', ';', '-', ':').trim()
            // Un nombre tiene letras y no tiene números (si tiene, no es el nombre).
            if (nombre.length >= 3 && nombre.any { it.isLetter() } && nombre.none { it.isDigit() }) return nombre
        }
        return ""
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
    //  Estructura del informe
    // ---------------------------------------------------------------------

    private val patronEncabezado = Regex(
        """^(.*?)\s*\bResultado(?:\s+Unidad)?(?:\s+Intervalo\s+de\s+Referencia)?$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Si la línea es el encabezado "Resultado  Unidad  Intervalo de Referencia",
     * devuelve el nombre del análisis que venga en la misma línea ("" si no viene).
     * Si no es un encabezado, devuelve null.
     */
    private fun encabezadoDeColumnas(linea: String): String? {
        val m = patronEncabezado.find(linea) ?: return null
        val antes = m.groupValues[1].trim()
        return when {
            // Vacío, "Método/Muestra" o algo muy corto (como "cd4"): el nombre está en la línea de arriba.
            antes.length < 5 || esMetodoOMuestra(antes) -> ""
            // "Ver resultado del 26/05/2026" u otras frases no son encabezados.
            antes.endsWith("Ver", ignoreCase = true) || antes.length > 80 -> null
            else -> quitarMetodo(antes)
        }
    }

    /** El nombre del análisis: la línea anterior al encabezado, salteando "Método:" y "Muestra:". */
    private fun nombreDelAnalisis(lineas: List<String>, indiceEncabezado: Int): String {
        var k = indiceEncabezado - 1
        while (k >= 0 && esMetodoOMuestra(lineas[k])) k--
        return if (k >= 0) quitarMetodo(lineas[k]) else "Análisis"
    }

    private fun esMetodoOMuestra(linea: String) =
        Regex("""^(M[ée]todo|Muestra)\s*:""", RegexOption.IGNORE_CASE).containsMatchIn(linea)

    private fun quitarMetodo(texto: String) =
        texto.replace(Regex("""\s*(M[ée]todo|Muestra)\s*:.*$""", RegexOption.IGNORE_CASE), "").trim()

    private fun esFinDeAnalisis(linea: String) = Regex(
        """^(Validado por|Liberado por|Es copia fiel|El resultado de las pruebas|P[áa]gina\s+\d|Hospital Interzonal)""",
        RegexOption.IGNORE_CASE
    ).containsMatchIn(linea)

    // ---------------------------------------------------------------------
    //  Renglones de un análisis
    // ---------------------------------------------------------------------

    private class Fila(
        var determinacion: String,
        var resultado: String,
        val unidad: String,
        var referencia: String,
        var interpretacion: String = ""
    )

    private fun leerAnalisis(analisis: String, cuerpo: List<String>): List<Determinacion> {
        val filas = mutableListOf<Fila>()
        var nombrePendiente = ""
        var enInterpretacion = false

        for (linea in cuerpo) {
            val ultima = filas.lastOrNull()

            when {
                esMetodoOMuestra(linea) -> Unit

                // "Interpretación" sola: lo que sigue son notas del resultado anterior.
                Regex("""^Interpretaci[oó]n\s*:?$""", RegexOption.IGNORE_CASE).matches(linea) ->
                    enInterpretacion = true

                // "Rango de Cuantificación 20 - 10000000 copias/ml"
                linea.startsWith("Rango de", ignoreCase = true) -> ultima?.let {
                    val desdeNumero = linea.indexOfFirst { c -> c.isDigit() }
                    val rango = if (desdeNumero >= 0) linea.substring(desdeNumero).trim() else linea
                    if (it.referencia.isEmpty()) it.referencia = rango
                    else it.interpretacion = unir(it.interpretacion, linea, " | ")
                }

                // "Negativo: < 20 U/ml", "No reactivo: < 1.00", "<14: No detectable"
                esNota(linea) -> ultima?.let {
                    if (enInterpretacion || it.referencia.isNotEmpty()) it.interpretacion = unir(it.interpretacion, linea, " | ")
                    else it.referencia = linea
                }

                // Resultado que sigue en el renglón de abajo: "No realizado. Ver / resultado del / 26/05/2026."
                ultima != null && resultadoIncompleto(ultima.resultado) && partirRenglon(linea) == null ->
                    ultima.resultado = unir(ultima.resultado, linea)

                else -> {
                    val partes = partirRenglon(linea)
                    if (partes == null) {
                        // Sin resultado: es la continuación del nombre ("PARCIAL", "TÍTULO"...).
                        if (ultima != null) ultima.determinacion = unir(ultima.determinacion, linea)
                        else nombrePendiente = unir(nombrePendiente, linea)
                    } else {
                        val nombre = unir(nombrePendiente, partes.nombre).ifEmpty { analisis }
                        nombrePendiente = ""
                        enInterpretacion = false
                        filas.add(Fila(nombre, partes.resultado, partes.unidad, partes.referencia))
                    }
                }
            }
        }

        return filas.map {
            Determinacion("", analisis, it.determinacion, it.resultado, it.unidad, it.referencia, it.interpretacion)
        }
    }

    private fun unir(a: String, b: String, separador: String = " ") =
        listOf(a, b).filter { it.isNotBlank() }.joinToString(separador).trim()

    private fun resultadoIncompleto(resultado: String) =
        resultado.startsWith("No realizado", ignoreCase = true) && !resultado.endsWith(".") ||
            resultado.endsWith("Ver", ignoreCase = true) ||
            resultado.endsWith("del", ignoreCase = true)

    /** Notas de referencia que van debajo del resultado. */
    private fun esNota(linea: String): Boolean =
        Regex(
            """^(Negativ[oa]|Positiv[oa]|No\s+reactiv[oa]|Reactiv[oa]|Indeterminad[oa]|Borderline|Dudoso)\s*[:;]?\s*([<>≤≥=]|Menor|Mayor|Hasta|Inferior|Superior)""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(linea) ||
            Regex("""^[<>≤≥]=?\s*\d+(?:[.,]\d+)?\s*:""").containsMatchIn(linea)

    private class Partes(val nombre: String, val resultado: String, val unidad: String, val referencia: String)

    // Resultados escritos con palabras.
    private val patronResultadoPalabra = Regex(
        """(?<![\p{L}])(No\s+realizado.*|No\s+reactiv[oa]|No\s+detectable|Indetectable|Detectable|Reactiv[oa]|Negativ[oa]|Positiv[oa]|Indeterminad[oa]|Ausencia|Presencia)(?![\p{L}])""",
        RegexOption.IGNORE_CASE
    )

    // Título de dilución: 1:80, 1:160...
    private val patronTitulo = Regex("""(?<![\d:])1\s*:\s*\d+(?![\d:])""")

    // Números, con < o > adelante si los hay. No toma números pegados a letras (JO1) ni fechas.
    private val patronNumero = Regex("""(?<![\p{L}\d.,/:\-])(?:[<>≤≥]=?\s*)?\d+(?:[.,]\d+)?(?![\p{L}\d/:])""")

    // Unidades: %, seg., o cualquier cosa con "/" (U/ml, ng/ml, GPL-U/ml, S/CO, COPIAS / ml).
    private val patronUnidad = Regex(
        """^\s*(%|seg\.?|segundos|[\p{L}µμ][\p{L}µμ0-9\-.]*\s*/\s*[\p{L}µμ0-9]+)""",
        RegexOption.IGNORE_CASE
    )

    // Lo que puede venir después de un número cuando no hay unidad: el intervalo de referencia.
    private val patronInicioReferencia = Regex(
        """^\s*($|[-–]?\s*\d|Hasta|Menor|Mayor|Inferior|Superior|Negativ|Positiv|<|>)""",
        RegexOption.IGNORE_CASE
    )

    /** Separa un renglón en nombre / resultado / unidad / referencia. Null si no tiene resultado. */
    private fun partirRenglon(linea: String): Partes? {
        // "INTERPRETACION FINAL Se observa débil presencia de anticoagulante lúpico."
        Regex("""^(INTERPRETACI[OÓ]N(?:\s+FINAL)?)\s*:?\s+(.+)$""", RegexOption.IGNORE_CASE).find(linea)?.let {
            return Partes(it.groupValues[1].trim(), it.groupValues[2].trim(), "", "")
        }

        // FAN: "FLUORESCENCIA NUCLEAR - PATRÓN Granular fino (AC-4)"
        Regex(
            """^(FLUORESCENCIA\s+\S+\s*-\s*(?:T[IÍ]TULO|PATR[OÓ]N))\s+(.+)$""",
            RegexOption.IGNORE_CASE
        ).find(linea)?.let {
            return Partes(it.groupValues[1].trim(), it.groupValues[2].trim(), "", "")
        }

        // 1º resultados con palabras, 2º títulos (1:160), 3º números.
        val encontrado = patronResultadoPalabra.find(linea)
            ?: patronTitulo.find(linea)
            ?: patronNumero.findAll(linea).firstOrNull { candidato ->
                val despues = linea.substring(candidato.range.last + 1)
                patronUnidad.containsMatchIn(despues) || patronInicioReferencia.containsMatchIn(despues)
            }
            ?: return null

        val nombre = linea.substring(0, encontrado.range.first).trim().trimEnd(':').trim()
        var resultado = encontrado.value.trim()
        var resto = linea.substring(encontrado.range.last + 1)

        // "No realizado. Ver S/CO": la unidad quedó pegada al final del texto.
        if (resultado.startsWith("No realizado", ignoreCase = true)) {
            val unidadAlFinal = Regex("""\s+(\S+/\S+)$""").find(resultado)
            if (unidadAlFinal != null) {
                resto = unidadAlFinal.groupValues[1]
                resultado = resultado.substring(0, unidadAlFinal.range.first).trim()
            } else {
                resto = ""
            }
        }

        val unidad = patronUnidad.find(resto)?.groupValues?.get(1)?.trim().orEmpty()
        val referencia = (if (unidad.isNotEmpty()) resto.substring(patronUnidad.find(resto)!!.range.last + 1) else resto)
            .trim()

        return Partes(nombre, resultado, unidad, referencia)
    }
}
