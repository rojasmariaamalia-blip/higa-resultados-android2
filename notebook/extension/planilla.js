/**
 * La planilla de Excel (.xlsx) de cada tanda: mismas columnas, mismo orden y mismo
 * formato que la de la app de Android (ArchivoResultados.kt + PlanillaExcel.kt).
 */
(function (global) {
  'use strict';

  const TIPO = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';
  const ENCABEZADOS = ['DNI', 'Apellido y nombre', 'Fecha de ingreso', 'Análisis', 'Determinación',
    'Resultado', 'Unidad', 'Intervalo de referencia', 'Interpretación'];
  const ANCHOS = [11, 30, 17, 30, 34, 16, 11, 24, 50];
  // DNI, nombre, fecha y resultado van siempre como texto ("1:160" no es una hora, "11.0" no es 11).
  const COLUMNAS_TEXTO = new Set([0, 1, 2, 5]);

  function dos(n) { return String(n).padStart(2, '0'); }

  /** resultados_higa_12-12-2026_15-30.xlsx */
  function nombreNuevo(fecha = new Date()) {
    return 'resultados_higa_' + dos(fecha.getDate()) + '-' + dos(fecha.getMonth() + 1) + '-' + fecha.getFullYear() +
      '_' + dos(fecha.getHours()) + '-' + dos(fecha.getMinutes()) + '.xlsx';
  }

  /** filas: [{dni, paciente, d: {fechaIngreso, analisis, ...}}] → filas de texto ordenadas por DNI y fecha. */
  function armarFilas(filas) {
    const nombrePorDni = {};
    filas.forEach((f) => { if (f.paciente.trim()) nombrePorDni[f.dni] = f.paciente; });
    const comparar = (a, b) => (a < b ? -1 : a > b ? 1 : 0);
    return filas.slice()
      .sort((a, b) => comparar(a.dni, b.dni) || comparar(a.d.fechaIngreso, b.d.fechaIngreso) || comparar(a.d.analisis, b.d.analisis))
      .map((f) => [
        f.dni,
        f.paciente.trim() ? f.paciente : (nombrePorDni[f.dni] || 'SIN DATO'),
        f.d.fechaIngreso || 'SIN DATO',
        f.d.analisis, f.d.determinacion, f.d.resultado, f.d.unidad, f.d.referencia, f.d.interpretacion
      ].map((v) => String(v).replace(/[\r\n]/g, ' ').trim()));
  }

  function xml(texto) {
    return String(texto).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;')
      .replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F]/g, '');
  }

  function columna(i) {
    let n = i + 1, s = '';
    while (n > 0) { const r = (n - 1) % 26; s = String.fromCharCode(65 + r) + s; n = Math.floor((n - 1) / 26); }
    return s;
  }

  function hoja(filas) {
    let x = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n' +
      '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">\n' +
      '<sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>\n<cols>';
    ANCHOS.forEach((a, i) => { x += `<col min="${i + 1}" max="${i + 1}" width="${a}" customWidth="1"/>`; });
    x += '</cols><sheetData>';
    const fila = (numero, valores, estilo) => {
      x += `<row r="${numero}">`;
      valores.forEach((v, col) => {
        const ref = columna(col) + numero;
        if (estilo === 0 && !COLUMNAS_TEXTO.has(col) && /^-?\d+(\.\d+)?$/.test(v)) x += `<c r="${ref}"><v>${v}</v></c>`;
        else x += `<c r="${ref}" t="inlineStr" s="${estilo}"><is><t xml:space="preserve">${xml(v)}</t></is></c>`;
      });
      x += '</row>';
    };
    fila(1, ENCABEZADOS, 1);
    filas.forEach((v, i) => fila(i + 2, v, 0));
    return x + '</sheetData></worksheet>';
  }

  const ARCHIVOS_FIJOS = {
    '[Content_Types].xml': '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">\n<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>\n<Default Extension="xml" ContentType="application/xml"/>\n<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>\n<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>\n<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>\n</Types>',
    '_rels/.rels': '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">\n<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>\n</Relationships>',
    'xl/workbook.xml': '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">\n<sheets><sheet name="Resultados HIGA" sheetId="1" r:id="rId1"/></sheets>\n</workbook>',
    'xl/_rels/workbook.xml.rels': '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">\n<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>\n<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>\n</Relationships>',
    'xl/styles.xml': '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">\n<fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts>\n<fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFE7E6F2"/><bgColor indexed="64"/></patternFill></fill></fills>\n<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>\n<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>\n<cellXfs count="2"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/></cellXfs>\n<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>\n</styleSheet>'
  };

  // ---- ZIP sin compresión (suficiente para Excel) ----
  const TABLA_CRC = (() => {
    const t = new Uint32Array(256);
    for (let n = 0; n < 256; n++) {
      let c = n;
      for (let k = 0; k < 8; k++) c = c & 1 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1;
      t[n] = c >>> 0;
    }
    return t;
  })();
  function crc32(datos) {
    let c = 0xFFFFFFFF;
    for (let i = 0; i < datos.length; i++) c = TABLA_CRC[(c ^ datos[i]) & 0xFF] ^ (c >>> 8);
    return (c ^ 0xFFFFFFFF) >>> 0;
  }

  function zip(archivos) {
    const enc = new TextEncoder();
    const partes = [], central = [];
    let offset = 0;
    for (const [nombre, contenido] of archivos) {
      const n = enc.encode(nombre), d = enc.encode(contenido), crc = crc32(d);
      const local = new DataView(new ArrayBuffer(30));
      local.setUint32(0, 0x04034b50, true); local.setUint16(4, 20, true); local.setUint16(6, 0x0800, true);
      local.setUint16(8, 0, true); local.setUint16(10, 0, true); local.setUint16(12, 0x21, true);
      local.setUint32(14, crc, true); local.setUint32(18, d.length, true); local.setUint32(22, d.length, true);
      local.setUint16(26, n.length, true); local.setUint16(28, 0, true);
      partes.push(new Uint8Array(local.buffer), n, d);
      const c = new DataView(new ArrayBuffer(46));
      c.setUint32(0, 0x02014b50, true); c.setUint16(4, 20, true); c.setUint16(6, 20, true); c.setUint16(8, 0x0800, true);
      c.setUint16(10, 0, true); c.setUint16(12, 0, true); c.setUint16(14, 0x21, true);
      c.setUint32(16, crc, true); c.setUint32(20, d.length, true); c.setUint32(24, d.length, true);
      c.setUint16(28, n.length, true); c.setUint32(42, offset, true);
      central.push(new Uint8Array(c.buffer), n);
      offset += 30 + n.length + d.length;
    }
    const tamCentral = central.reduce((s, p) => s + p.length, 0);
    const fin = new DataView(new ArrayBuffer(22));
    fin.setUint32(0, 0x06054b50, true); fin.setUint16(8, archivos.length, true); fin.setUint16(10, archivos.length, true);
    fin.setUint32(12, tamCentral, true); fin.setUint32(16, offset, true);
    const todo = [...partes, ...central, new Uint8Array(fin.buffer)];
    const salida = new Uint8Array(todo.reduce((s, p) => s + p.length, 0));
    let pos = 0;
    todo.forEach((p) => { salida.set(p, pos); pos += p.length; });
    return salida;
  }

  /** Devuelve los bytes del .xlsx con todas las filas. */
  function crear(filas) {
    return zip([...Object.entries(ARCHIVOS_FIJOS), ['xl/worksheets/sheet1.xml', hoja(armarFilas(filas))]]);
  }

  const Planilla = { crear, armarFilas, nombreNuevo, TIPO };
  if (typeof module !== 'undefined' && module.exports) module.exports = Planilla;
  else global.Planilla = Planilla;
})(typeof window !== 'undefined' ? window : globalThis);
