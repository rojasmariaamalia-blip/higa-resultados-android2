/**
 * HIGA Resultados — conexión entre la hoja "Resultados pendientes" y la app.
 *
 * Qué hace (lo usa la app en la revisión diaria de lunes a viernes a las 6):
 *  - Le pasa a la app los DNI pendientes de la pestaña "Hoja 1" (columnas dni y fecha).
 *  - Pasa a la pestaña "Completos" los DNI que ya tienen todos sus resultados,
 *    con el apellido y nombre y la fecha en que se completaron.
 *  - Guarda la planilla del día en la carpeta "HIGA Resultados" de Drive y la manda por mail.
 *
 * Se instala una sola vez: ver el archivo INSTALAR.md.
 * La app se vincula sola la primera vez que se conecta; para desvincularla:
 * menú HIGA > Desvincular la app.
 */

const HOJA_PENDIENTES = 'Hoja 1';
const HOJA_COMPLETOS = 'Completos';
const CARPETA = 'HIGA Resultados';
const TIPO_XLSX = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';

// ---------------------------------------------------------------------------
//  Menú de la hoja
// ---------------------------------------------------------------------------

function onOpen() {
  SpreadsheetApp.getUi()
    .createMenu('HIGA')
    .addItem('Ver estado de la conexión', 'verEstado')
    .addItem('Desvincular la app', 'desvincular')
    .addToUi();
}

function verEstado() {
  const vinculada = !!PropertiesService.getScriptProperties().getProperty('CLAVE');
  SpreadsheetApp.getUi().alert(vinculada
    ? 'La app está vinculada con esta hoja.'
    : 'Todavía no hay ninguna app vinculada. Se vincula sola al guardar el enlace en "Revisión diaria".');
}

function desvincular() {
  PropertiesService.getScriptProperties().deleteProperty('CLAVE');
  SpreadsheetApp.getUi().alert('Listo: la app quedó desvinculada. Para volver a vincularla, guardá otra vez el enlace en la app.');
}

// ---------------------------------------------------------------------------
//  Pedidos de la app
// ---------------------------------------------------------------------------

/** GET: ?accion=vincular  o  ?accion=pendientes&k=CLAVE */
function doGet(e) {
  const p = (e && e.parameter) || {};
  try {
    if (p.accion === 'vincular') return responder_(vincular_(p.k));
    if (!claveCorrecta_(p.k)) return responder_({ok: false, error: 'La app no está vinculada con esta hoja.'});
    if (p.accion === 'pendientes') return responder_({ok: true, pendientes: leerPendientes_()});
    return responder_({ok: false, error: 'Pedido desconocido.'});
  } catch (err) {
    return responder_({ok: false, error: String(err)});
  }
}

/**
 * POST (JSON): {k, completos: [{dni, paciente}], archivo: {nombre, base64} | null,
 *               mail, asunto, texto}
 */
function doPost(e) {
  try {
    const datos = JSON.parse(e.postData.contents);
    if (!claveCorrecta_(datos.k)) return responder_({ok: false, error: 'La app no está vinculada con esta hoja.'});

    const candado = LockService.getScriptLock();
    candado.waitLock(30000);
    let movidos = 0;
    try {
      movidos = moverCompletos_(datos.completos || []);
    } finally {
      candado.releaseLock();
    }

    let enlaceArchivo = '';
    const adjuntos = [];
    if (datos.archivo && datos.archivo.base64) {
      const archivo = Utilities.newBlob(Utilities.base64Decode(datos.archivo.base64), TIPO_XLSX, datos.archivo.nombre);
      enlaceArchivo = carpeta_().createFile(archivo).getUrl();
      adjuntos.push(archivo);
    }

    let mailEnviado = false;
    if (datos.mail) {
      const texto = (datos.texto || '') + (enlaceArchivo ? '\n\nCopia en Drive: ' + enlaceArchivo : '');
      MailApp.sendEmail({to: datos.mail, subject: datos.asunto || 'Resultados HIGA', body: texto, attachments: adjuntos});
      mailEnviado = true;
    }

    return responder_({ok: true, movidos: movidos, mail: mailEnviado, archivo: enlaceArchivo});
  } catch (err) {
    return responder_({ok: false, error: String(err)});
  }
}

// ---------------------------------------------------------------------------
//  Vinculación: la primera app que se conecta recibe una clave; las demás no.
// ---------------------------------------------------------------------------

function vincular_(claveDeLaApp) {
  const props = PropertiesService.getScriptProperties();
  const actual = props.getProperty('CLAVE');
  if (!actual) {
    const nueva = Utilities.getUuid().replace(/-/g, '') + Utilities.getUuid().replace(/-/g, '');
    props.setProperty('CLAVE', nueva);
    return {ok: true, clave: nueva};
  }
  if (claveDeLaApp && claveDeLaApp === actual) return {ok: true, clave: actual};
  return {ok: false, error: 'Esta hoja ya está vinculada con otra app. Para cambiarla: en la hoja, menú HIGA > Desvincular la app.'};
}

function claveCorrecta_(clave) {
  const actual = PropertiesService.getScriptProperties().getProperty('CLAVE');
  return !!actual && clave === actual;
}

// ---------------------------------------------------------------------------
//  Hoja
// ---------------------------------------------------------------------------

function hojaPendientes_() {
  const libro = SpreadsheetApp.getActiveSpreadsheet();
  return libro.getSheetByName(HOJA_PENDIENTES) ||
    libro.getSheets().filter(function(h) { return h.getName() !== HOJA_COMPLETOS; })[0];
}

function soloDigitos_(valor) {
  return String(valor === null || valor === undefined ? '' : valor).replace(/\D/g, '');
}

/** La fecha de la hoja como dd/mm/aaaa (venga como fecha o como texto). */
function fechaTexto_(valor) {
  if (valor instanceof Date) {
    return Utilities.formatDate(valor, SpreadsheetApp.getActiveSpreadsheet().getSpreadsheetTimeZone(), 'dd/MM/yyyy');
  }
  return String(valor || '').trim();
}

/** Los DNI pendientes con su fecha (desde cuándo buscar). Saltea renglones vacíos y el encabezado. */
function leerPendientes_() {
  const valores = hojaPendientes_().getDataRange().getValues();
  const pendientes = [];
  for (let i = 1; i < valores.length; i++) {
    const dni = soloDigitos_(valores[i][0]);
    if (dni.length < 7 || dni.length > 8) continue;
    pendientes.push({dni: dni, fecha: fechaTexto_(valores[i][1])});
  }
  return pendientes;
}

/** Pasa los DNI completos a la pestaña "Completos" y los saca de la de pendientes. */
function moverCompletos_(completos) {
  if (!completos.length) return 0;
  const libro = SpreadsheetApp.getActiveSpreadsheet();
  const hoja = hojaPendientes_();

  let hojaCompletos = libro.getSheetByName(HOJA_COMPLETOS);
  if (!hojaCompletos) {
    hojaCompletos = libro.insertSheet(HOJA_COMPLETOS);
    hojaCompletos.appendRow(['dni', 'fecha', 'apellido y nombre', 'completado el']);
    hojaCompletos.getRange('A1:D1').setFontWeight('bold');
  }

  const porDni = {};
  completos.forEach(function(c) { porDni[soloDigitos_(c.dni)] = c; });

  const valores = hoja.getDataRange().getValues();
  const hoy = new Date();
  const paraMover = [];
  // De abajo hacia arriba, para que borrar una fila no corra las demás.
  for (let i = valores.length - 1; i >= 1; i--) {
    const c = porDni[soloDigitos_(valores[i][0])];
    if (!c) continue;
    paraMover.unshift([valores[i][0], valores[i][1], c.paciente || '', hoy]);
    hoja.deleteRow(i + 1);
  }
  paraMover.forEach(function(fila) { hojaCompletos.appendRow(fila); });
  if (paraMover.length) {
    hojaCompletos.getRange(2, 2, hojaCompletos.getLastRow() - 1, 1).setNumberFormat('dd/mm/yyyy');
    hojaCompletos.getRange(2, 4, hojaCompletos.getLastRow() - 1, 1).setNumberFormat('dd/mm/yyyy hh:mm');
  }
  return paraMover.length;
}

function carpeta_() {
  const existentes = DriveApp.getFoldersByName(CARPETA);
  return existentes.hasNext() ? existentes.next() : DriveApp.createFolder(CARPETA);
}

function responder_(objeto) {
  return ContentService.createTextOutput(JSON.stringify(objeto)).setMimeType(ContentService.MimeType.JSON);
}
