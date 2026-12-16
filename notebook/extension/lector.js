/**
 * Lee el texto de un informe de laboratorio del HIGA (ya extraído del PDF, un renglón
 * del PDF por línea) y devuelve cada determinación como una fila de la planilla.
 *
 * Es la misma lógica que LectorInforme.kt de la app de Android (mismas reglas, mismo
 * resultado), pasada a JavaScript para la versión de notebook.
 */
(function (global) {
  'use strict';

  const VER_PDF = 'VER PDF';
  const NBSP = / /g;

  function lineas(texto) { return texto.split(/\r\n|\r|\n/); }
  function unir(a, b, separador = ' ') {
    return [a, b].filter((x) => x.trim() !== '').join(separador).trim();
  }

  // ---------------------------------------------------------------------
  //  Informe completo
  // ---------------------------------------------------------------------

  function leer(texto) {
    const fechaIngreso = leerFechaIngreso(texto);
    const ls = lineas(texto)
      .map((l) => l.replace(NBSP, ' ').replace(/\s+/g, ' ').trim())
      .filter((l) => l !== '');

    const filas = [];
    let i = 0;
    while (i < ls.length) {
      const encabezado = encabezadoDeColumnas(ls[i]);
      if (encabezado === null) { i++; continue; }

      const analisis = encabezado || nombreDelAnalisis(ls, i);

      // El análisis sigue hasta "Validado por", el pie de página o el próximo encabezado.
      const cuerpo = [];
      let j = i + 1;
      while (j < ls.length && !esFinDeAnalisis(ls[j]) && encabezadoDeColumnas(ls[j]) === null) {
        cuerpo.push(ls[j]);
        j++;
      }
      // Si terminó porque empieza otro análisis, el nombre de ese análisis no es parte de este.
      if (j < ls.length && encabezadoDeColumnas(ls[j]) !== null) {
        while (cuerpo.length && (esMetodoOMuestra(cuerpo[cuerpo.length - 1]) ||
            cuerpo[cuerpo.length - 1] === nombreDelAnalisis(ls, j))) {
          cuerpo.pop();
        }
      }

      const leidas = leerAnalisis(analisis, cuerpo);
      if (leidas.length === 0) {
        filas.push(det(fechaIngreso, analisis, analisis, VER_PDF, '', ''));
      } else {
        leidas.forEach((d) => filas.push(Object.assign({}, d, { fechaIngreso })));
      }
      i = j;
    }

    if (filas.length === 0) filas.push(det(fechaIngreso, 'Informe', 'Informe', VER_PDF, '', ''));
    return filas;
  }

  function det(fechaIngreso, analisis, determinacion, resultado, unidad, referencia, interpretacion = '') {
    return { fechaIngreso, analisis, determinacion, resultado, unidad, referencia, interpretacion };
  }

  // ---------------------------------------------------------------------
  //  Paciente (apellido y nombre)
  // ---------------------------------------------------------------------

  const rotuloPaciente = new RegExp(
    String.raw`^\s*(?:Paciente|Apellidos?\s*(?:y|,)\s*Nombres?|Nombres?\s*(?:y|,)\s*Apellidos?|Nombres?)\s*:?\s+|` +
    String.raw`(?:Paciente|Apellidos?\s*(?:y|,)\s*Nombres?|Nombres?\s*(?:y|,)\s*Apellidos?|Nombre)\s*:\s*`,
    'iu');

  const siguienteDato = new RegExp(
    String.raw`\s(?:DNI|D\.\s?N\.\s?I|Documento|Doc\.|Tipo\s+Doc|H\.?\s?C\.?\b|Historia|Edad|Sexo|Identificaci[oó]n|Fecha|F\.\s?Nac|Nac\.|Nro|N[°º]|Protocolo|Orden|Servicio|M[ée]dico|Solicitante|Obra\s+Social|Cobertura|Procedencia|Origen)\b`,
    'iu');

  function recortar(texto, caracteres) {
    let a = 0, b = texto.length;
    while (a < b && caracteres.includes(texto[a])) a++;
    while (b > a && caracteres.includes(texto[b - 1])) b--;
    return texto.slice(a, b);
  }

  function leerPaciente(texto) {
    for (const linea of lineas(texto.replace(NBSP, ' '))) {
      const rotulo = rotuloPaciente.exec(linea);
      if (!rotulo) continue;
      // (Con un espacio adelante, para cortar también si el nombre está vacío: "Nombre Sexo F".)
      let nombre = ' ' + linea.slice(rotulo.index + rotulo[0].length);
      const siguiente = siguienteDato.exec(nombre);
      if (siguiente) nombre = nombre.slice(0, siguiente.index);
      nombre = nombre.replace(/^ +/, '');
      nombre = nombre.split('\t')[0].replace(/\s+/g, ' ').trim();
      nombre = recortar(nombre, ',;-:').trim();
      if (nombre.length >= 3 && /\p{L}/u.test(nombre) && !/\p{Nd}/u.test(nombre)) return nombre;
    }
    return '';
  }

  // ---------------------------------------------------------------------
  //  Fecha de ingreso
  // ---------------------------------------------------------------------

  function leerFechaIngreso(texto) {
    const fechaHora = String.raw`\d{1,2}/\d{1,2}/\d{4}\s+\d{1,2}:\d{2}(?!:\d)`;
    const plano = texto.replace(NBSP, ' ');
    const conEtiqueta = new RegExp(
      String.raw`F\s*e\s*c\s*h\s*a\s*(?:de\s*)?I\s*n\s*g\s*r\s*e\s*s\s*o[\s\S]{0,400}?(` + fechaHora + ')', 'iu').exec(plano);
    const encontrada = conEtiqueta ? conEtiqueta[1] : ((new RegExp(fechaHora, 'u').exec(plano) || [''])[0]);
    return encontrada.replace(/\s+/g, ' ').trim();
  }

  // ---------------------------------------------------------------------
  //  Estructura del informe
  // ---------------------------------------------------------------------

  const patronEncabezado = /^(.*?)\s*\bResultado(?:\s+Unidad)?(?:\s+Intervalo\s+de\s+Referencia)?$/iu;

  function encabezadoDeColumnas(linea) {
    const m = patronEncabezado.exec(linea);
    if (!m) return null;
    const antes = m[1].trim();
    if (antes.length < 5 || esMetodoOMuestra(antes)) return '';
    if (antes.toLowerCase().endsWith('ver') || antes.length > 80) return null;
    return quitarMetodo(antes);
  }

  function nombreDelAnalisis(ls, indiceEncabezado) {
    let k = indiceEncabezado - 1;
    while (k >= 0 && esMetodoOMuestra(ls[k])) k--;
    return k >= 0 ? quitarMetodo(ls[k]) : 'Análisis';
  }

  function esMetodoOMuestra(linea) { return /^(M[ée]todo|Muestra)\s*:/iu.test(linea); }
  function quitarMetodo(texto) { return texto.replace(/\s*(M[ée]todo|Muestra)\s*:.*$/iu, '').trim(); }
  function esFinDeAnalisis(linea) {
    return /^(Validado por|Liberado por|Es copia fiel|El resultado de las pruebas|P[áa]gina\s+\d|Hospital Interzonal)/iu.test(linea);
  }

  // ---------------------------------------------------------------------
  //  Renglones de un análisis
  // ---------------------------------------------------------------------

  function leerAnalisis(analisis, cuerpo) {
    const filas = [];
    let nombrePendiente = '';
    let enInterpretacion = false;

    for (const linea of cuerpo) {
      const ultima = filas.length ? filas[filas.length - 1] : null;

      if (esMetodoOMuestra(linea)) {
        // nada
      } else if (/^Interpretaci[oó]n\s*:?$/iu.test(linea)) {
        enInterpretacion = true;
      } else if (linea.toLowerCase().startsWith('rango de')) {
        if (ultima) {
          const desdeNumero = linea.search(/\p{Nd}/u);
          const rango = desdeNumero >= 0 ? linea.slice(desdeNumero).trim() : linea;
          if (ultima.referencia === '') ultima.referencia = rango;
          else ultima.interpretacion = unir(ultima.interpretacion, linea, ' | ');
        }
      } else if (esNota(linea)) {
        if (ultima) {
          if (enInterpretacion || ultima.referencia !== '') ultima.interpretacion = unir(ultima.interpretacion, linea, ' | ');
          else ultima.referencia = linea;
        }
      } else if (ultima && resultadoIncompleto(ultima.resultado) && partirRenglon(linea) === null) {
        ultima.resultado = unir(ultima.resultado, linea);
      } else {
        const partes = partirRenglon(linea);
        if (partes === null) {
          if (ultima) ultima.determinacion = unir(ultima.determinacion, linea);
          else nombrePendiente = unir(nombrePendiente, linea);
        } else {
          const nombre = unir(nombrePendiente, partes.nombre) || analisis;
          nombrePendiente = '';
          enInterpretacion = false;
          filas.push({ determinacion: nombre, resultado: partes.resultado, unidad: partes.unidad,
            referencia: partes.referencia, interpretacion: '' });
        }
      }
    }
    return filas.map((f) => det('', analisis, f.determinacion, f.resultado, f.unidad, f.referencia, f.interpretacion));
  }

  function resultadoIncompleto(r) {
    const minus = r.toLowerCase();
    return (minus.startsWith('no realizado') && !r.endsWith('.')) || minus.endsWith('ver') || minus.endsWith('del');
  }

  function esNota(linea) {
    return /^(Negativ[oa]|Positiv[oa]|No\s+reactiv[oa]|Reactiv[oa]|Indeterminad[oa]|Borderline|Dudoso)\s*[:;]?\s*([<>≤≥=]|Menor|Mayor|Hasta|Inferior|Superior)/iu.test(linea) ||
      /^[<>≤≥]=?\s*\d+(?:[.,]\d+)?\s*:/u.test(linea);
  }

  const patronResultadoPalabra = /(?<![\p{L}])(No\s+realizado.*|No\s+reactiv[oa]|No\s+detectable|Indetectable|Detectable|Reactiv[oa]|Negativ[oa]|Positiv[oa]|Indeterminad[oa]|Ausencia|Presencia)(?![\p{L}])/iu;
  const patronTitulo = /(?<![\d:])1\s*:\s*\d+(?![\d:])/u;
  const patronNumero = /(?<![\p{L}\d.,/:\-])(?:[<>≤≥]=?\s*)?\d+(?:[.,]\d+)?(?![\p{L}\d/:])/gu;
  const patronUnidad = /^\s*(%|seg\.?|segundos|[\p{L}µμ][\p{L}µμ0-9\-.]*\s*\/\s*[\p{L}µμ0-9]+)/iu;
  const patronInicioReferencia = /^\s*($|[-–]?\s*\d|Hasta|Menor|Mayor|Inferior|Superior|Negativ|Positiv|<|>)/iu;

  function partirRenglon(linea) {
    let m = /^(INTERPRETACI[OÓ]N(?:\s+FINAL)?)\s*:?\s+(.+)$/iu.exec(linea);
    if (m) return { nombre: m[1].trim(), resultado: m[2].trim(), unidad: '', referencia: '' };

    m = /^(FLUORESCENCIA\s+\S+\s*-\s*(?:T[IÍ]TULO|PATR[OÓ]N))\s+(.+)$/iu.exec(linea);
    if (m) return { nombre: m[1].trim(), resultado: m[2].trim(), unidad: '', referencia: '' };

    let encontrado = patronResultadoPalabra.exec(linea) || patronTitulo.exec(linea);
    if (!encontrado) {
      for (const candidato of linea.matchAll(patronNumero)) {
        const despues = linea.slice(candidato.index + candidato[0].length);
        if (patronUnidad.test(despues) || patronInicioReferencia.test(despues)) { encontrado = candidato; break; }
      }
    }
    if (!encontrado) return null;

    const inicio = encontrado.index;
    const fin = encontrado.index + encontrado[0].length;
    const nombre = linea.slice(0, inicio).trim().replace(/:+$/, '').trim();
    let resultado = encontrado[0].trim();
    let resto = linea.slice(fin);

    if (resultado.toLowerCase().startsWith('no realizado')) {
      const unidadAlFinal = /\s+(\S+\/\S+)$/u.exec(resultado);
      if (unidadAlFinal) {
        resto = unidadAlFinal[1];
        resultado = resultado.slice(0, unidadAlFinal.index).trim();
      } else {
        resto = '';
      }
    }

    const u = patronUnidad.exec(resto);
    const unidad = u ? u[1].trim() : '';
    const referencia = (u ? resto.slice(u.index + u[0].length) : resto).trim();
    return { nombre, resultado, unidad, referencia };
  }

  const LectorInforme = { leer, leerPaciente, leerFechaIngreso, VER_PDF };
  if (typeof module !== 'undefined' && module.exports) module.exports = LectorInforme;
  else global.LectorInforme = LectorInforme;
})(typeof window !== 'undefined' ? window : globalThis);
