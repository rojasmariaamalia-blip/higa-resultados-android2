/**
 * HIGA Resultados para notebook: el panel que maneja la consulta.
 *
 * Hace lo mismo que la app de Android, en el mismo orden:
 *  1. Para cada DNI busca en la intranet del HIGA (en una ventana aparte).
 *  2. Abre la lista del laboratorio y, en cada orden PLANTA · DERIVACION del CEMA o de un
 *     centro de salud, toca el ícono PDF y después el botón PDF.
 *  3. Lee el informe (sin guardarlo) y suma sus resultados a la planilla.
 *  4. Al terminar guarda la planilla en Descargas y abre el mail.
 *
 * LectorInforme, Planilla, TextoPdf y ScriptsHiga vienen de los otros archivos (ver panel.html).
 */
import * as pdfjs from './lib/pdf.min.mjs';

pdfjs.GlobalWorkerOptions.workerSrc = chrome.runtime.getURL('lib/pdf.worker.min.mjs');

const URL_BUSQUEDA_HIGA =
  'http://higamdp.ddns.net:8070/intranet/higa/index.php?action=laboratorio&subaction=consulta-resultados';
const RUTA_LOGIN = '/intranet/higa/login.php';

const $ = (id) => document.getElementById(id);
const dormir = (ms) => new Promise((r) => setTimeout(r, ms));

// ---------------------------------------------------------------------------
//  Estado
// ---------------------------------------------------------------------------

let urlBusqueda = URL_BUSQUEDA_HIGA;   // se puede cambiar solo para pruebas (storage: urlBusqueda)
let tabTrabajo = null;                  // pestaña donde se navega la intranet
let corriendo = false;
let detenerPedido = false;

let control = new Map();                // dni → {ordenes, leidos, nota, masPaginas, paciente}
let resultados = [];                    // {dni, paciente, d}
let textos = [];                        // {dni, texto} (para revisar la lectura y no sumar dos veces)
let diagnosticos = [];
let nombrePlanilla = '';
let idDescargaPlanilla = null;

// Informes en PDF que pasaron por el navegador durante la consulta.
let candidatos = [];
const cuerpos = new Map();
const descargasPropias = new Set();
const descargasAjenas = new Set();

function nuevoControl() { return { ordenes: -1, leidos: 0, nota: '', masPaginas: false, paciente: '' }; }
function controlDe(dni) {
  if (!control.has(dni)) control.set(dni, nuevoControl());
  return control.get(dni);
}

// ---------------------------------------------------------------------------
//  Pantalla
// ---------------------------------------------------------------------------

function estado(texto, tipo = '') {
  const e = $('estado');
  e.textContent = texto;
  e.className = 'estado' + (tipo ? ' ' + tipo : '');
}

function progreso(hechos, total) {
  $('progreso').hidden = total === 0;
  $('barra').style.width = total ? Math.round((100 * hechos) / total) + '%' : '0';
}

function dos(n) { return String(n).padStart(2, '0'); }
function formatoFecha(d) { return dos(d.getDate()) + '/' + dos(d.getMonth() + 1) + '/' + d.getFullYear(); }

function fechasPorDefecto(soloVacias) {
  const hoy = new Date();
  const antes = new Date(hoy); antes.setMonth(antes.getMonth() - 2);
  if (!soloVacias || !$('desde').value.trim()) $('desde').value = formatoFecha(antes);
  if (!soloVacias || !$('hasta').value.trim()) $('hasta').value = formatoFecha(hoy);
}

/** Mientras se escribe, deja solo números y pone las barras: 101226 → 10/12/26. */
function barrasAutomaticas(campo) {
  campo.addEventListener('input', () => {
    const n = campo.value.replace(/\D/g, '').slice(0, 8);
    let t = '';
    [...n].forEach((c, i) => { if (i === 2 || i === 4) t += '/'; t += c; });
    if (t !== campo.value) campo.value = t;
  });
}

/** dd/mm/aa o dd/mm/aaaa → dd/mm/aaaa. null si está incompleta o no existe. */
function fechaCompleta(escrita) {
  const n = escrita.replace(/\D/g, '');
  let dia, mes, anio;
  if (n.length === 6) [dia, mes, anio] = [n.slice(0, 2), n.slice(2, 4), '20' + n.slice(4, 6)];
  else if (n.length === 8) [dia, mes, anio] = [n.slice(0, 2), n.slice(2, 4), n.slice(4, 8)];
  else return null;
  const d = new Date(+anio, +mes - 1, +dia);
  if (d.getFullYear() !== +anio || d.getMonth() !== +mes - 1 || d.getDate() !== +dia) return null;
  return `${dia}/${mes}/${anio}`;
}
function aFecha(texto) { const [d, m, a] = texto.split('/').map(Number); return new Date(a, m - 1, d); }

function dibujarControl(dniActual = '') {
  const cuerpo = $('control').querySelector('tbody');
  cuerpo.innerHTML = '';
  for (const [dni, c] of control) {
    const { marca, detalle } = renglonControl(c);
    const tr = document.createElement('tr');
    if (dni === dniActual) tr.className = 'actual';
    [dni === dniActual && corriendo ? '⏳' : marca, dni, c.paciente || '',
      c.ordenes < 0 ? '' : String(c.ordenes), String(c.leidos), detalle].forEach((v, i) => {
      const td = document.createElement('td');
      if (i === 0) td.className = 'marca';
      td.textContent = v;
      tr.appendChild(td);
    });
    cuerpo.appendChild(tr);
  }
  $('control').hidden = control.size === 0;
}

// ---------------------------------------------------------------------------
//  Control por DNI (igual que en la app)
// ---------------------------------------------------------------------------

function renglonControl(c) {
  const problemas = [];
  let detalle;
  if (c.ordenes < 0) {
    problemas.push('no se llegó a ver la lista de órdenes');
    detalle = c.leidos > 0 ? `${c.leidos} leída(s)` : '';
  } else if (c.ordenes === 0 && c.leidos === 0) {
    detalle = c.nota || 'sin órdenes del CEMA ni de centro de salud';
  } else if (c.leidos >= c.ordenes) {
    detalle = `${c.ordenes} orden(es) derivada(s), ${c.leidos} leída(s)`;
  } else {
    problemas.push(`faltan ${c.ordenes - c.leidos}`);
    detalle = `${c.leidos} de ${c.ordenes} orden(es) derivada(s) leídas`;
  }
  if (c.masPaginas) problemas.push('la lista tenía más páginas: revisar las otras');
  if (c.nota.startsWith('se frenó')) problemas.push(c.nota);
  return { marca: problemas.length ? '⚠' : '✔', detalle: [detalle, problemas.join(', ')].filter(Boolean).join(' · '), revisar: problemas.length > 0 };
}

function textoControl() {
  let revisar = 0;
  const renglones = [...control].map(([dni, c]) => {
    const r = renglonControl(c);
    if (r.revisar) revisar++;
    return `${r.marca} ${dni}${c.paciente ? ' ' + c.paciente : ''}: ${r.detalle}`;
  });
  return { texto: renglones.join('\n'), revisar };
}

// ---------------------------------------------------------------------------
//  Ventana de la intranet
// ---------------------------------------------------------------------------

async function pestanaTrabajo() {
  if (tabTrabajo !== null) {
    try { return await chrome.tabs.get(tabTrabajo); } catch (_) { tabTrabajo = null; }
  }
  return null;
}

async function abrirIntranet() {
  const tab = await pestanaTrabajo();
  if (tab) {
    await chrome.windows.update(tab.windowId, { focused: true });
    return tab;
  }
  const ancho = Math.round(screen.availWidth / 2);
  const ventana = await chrome.windows.create({
    url: urlBusqueda, type: 'normal', left: screen.availLeft + ancho, top: screen.availTop,
    width: ancho, height: screen.availHeight, focused: true
  });
  tabTrabajo = ventana.tabs[0].id;
  await esperarCarga(tabTrabajo);
  return chrome.tabs.get(tabTrabajo);
}

// Se marca cada vez que la intranet muestra el login (aunque se ingrese enseguida).
let vioLogin = false;
chrome.tabs.onUpdated.addListener((id, cambio) => {
  if (id === tabTrabajo && cambio.url && esLogin(cambio.url)) vioLogin = true;
});

function esLogin(url) {
  try { return new URL(url).pathname.endsWith(RUTA_LOGIN); } catch (_) { return false; }
}

/** Espera a que la pestaña termine de cargar (máximo 40 segundos). */
async function esperarCarga(tabId, maximo = 40000) {
  const inicio = Date.now();
  await dormir(300);
  while (Date.now() - inicio < maximo) {
    let tab;
    try { tab = await chrome.tabs.get(tabId); } catch (_) { throw new Error('Se cerró la ventana de la intranet.'); }
    if (tab.status === 'complete' && tab.url && tab.url !== 'about:blank') return tab;
    await dormir(400);
  }
  return chrome.tabs.get(tabId);
}

async function navegar(url, espera = 1200) {
  await chrome.tabs.update(tabTrabajo, { url });
  const tab = await esperarCarga(tabTrabajo);
  await dormir(espera);
  return tab;
}

/** Ejecuta uno de los ScriptsHiga en la página (o en todos sus recuadros). */
async function ejecutar(tabId, funcion, args = [], todosLosMarcos = false) {
  const resultados = await chrome.scripting.executeScript({
    target: { tabId, allFrames: todosLosMarcos }, world: 'MAIN', func: funcion, args
  });
  return resultados.map((r) => r.result);
}
async function ejecutarUno(funcion, args = []) {
  try { return (await ejecutar(tabTrabajo, funcion, args))[0]; } catch (_) { return null; }
}
function json(texto) { try { return JSON.parse(texto); } catch (_) { return {}; } }

/**
 * Si la intranet pide usuario y contraseña (sesión vencida o recién abierta),
 * espera a que la persona ingrese. Mientras tanto avisa.
 */
async function asegurarSesion() {
  let tab = await chrome.tabs.get(tabTrabajo);
  if (!esLogin(tab.url)) return;
  avisar('Ingresá a la intranet del HIGA', 'La consulta está en pausa: ingresá con tu usuario y contraseña en la ventana de la intranet y sigue sola.');
  await chrome.windows.update(tab.windowId, { focused: true });
  const inicio = Date.now();
  while (Date.now() - inicio < 15 * 60000) {
    if (detenerPedido) throw new Error('Consulta detenida.');
    estado('⏸ En pausa: ingresá con tu usuario y contraseña en la ventana de la intranet. La consulta sigue sola cuando entres.');
    await dormir(2000);
    tab = await chrome.tabs.get(tabTrabajo);
    if (!esLogin(tab.url) && tab.status === 'complete') {
      await dormir(1500);
      return;
    }
  }
  throw new Error('Pasaron 15 minutos sin ingresar a la intranet.');
}

// ---------------------------------------------------------------------------
//  Informes en PDF (los ve pasar el navegador y los vuelve a pedir con la misma sesión)
// ---------------------------------------------------------------------------

function encabezado(detalles, nombre) {
  const h = (detalles.responseHeaders || []).find((x) => x.name.toLowerCase() === nombre);
  return h ? h.value || '' : '';
}

chrome.webRequest.onBeforeRequest.addListener((d) => {
  if (corriendo && d.tabId >= 0 && d.method === 'POST') {
    cuerpos.set(d.requestId, d.requestBody || null);
    if (cuerpos.size > 300) cuerpos.delete(cuerpos.keys().next().value);
  }
}, { urls: ['<all_urls>'] }, ['requestBody']);

chrome.webRequest.onHeadersReceived.addListener((d) => {
  if (!corriendo || d.tabId < 0) return;
  const tipo = encabezado(d, 'content-type').toLowerCase();
  const disposicion = encabezado(d, 'content-disposition').toLowerCase();
  const esPdf = tipo.includes('pdf') || /\.pdf\b/.test(disposicion) ||
    (tipo.includes('octet-stream') && /\.pdf(\?|$)/i.test(d.url));
  if (!esPdf) return;
  candidatos.push({ url: d.url, metodo: d.method, cuerpo: cuerpos.get(d.requestId) || null, tabId: d.tabId, momento: Date.now() });
}, { urls: ['<all_urls>'] }, ['responseHeaders']);

// Las descargas que inicia la página durante la consulta no se guardan: el informe se lee y listo.
chrome.downloads.onCreated.addListener(async (item) => {
  if (descargasPropias.has(item.id) || item.byExtensionId === chrome.runtime.id) return;
  if (!corriendo) return;
  descargasAjenas.add(item.id);
  const url = item.finalUrl || item.url;
  if (url && !candidatos.some((c) => c.url === url)) {
    candidatos.push({ url, metodo: 'GET', cuerpo: null, tabId: null, momento: Date.now() });
  }
  try { await chrome.downloads.cancel(item.id); } catch (_) {}
  limpiarDescarga(item.id);
});
chrome.downloads.onChanged.addListener((cambio) => {
  if (descargasAjenas.has(cambio.id) && cambio.state && cambio.state.current === 'complete') limpiarDescarga(cambio.id);
});
async function limpiarDescarga(id) {
  try {
    const [item] = await chrome.downloads.search({ id });
    if (item && item.state === 'complete' && item.exists) await chrome.downloads.removeFile(id);
    if (item && item.state !== 'in_progress') await chrome.downloads.erase({ id });
  } catch (_) {}
}

function esPdf(bytes) {
  return bytes && bytes.length > 4 && bytes[0] === 0x25 && bytes[1] === 0x50 && bytes[2] === 0x44 && bytes[3] === 0x46;
}

function opcionesPedido(c) {
  const opciones = { credentials: 'include', cache: 'no-store' };
  if (c.metodo === 'POST') {
    opciones.method = 'POST';
    if (c.cuerpo && c.cuerpo.formData) {
      const p = new URLSearchParams();
      Object.entries(c.cuerpo.formData).forEach(([k, vs]) => vs.forEach((v) => p.append(k, v)));
      opciones.body = p;
    } else if (c.cuerpo && c.cuerpo.raw) {
      opciones.body = new Blob(c.cuerpo.raw.filter((r) => r.bytes).map((r) => r.bytes));
    }
  }
  return opciones;
}

// Se ejecuta dentro de la página: pide el PDF con la sesión de la página y lo devuelve en base64.
function bajarEnPagina(url, metodo, cuerpo) {
  return fetch(url, { method: metodo, body: cuerpo || undefined, credentials: 'include',
    headers: cuerpo ? { 'Content-Type': 'application/x-www-form-urlencoded' } : undefined })
    .then((r) => r.arrayBuffer())
    .then((b) => {
      const bytes = new Uint8Array(b);
      let s = '';
      for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
      return btoa(s);
    })
    .catch(() => '');
}

async function bajarPdf(c) {
  try {
    const r = await fetch(c.url, opcionesPedido(c));
    const bytes = new Uint8Array(await r.arrayBuffer());
    if (esPdf(bytes)) return bytes;
  } catch (_) {}
  // Si desde la extensión no se pudo, lo pide la misma página de la intranet.
  const cuerpoTexto = c.metodo === 'POST' && c.cuerpo && c.cuerpo.formData
    ? new URLSearchParams(Object.entries(c.cuerpo.formData).flatMap(([k, vs]) => vs.map((v) => [k, v]))).toString() : '';
  for (const tabId of [c.tabId, tabTrabajo].filter((x) => x !== null && x !== undefined)) {
    try {
      const [b64] = await ejecutar(tabId, bajarEnPagina, [c.url, c.metodo === 'POST' ? 'POST' : 'GET', cuerpoTexto]);
      if (b64) {
        const bytes = Uint8Array.from(atob(b64), (ch) => ch.charCodeAt(0));
        if (esPdf(bytes)) return bytes;
      }
    } catch (_) {}
  }
  return null;
}

async function textoDelPdf(bytes) {
  const tarea = pdfjs.getDocument({ data: bytes });
  try {
    const doc = await tarea.promise;
    const paginas = [];
    for (let p = 1; p <= doc.numPages; p++) paginas.push((await (await doc.getPage(p)).getTextContent()).items);
    return TextoPdf.armarTexto(paginas);
  } finally {
    tarea.destroy();
  }
}

function yaSeLeyo(dni, texto) { return textos.some((t) => t.dni === dni && t.texto === texto); }

async function leerInforme(dni, bytes) {
  let texto = '';
  try { texto = await textoDelPdf(bytes); } catch (_) {}
  if (!texto.trim()) return false;
  if (yaSeLeyo(dni, texto)) return true; // el mismo PDF bajado dos veces: no se suma de nuevo
  textos.push({ dni, texto });
  const paciente = LectorInforme.leerPaciente(texto);
  LectorInforme.leer(texto).forEach((d) => resultados.push({ dni, paciente, d }));
  const c = controlDe(dni);
  if (paciente) c.paciente = paciente;
  c.leidos++;
  return true;
}

// ---------------------------------------------------------------------------
//  Consulta de un DNI
// ---------------------------------------------------------------------------

const nuevasAbiertas = new Set();
chrome.tabs.onCreated.addListener((t) => {
  if (corriendo && (t.openerTabId === tabTrabajo || nuevasAbiertas.has(t.openerTabId))) nuevasAbiertas.add(t.id);
});

async function cerrarVentanasDelInforme() {
  for (const id of [...nuevasAbiertas]) {
    try { await chrome.tabs.remove(id); } catch (_) {}
    nuevasAbiertas.delete(id);
  }
}

/** Después de tocar el ícono de la orden: toca PDF y espera el informe. Devuelve los bytes o null. */
async function esperarInforme(desde) {
  let toques = 0, ultimoToque = -99;
  for (let vuelta = 0; vuelta < 28; vuelta++) {
    if (detenerPedido) return null;
    await dormir(vuelta === 0 ? 2500 : 2000);
    const listo = candidatos.find((c) => c.momento >= desde);
    if (listo) {
      await dormir(800);
      const bytes = await bajarPdf(listo);
      candidatos = [];
      return bytes;
    }
    // Toca "PDF" en la ventana del informe (o en la misma página si se abrió adentro). Hasta 3 veces.
    if (toques < 3 && vuelta - ultimoToque >= 4) {
      const nuevas = [...nuevasAbiertas];
      const lugares = nuevas.length ? nuevas : [tabTrabajo];
      for (const id of lugares) {
        let respuestas = [];
        try { respuestas = await ejecutar(id, ScriptsHiga.tocarPdf, [], true); } catch (_) {}
        if (respuestas.some((r) => json(r).estado === 'CLIC')) {
          toques++;
          ultimoToque = vuelta;
          estado(`${textoDni()}: descargando informe…`);
          break;
        }
      }
    }
  }
  return null;
}

let dniEnCurso = '', numeroDni = 0, totalDni = 0;
function textoDni() { return `DNI ${numeroDni} de ${totalDni} (${dniEnCurso})`; }

async function guardarDiagnostico(motivo) {
  let detalle = '';
  try { detalle = (await ejecutar(tabTrabajo, ScriptsHiga.diagnostico))[0]; } catch (_) {}
  const tab = await pestanaTrabajo();
  diagnosticos.push(`DNI ${dniEnCurso}: ${motivo}\nURL: ${tab ? tab.url : ''}\n${detalle}`);
}

async function frenarDni(motivo) {
  controlDe(dniEnCurso).nota = 'se frenó: revisar a mano';
  await guardarDiagnostico(motivo);
  await cerrarVentanasDelInforme();
}

async function consultarDni(dni, desde, hasta) {
  const c = controlDe(dni);
  for (let intento = 0; intento < 3; intento++) {
    if (detenerPedido) return;
    // 1. Página de búsqueda (si la sesión venció, espera a que se ingrese).
    vioLogin = false;
    await navegar(urlBusqueda);
    await asegurarSesion();
    if (!(await chrome.tabs.get(tabTrabajo)).url.includes('consulta-resultados')) await navegar(urlBusqueda);
    vioLogin = false;

    const antes = (await ejecutarUno(ScriptsHiga.leerDireccionLista)) || '';
    await ejecutarUno(ScriptsHiga.buscarDni, [dni, desde, hasta]);
    estado(`${textoDni()}: buscando…`);

    // 2. Espera la lista de órdenes del paciente.
    let lista = '';
    for (let k = 0; k < 12 && !lista; k++) {
      await dormir(k === 0 ? 2500 : 1500);
      if (vioLogin) break;
      const d = (await ejecutarUno(ScriptsHiga.leerDireccionLista)) || '';
      if (/consultaresultadoexterno/i.test(d) && (d !== antes || k >= 4)) lista = d;
    }
    if (vioLogin) { await asegurarSesion(); continue; } // se venció la sesión: vuelve a empezar este DNI
    if (!lista) { await frenarDni('No apareció la lista de análisis.'); return; }

    // 3. Recorre las órdenes.
    let i = 0;
    await navegar(lista, 1500);
    while (!detenerPedido) {
      if (vioLogin) break;
      let r = {};
      for (let intentos = 1; intentos <= 10; intentos++) {
        r = json(await ejecutarUno(ScriptsHiga.tocarOrden, [i, false]));
        if (r.estado === 'CLIC' || r.estado === 'FIN' || r.estado === 'SIN_CEMA') break;
        if (r.estado === 'SIN_ORDENES' && intentos >= 4) break;
        await dormir(1500);
      }
      if (r.masPaginas) c.masPaginas = true;

      if (r.estado === 'SIN_CEMA') { c.ordenes = 0; c.nota = 'sin órdenes del CEMA ni de centro de salud'; return; }
      if (r.estado === 'SIN_ORDENES') { c.ordenes = 0; c.nota = 'sin análisis en esas fechas'; return; }
      if (r.estado === 'FIN') { c.ordenes = r.total; return; }
      if (r.estado !== 'CLIC') { await frenarDni('No encontré las órdenes en la lista.'); return; }

      c.ordenes = r.total;
      estado(`${textoDni()}: abriendo orden ${i + 1} de ${r.total} (CEMA / centro de salud)`);
      dibujarControl(dni);
      const momento = Date.now();
      candidatos = [];
      const bytes = await esperarInforme(momento);
      await cerrarVentanasDelInforme();
      if (detenerPedido) return;
      if (!bytes || !(await leerInforme(dni, bytes))) {
        if (vioLogin) break;
        await frenarDni(bytes ? 'No se pudo leer el PDF del informe.' : 'Toqué PDF pero no llegó el informe.');
        return;
      }
      dibujarControl(dni);
      i++;
      if (i >= r.total) return;
      await navegar(lista, 1500);
    }
    if (detenerPedido) return;
    // Salió del recorrido por la sesión: espera el ingreso y vuelve a empezar este DNI
    // (los informes ya leídos no se suman dos veces).
    await asegurarSesion();
  }
  await frenarDni('La sesión del HIGA se venció varias veces.');
}

// ---------------------------------------------------------------------------
//  Tanda completa
// ---------------------------------------------------------------------------

async function iniciar() {
  if (corriendo) return;
  fechasPorDefecto(true);
  const desde = fechaCompleta($('desde').value), hasta = fechaCompleta($('hasta').value);
  if (!desde || !hasta) { estado('Revisá las fechas: tienen que ser dd/mm/aa o dd/mm/aaaa', 'error'); return; }
  if (aFecha(desde) > aFecha(hasta)) { estado('Revisá las fechas: "desde" es posterior a "hasta"', 'error'); return; }
  $('desde').value = desde; $('hasta').value = hasta;

  const lista = [...new Set($('dni').value.split(/[\r\n\t ,;|]+/).map((x) => x.replace(/\D/g, '')).filter((x) => x.length >= 7 && x.length <= 8))];
  if (!lista.length) { estado('Ingresá al menos un DNI (de 7 u 8 números)', 'error'); return; }
  $('dni').value = lista.join('\n');
  guardarConfiguracion();

  // Tanda nueva: planilla nueva, solo con los DNI de esta tanda.
  control = new Map(); lista.forEach((d) => controlDe(d));
  resultados = []; textos = []; diagnosticos = []; candidatos = [];
  nombrePlanilla = Planilla.nombreNuevo(); idDescargaPlanilla = null;
  corriendo = true; detenerPedido = false;
  botones();
  chrome.power.requestKeepAwake('system');
  totalDni = lista.length;
  dibujarControl();

  try {
    await abrirIntranet();
    // La ventana del panel vuelve adelante: la consulta trabaja en la otra.
    // Panel a la izquierda e intranet a la derecha, así se ven las dos ventanas.
    const yo = await chrome.tabs.getCurrent();
    if (yo) {
      const ancho = Math.round(screen.availWidth / 2);
      await chrome.windows.update(yo.windowId, { state: 'normal' });
      await chrome.windows.update(yo.windowId, { left: screen.availLeft, top: screen.availTop, width: ancho, height: screen.availHeight, focused: true });
    }
    for (let n = 0; n < lista.length && !detenerPedido; n++) {
      dniEnCurso = lista[n]; numeroDni = n + 1;
      progreso(n, lista.length);
      dibujarControl(dniEnCurso);
      try {
        await consultarDni(dniEnCurso, desde, hasta);
      } catch (e) {
        if (String(e.message).includes('Se cerró la ventana')) throw e;
        if (detenerPedido) break;
        await frenarDni(String(e.message || e));
      }
      progreso(n + 1, lista.length);
      dibujarControl();
    }
  } catch (e) {
    estado(String(e.message || e), 'error');
    controlDe(dniEnCurso).nota = controlDe(dniEnCurso).nota || 'se frenó: revisar a mano';
  } finally {
    corriendo = false;
    chrome.power.releaseKeepAwake();
    await cerrarVentanasDelInforme();
    dibujarControl();
    botones();
  }
  await terminar();
}

async function terminar() {
  const { texto, revisar } = textoControl();
  const leidos = textos.length;
  if (!resultados.length) {
    const titulo = detenerPedido ? 'Consulta detenida' : 'Consulta terminada';
    estado(`${titulo}: no se encontraron órdenes del CEMA ni de centros de salud para descargar.\n${texto}`, revisar ? 'error' : '');
    avisar(titulo, 'No hubo informes para descargar.');
    return;
  }
  await guardarPlanilla();
  const titulo = detenerPedido ? 'Consulta detenida' : revisar ? `Planilla lista: revisar ${revisar} DNI` : 'Planilla completa ✔';
  const resumen = `${nombrePlanilla} está en Descargas con ${leidos} informe(s) de ${control.size} DNI.` +
    (revisar ? ' Los DNI marcados con ⚠ hay que revisarlos en la intranet.' : '');
  estado(`${titulo}: ${resumen}\nSe abre el mail: adjuntá la planilla y tocá Enviar.`, revisar || detenerPedido ? 'error' : 'ok');
  avisar(titulo, resumen);
  await enviarPorMail();
}

async function guardarPlanilla() {
  const bytes = Planilla.crear(resultados);
  const url = URL.createObjectURL(new Blob([bytes], { type: Planilla.TIPO }));
  try {
    idDescargaPlanilla = await chrome.downloads.download({ url, filename: nombrePlanilla, conflictAction: 'overwrite', saveAs: false });
    descargasPropias.add(idDescargaPlanilla);
    for (let k = 0; k < 50; k++) {
      const [item] = await chrome.downloads.search({ id: idDescargaPlanilla });
      if (!item || item.state !== 'in_progress') break;
      await dormir(200);
    }
  } finally {
    setTimeout(() => URL.revokeObjectURL(url), 60000);
  }
  botones();
}

async function mostrarPlanilla() {
  if (idDescargaPlanilla === null) { if (resultados.length) await guardarPlanilla(); else return; }
  try { chrome.downloads.show(idDescargaPlanilla); } catch (_) {}
}

async function enviarPorMail() {
  const mail = $('mail').value.trim();
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(mail)) {
    estado('Escribí el mail de destino (paso 4) y tocá "Enviar por mail".', 'error');
    $('mail').focus();
    return;
  }
  guardarConfiguracion();
  if (idDescargaPlanilla === null && resultados.length) await guardarPlanilla();
  const hoy = formatoFecha(new Date());
  const { texto, revisar } = textoControl();
  let cuerpo = `Resultados de laboratorio del HIGA (${hoy}): ${control.size} DNI consultados.\n` +
    `Planilla adjunta: ${nombrePlanilla}\n`;
  if (control.size) cuerpo += `\nControl por DNI ${revisar ? `(${revisar} para revisar ⚠)` : '(todo leído ✔)'}:\n${texto}\n`;
  if (cuerpo.length > 1800) cuerpo = cuerpo.slice(0, 1780) + '\n… (sigue en la planilla)';
  const asunto = `Resultados HIGA ${hoy}`;
  const e = encodeURIComponent;
  const metodo = $('metodoMail').value;
  const url = metodo === 'outlook'
    ? `https://outlook.office.com/mail/deeplink/compose?to=${e(mail)}&subject=${e(asunto)}&body=${e(cuerpo)}`
    : metodo === 'mailto'
      ? `mailto:${e(mail)}?subject=${e(asunto)}&body=${e(cuerpo)}`
      : `https://mail.google.com/mail/?view=cm&fs=1&to=${e(mail)}&su=${e(asunto)}&body=${e(cuerpo)}`;
  await chrome.tabs.create({ url });
  // Abre la carpeta Descargas con la planilla marcada, para arrastrarla al mail.
  if (idDescargaPlanilla !== null) try { chrome.downloads.show(idDescargaPlanilla); } catch (_) {}
}

function guardarTextos() {
  if (!textos.length && !diagnosticos.length) return;
  const contenido = textos.map((t) => `===== DNI ${t.dni} =====\n${t.texto}\n`).join('\n') +
    (diagnosticos.length ? '\n\n===== DIAGNÓSTICO =====\n' + diagnosticos.join('\n\n') : '');
  const url = URL.createObjectURL(new Blob([contenido], { type: 'text/plain;charset=utf-8' }));
  chrome.downloads.download({ url, filename: 'textos_informes_higa.txt', conflictAction: 'overwrite' })
    .then((id) => descargasPropias.add(id));
  setTimeout(() => URL.revokeObjectURL(url), 60000);
}

function avisar(titulo, mensaje) {
  try {
    chrome.notifications.create({ type: 'basic', iconUrl: 'lib/icono128.png', title: titulo, message: mensaje, priority: 2 });
  } catch (_) {}
}

function botones() {
  $('iniciar').disabled = corriendo;
  $('detener').disabled = !corriendo;
  $('dni').disabled = corriendo;
  const hay = resultados.length > 0;
  $('verPlanilla').disabled = corriendo || !hay;
  $('mandarMail').disabled = corriendo || !hay;
  $('guardarTextos').disabled = corriendo || (!textos.length && !diagnosticos.length);
}

function guardarConfiguracion() {
  chrome.storage.local.set({ mail: $('mail').value.trim(), metodoMail: $('metodoMail').value });
}

// ---------------------------------------------------------------------------
//  Arranque
// ---------------------------------------------------------------------------

(async function arrancar() {
  const config = await chrome.storage.local.get(['mail', 'metodoMail', 'urlBusqueda']);
  if (config.mail) $('mail').value = config.mail;
  if (config.metodoMail) $('metodoMail').value = config.metodoMail;
  if (config.urlBusqueda) urlBusqueda = config.urlBusqueda;
  barrasAutomaticas($('desde'));
  barrasAutomaticas($('hasta'));
  fechasPorDefecto(false);
  $('abrirIntranet').addEventListener('click', () => abrirIntranet());
  $('iniciar').addEventListener('click', () => iniciar());
  $('detener').addEventListener('click', () => { detenerPedido = true; estado('Deteniendo…'); });
  $('verPlanilla').addEventListener('click', () => mostrarPlanilla());
  $('mandarMail').addEventListener('click', () => enviarPorMail());
  $('guardarTextos').addEventListener('click', () => guardarTextos());
  $('mail').addEventListener('change', guardarConfiguracion);
  $('metodoMail').addEventListener('change', guardarConfiguracion);
  window.addEventListener('beforeunload', (e) => { if (corriendo || resultados.length) { e.preventDefault(); e.returnValue = ''; } });
  botones();
})();
