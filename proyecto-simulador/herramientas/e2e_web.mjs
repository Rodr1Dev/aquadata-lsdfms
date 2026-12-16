#!/usr/bin/env node
/*
 * AquaData LSDFMS - Prueba E2E de la interfaz web contra el backend real.
 *
 * Requisitos: Node 22+ (fetch y WebSocket globales), Chrome/Edge y JDK 17+.
 * Uso: node herramientas/e2e_web.mjs [--puerto 8123] [--dir datos_web_e2e]
 *
 * El script:
 *   1. Inicia el backend real (lsdfms.Main servidor-web) sobre una carpeta de datos limpia.
 *   2. Abre Chrome headless y se conecta por Chrome DevTools Protocol (CDP).
 *   3. Recorre la interfaz como usuario: Procesamiento -> Generar (con confirmacion),
 *      INDEX, Inicio, Mediciones (consulta por parametro), Puntos de muestreo ->
 *      "Ver mediciones", Archivos -> Inspeccionar, Purgar (con confirmacion),
 *      PACK (con confirmacion), Verificar, Indices, Monitoreo, Benchmark,
 *      Reportes e historial, Configuracion.
 *   4. Comprueba resultados reales contra /api/... y el DOM, sin peticiones externas.
 *   5. Escribe el artefacto resultados/e2e_web.txt y capturas resultados/ui_e2e_*.png.
 *
 * Codigo de salida 0 solo si todas las comprobaciones pasan.
 */
import { spawn, execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const projectDir = path.resolve(__dirname, '..');
const resultadosDir = path.join(projectDir, 'resultados');
fs.mkdirSync(resultadosDir, { recursive: true });

function argValue(name, fallback) {
  const idx = process.argv.indexOf(`--${name}`);
  return idx >= 0 && idx + 1 < process.argv.length ? process.argv[idx + 1] : fallback;
}
const PUERTO = Number(argValue('puerto', '8123'));
const DATA_DIR = path.resolve(argValue('dir', path.join(projectDir, 'datos_web_e2e')));
const BASE = `http://127.0.0.1:${PUERTO}`;
const CDP_PORT = Number(argValue('cdp-puerto', '9333'));
const ARTIFACT = path.join(resultadosDir, 'e2e_web.txt');

function findChrome() {
  if (process.env.CHROME_PATH && fs.existsSync(process.env.CHROME_PATH)) return process.env.CHROME_PATH;
  const candidates = [
    'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
    'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe',
    '/usr/bin/google-chrome',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
  ];
  for (const c of candidates) if (fs.existsSync(c)) return c;
  throw new Error('No se encontro Chrome/Edge. Defina CHROME_PATH.');
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function fetchJson(url) {
  const res = await fetch(url, { headers: { Accept: 'application/json' } });
  const text = await res.text();
  let data = null;
  try { data = JSON.parse(text); } catch { /* respuesta no JSON */ }
  return { status: res.status, ok: res.ok, data, text };
}

function matarProceso(proc) {
  if (!proc || proc.exitCode !== null) return;
  try {
    if (process.platform === 'win32') {
      execFileSync('taskkill', ['/PID', String(proc.pid), '/T', '/F'], { stdio: 'ignore' });
    } else {
      proc.kill('SIGKILL');
    }
  } catch { /* proceso ya terminado */ }
}

class CdpClient {
  constructor(wsUrl) {
    this.wsUrl = wsUrl;
    this.nextId = 1;
    this.pending = new Map();
    this.consoleErrors = [];
    this.exceptions = [];
    this.requests = [];
  }
  async connect() {
    this.ws = new WebSocket(this.wsUrl);
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('Timeout conectando WebSocket CDP')), 10000);
      this.ws.addEventListener('open', () => { clearTimeout(timer); resolve(); });
      this.ws.addEventListener('error', (e) => { clearTimeout(timer); reject(new Error('Error WebSocket CDP: ' + (e.message || 'desconocido'))); });
    });
    this.ws.addEventListener('message', (ev) => {
      let msg;
      try { msg = JSON.parse(typeof ev.data === 'string' ? ev.data : Buffer.from(ev.data).toString('utf8')); } catch { return; }
      if (msg.id && this.pending.has(msg.id)) {
        const { resolve, reject, method } = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        if (msg.error) reject(new Error(`CDP ${method}: ${msg.error.message || JSON.stringify(msg.error)}`));
        else resolve(msg.result);
        return;
      }
      if (msg.method === 'Runtime.consoleAPICalled' && msg.params && msg.params.type === 'error') {
        const text = (msg.params.args || []).map((a) => a.value !== undefined ? String(a.value) : (a.description || a.type)).join(' ');
        this.consoleErrors.push(text);
      } else if (msg.method === 'Runtime.exceptionThrown') {
        const d = msg.params && msg.params.exceptionDetails;
        this.exceptions.push(d ? (d.exception && (d.exception.description || d.exception.value) || d.text) : 'excepcion');
      } else if (msg.method === 'Network.requestWillBeSent' && msg.params && msg.params.request) {
        this.requests.push(msg.params.request.url);
      }
    });
  }
  send(method, params = {}) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject, method });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }
  close() {
    try { this.ws.close(); } catch { /* ignorar */ }
  }
}

// ------------------------------------------------------------------ artefacto y checks
const lines = [];
const checks = [];
let fallo = null;
let backend = null;
let chrome = null;
let cdp = null;
let backendLogs = [];
let perfilChrome = null;

function linea(texto = '') {
  lines.push(texto);
  console.log(texto);
}
function check(nombre, condicion, detalle = '') {
  const ok = Boolean(condicion);
  checks.push({ nombre, ok, detalle });
  linea(`  [${ok ? 'OK' : 'FALLO'}] ${nombre}${detalle ? ` — ${detalle}` : ''}`);
  if (!ok && !fallo) fallo = new Error(`Comprobacion fallida: ${nombre}${detalle ? ` (${detalle})` : ''}`);
  return ok;
}

async function main() {
  const chromePath = findChrome();
  linea('==============================================================================');
  linea(' AquaData LSDFMS - PRUEBA E2E DE LA INTERFAZ WEB (backend real + Chrome headless)');
  linea('==============================================================================');
  linea(` Fecha        : ${new Date().toISOString()}`);
  linea(` Proyecto     : ${projectDir}`);
  linea(` Datos        : ${DATA_DIR}`);
  linea(` Backend      : ${BASE}  (puerto ${PUERTO})`);
  linea(` Navegador    : ${chromePath}`);
  linea(` Node         : ${process.version}`);
  linea(' Escenario    : repositorio nuevo -> generar (UI) -> INDEX -> consultas -> archivos ->');
  linea('                purgar -> PACK -> verificar -> monitoreo -> benchmark -> reportes -> configuracion.');
  linea('------------------------------------------------------------------------------');

  // 1. Preparar carpeta de datos limpia e iniciar backend
  if (fs.existsSync(DATA_DIR)) fs.rmSync(DATA_DIR, { recursive: true, force: true });
  fs.mkdirSync(DATA_DIR, { recursive: true });
  backend = spawn('java', ['-cp', 'out', 'lsdfms.Main', 'servidor-web', '--dir', DATA_DIR,
    '--resultados', resultadosDir, '--web', 'web', '--host', '127.0.0.1', '--puerto', String(PUERTO)],
    { cwd: projectDir, stdio: ['ignore', 'pipe', 'pipe'] });
  backend.stdout.on('data', (d) => { backendLogs.push(String(d)); if (backendLogs.length > 400) backendLogs.shift(); });
  backend.stderr.on('data', (d) => { backendLogs.push(String(d)); if (backendLogs.length > 400) backendLogs.shift(); });

  let sano = false;
  for (let i = 0; i < 60; i++) {
    try {
      const h = await fetchJson(`${BASE}/health`);
      if (h.ok && h.data && h.data.ok) { sano = true; break; }
    } catch { /* aun arrancando */ }
    await sleep(250);
  }
  if (!sano) throw new Error('El backend no respondio /health: ' + backendLogs.slice(-10).join(''));

  // 2. Lanzar Chrome headless y conectar CDP
  perfilChrome = fs.mkdtempSync(path.join(os.tmpdir(), 'aquadata-chrome-'));
  chrome = spawn(chromePath, ['--headless=new', '--disable-gpu', '--no-sandbox', '--hide-scrollbars',
    `--remote-debugging-port=${CDP_PORT}`, `--user-data-dir=${perfilChrome}`, '--window-size=1440,1000',
    '--force-device-scale-factor=1', '--no-first-run', '--no-default-browser-check', 'about:blank'],
    { stdio: 'ignore' });
  let target = null;
  for (let i = 0; i < 60; i++) {
    try {
      const res = await fetchJson(`http://127.0.0.1:${CDP_PORT}/json/list`);
      if (res.ok && Array.isArray(res.data)) {
        target = res.data.find((t) => t.type === 'page' && t.webSocketDebuggerUrl);
        if (target) break;
      }
    } catch { /* esperando chrome */ }
    await sleep(250);
  }
  if (!target) throw new Error('No se pudo obtener el target CDP de Chrome');
  cdp = new CdpClient(target.webSocketDebuggerUrl);
  await cdp.connect();
  await cdp.send('Page.enable');
  await cdp.send('Runtime.enable');
  await cdp.send('Network.enable');
  await cdp.send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 1000, deviceScaleFactor: 1, mobile: false });

  async function evalJs(expression, awaitPromise = false) {
    const r = await cdp.send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise, userGesture: true });
    if (r.exceptionDetails) {
      const d = r.exceptionDetails;
      throw new Error('Excepcion JS: ' + ((d.exception && (d.exception.description || d.exception.value)) || d.text || 'desconocida'));
    }
    return r.result ? r.result.value : undefined;
  }
  async function waitFor(expression, label, timeoutMs = 20000) {
    const fin = Date.now() + timeoutMs;
    let ultimo = null;
    while (Date.now() < fin) {
      if (fallo) throw fallo;
      try {
        const v = await evalJs(`Boolean(${expression})`);
        if (v) return true;
      } catch (e) { ultimo = e; }
      await sleep(200);
    }
    throw new Error(`Timeout esperando: ${label}${ultimo ? ' (' + ultimo.message + ')' : ''}`);
  }
  async function bodyText() {
    return await evalJs('document.body ? document.body.innerText : ""');
  }
  async function waitText(texto, label, timeoutMs = 20000) {
    const fin = Date.now() + timeoutMs;
    while (Date.now() < fin) {
      if (fallo) throw fallo;
      const t = await bodyText();
      if (t.includes(texto)) return t;
      await sleep(200);
    }
    throw new Error(`Timeout esperando texto "${texto}" (${label || ''})`);
  }
  async function navigate(route, waitTextEsperado, timeoutMs = 20000) {
    await cdp.send('Page.navigate', { url: `${BASE}/#/${route}` });
    await waitFor('document.readyState === "complete" && !document.querySelector(".boot-loading")', `carga ${route}`, timeoutMs);
    if (waitTextEsperado) await waitText(waitTextEsperado, `vista ${route}`, timeoutMs);
    await sleep(350);
  }
  async function screenshot(nombre) {
    const r = await cdp.send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false });
    const archivo = path.join(resultadosDir, `ui_e2e_${nombre}.png`);
    fs.writeFileSync(archivo, Buffer.from(r.data, 'base64'));
    return archivo;
  }
  async function opActual() {
    const r = await fetchJson(`${BASE}/api/operacion`);
    if (!r.ok || !r.data) throw new Error('No se pudo consultar /api/operacion');
    return r.data;
  }
  async function esperarOperacion(prevId, timeoutMs = 60000) {
    const fin = Date.now() + timeoutMs;
    while (Date.now() < fin) {
      const o = await opActual();
      const d = o.detalle;
      if (d && d.id !== prevId) {
        if (!o.activa && d.estado !== 'EJECUTANDO') return d;
      }
      await sleep(250);
    }
    throw new Error('Timeout esperando fin de operacion');
  }
  async function confirmarModalSiExiste() {
    await waitFor('document.querySelector(".modal-backdrop .modal-footer")', 'modal de confirmacion', 8000);
    await sleep(150);
    const titulo = await evalJs('(document.querySelector(".modal-title") || {}).textContent || ""');
    await evalJs('(document.querySelector(".modal-backdrop .modal-footer button.btn-danger, .modal-backdrop .modal-footer button.btn-primary") || {click(){}}).click(); true');
    return titulo;
  }
  async function enviarFormulario(kind, valores) {
    await evalJs(`(() => {
      const form = document.querySelector('form[data-op-form="${kind}"]');
      if (!form) throw new Error('No existe form ${kind}');
      const vals = ${JSON.stringify(valores)};
      for (const [name, val] of Object.entries(vals)) {
        const el = form.querySelector('[name="' + name + '"]');
        if (!el) throw new Error('No existe campo ' + name + ' en ${kind}');
        el.value = String(val);
        el.dispatchEvent(new Event('input', { bubbles: true }));
        el.dispatchEvent(new Event('change', { bubbles: true }));
      }
      return true;
    })()`);
  }
  async function lanzarOperacion(kind, valores, { confirmar = false } = {}) {
    const antes = await opActual();
    const prevId = antes.detalle ? antes.detalle.id : null;
    await enviarFormulario(kind, valores);
    await sleep(150);
    await evalJs(`(() => {
      const form = document.querySelector('form[data-op-form="${kind}"]');
      const btn = form.querySelector('button[type="submit"]') || form.querySelector('button');
      if (!btn) throw new Error('Sin boton submit para ${kind}');
      btn.click();
      return true;
    })()`);
    if (confirmar) {
      await waitText('Confirmar', 'modal ' + kind, 6000).catch(() => {});
      await confirmarModalSiExiste();
    }
    const det = await esperarOperacion(prevId, kind === 'benchmark' ? 120000 : 90000);
    return det;
  }

  // ------------------------------------------------------------------ PASO 0: estado inicial vacio
  linea('PASO 0. CARGA INICIAL Y REPOSITORIO VACIO');
  await navigate('inicio', 'AquaData');
  await waitFor('document.querySelector("#status-pill") && !document.querySelector("#status-pill").classList.contains("is-loading")', 'status pill inicial');
  const estado0 = await fetchJson(`${BASE}/api/estado`);
  check('backend inicia sin repositorio', estado0.ok && estado0.data && estado0.data.repositorio && estado0.data.repositorio.existe === false);
  const texto0 = await bodyText();
  check('vista Inicio muestra estado vacio operativo', texto0.includes('Sin datos') || texto0.includes('sin datos') || texto0.includes('Sin repositorio') || texto0.includes('no existe') || texto0.includes('Aún no'), texto0.split('\n').slice(0, 4).join(' | '));
  const htmlHome = await evalJs('document.documentElement.outerHTML');
  check('portada servida desde web/index.html local', htmlHome.includes('AquaData') && htmlHome.includes('css/estilos.css'));
  linea('');

  // ------------------------------------------------------------------ PASO 1: generar por UI
  linea('PASO 1. GENERAR DATOS DESDE LA INTERFAZ (confirmacion requerida)');
  await navigate('procesamiento', 'Generar datos');
  await waitFor('document.querySelector(\'form[data-op-form="generar"]\')', 'form generar');
  const opGen = await lanzarOperacion('generar', { archivos: 3, mb: 4, semilla: 2026, hilos: 4 }, { confirmar: true });
  check('operacion GENERAR completada en backend', opGen.estado === 'COMPLETADO', opGen.resumen || opGen.error || '');
  await waitText('GENERAR terminado', 'resumen generar en UI');
  const estado1 = (await fetchJson(`${BASE}/api/estado`)).data;
  check('repositorio con 3 archivos y registros reales', estado1.repositorio.existe && estado1.repositorio.archivos === 3 && estado1.repositorio.registrosTotales > 0,
    `${estado1.repositorio.archivos} archivos, ${estado1.repositorio.registrosTotales} registros`);
  check('progreso y logs reales capturados por la UI', Array.isArray(opGen.logs) && opGen.logs.some((l) => l.includes('[gen-')) && opGen.tareasHechas === opGen.tareasTotal && opGen.tareasTotal > 0,
    `tareas ${opGen.tareasHechas}/${opGen.tareasTotal}`);
  await screenshot('procesamiento_generar');
  linea('');

  // ------------------------------------------------------------------ PASO 2: INDEX por UI
  linea('PASO 2. INDEX() PARALELO DESDE LA INTERFAZ');
  const opIdx = await lanzarOperacion('index', { hilos: 4 });
  check('operacion INDEX completada', opIdx.estado === 'COMPLETADO', opIdx.resumen || opIdx.error || '');
  await waitText('INDEX terminado', 'resumen index en UI');
  const tProc2 = await bodyText();
  check('logs muestran hilos trabajadores reales [index- / [fusion-', tProc2.includes('[index-') || (opIdx.logs || []).some((l) => l.includes('[index-')), 'log de hilos');
  const ind2 = (await fetchJson(`${BASE}/api/indices`)).data;
  check('5 indices construidos y actualizados', ind2.completos === true && ind2.indices.length === 5 && ind2.indices.every((i) => i.construido && i.actualizado),
    ind2.indices.map((i) => `${i.campo}:${i.entradas}`).join(', '));
  await screenshot('procesamiento_index');
  linea('');

  // ------------------------------------------------------------------ PASO 3: Inicio con datos reales
  linea('PASO 3. INICIO CON ESTADO REAL DEL REPOSITORIO');
  await navigate('inicio', 'Resumen del repositorio');
  await waitText('ÍNDICES ACTUALIZADOS', 'kpi indices');
  const textoInicio = await bodyText();
  check('Inicio refleja el repositorio generado e indexado', textoInicio.includes('5/5') || textoInicio.includes('5 / 5'),
    `activos=${estado1.repositorio.registrosActivos}`);
  check('pill de estado superior indica Actualizado', (await evalJs('(document.querySelector("#status-text") || {}).textContent || ""')).includes('Actualizado'));
  await screenshot('inicio');
  linea('');

  // ------------------------------------------------------------------ PASO 4: Mediciones
  linea('PASO 4. CONSULTA DE MEDICIONES POR INDICE DESDE LA INTERFAZ');
  await navigate('mediciones', 'Buscar registros activos');
  await waitFor('document.querySelector("#q-campo")', 'form consulta');
  await evalJs(`(() => {
    const sel = document.querySelector('#q-campo');
    sel.value = 'parametro';
    sel.dispatchEvent(new Event('change', { bubbles: true }));
    return true;
  })()`);
  await waitFor('document.querySelector("#q-clave")', 'campo clave parametro');
  await evalJs(`(() => {
    const el = document.querySelector('#q-clave');
    const tag = el.tagName;
    el.value = '2';
    el.dispatchEvent(new Event(tag === 'SELECT' ? 'change' : 'input', { bubbles: true }));
    if (tag !== 'SELECT') el.dispatchEvent(new Event('change', { bubbles: true }));
    return tag + ':' + el.value;
  })()`);
  await evalJs('document.querySelector("#q-submit").click(); true');
  await waitFor('document.querySelector("#q-results") && document.querySelector("#q-results").innerText.includes("Turbidez")', 'resultados consulta parametro', 15000);
  const textoMed = await bodyText();
  const filasMed = await evalJs('document.querySelectorAll("#q-results tbody tr").length');
  check('consulta por indice parametro=2 devuelve mediciones reales',
    /turbidez/i.test(textoMed) && /lecturas/i.test(textoMed) && /índice|indice/i.test(textoMed) && filasMed > 0,
    `${filasMed} filas visibles, resumen con lecturas de indice`);
  await screenshot('mediciones_resultados');
  linea('');

  // ------------------------------------------------------------------ PASO 5: Puntos de muestreo
  linea('PASO 5. PUNTOS DE MUESTREO Y SALTO A MEDICIONES');
  await navigate('puntos', 'Puntos de muestreo');
  await waitFor('document.querySelectorAll(".station-card").length >= 12', 'tarjetas de estaciones', 15000);
  const textoPuntos = await bodyText();
  check('catalogo de 12 estaciones referenciales visible', textoPuntos.includes('RJ-01 Chicla') && textoPuntos.includes('RJ-12 Callao'));
  await screenshot('puntos_muestreo');
  await evalJs(`(() => {
    const link = document.querySelector('a[aria-label^="Ver mediciones de"]');
    if (!link) throw new Error('Sin enlace Ver mediciones');
    link.click();
    return true;
  })()`);
  await waitFor('location.hash.includes("mediciones")', 'navegacion a mediciones');
  await waitFor('document.querySelector("#q-results") && document.querySelector("#q-results").innerText.includes("RJ-01 Chicla")', 'consulta automatica de estacion', 15000);
  check('enlace "Ver mediciones" consulta la estacion seleccionada', true, 'RJ-01 Chicla');
  linea('');

  // ------------------------------------------------------------------ PASO 6: Archivos
  linea('PASO 6. EXPLORACION DE ARCHIVOS E INSPECCION DE REGISTROS');
  await navigate('archivos', 'F001.dat');
  await waitFor('document.querySelectorAll("[data-inspect]").length >= 3', 'botones inspeccionar', 15000);
  const textoArch = await bodyText();
  check('componentes F001..F003 con tamano y registros reales', textoArch.includes('F001.dat') && textoArch.includes('F002.dat') && textoArch.includes('F003.dat'));
  await evalJs('document.querySelector(\'[data-inspect="1"]\').click(); true');
  await waitFor('document.querySelector(".modal-backdrop") && document.querySelector(".modal-backdrop").innerText.includes("F001.dat")', 'modal inspeccion', 15000);
  await waitFor('document.querySelector(".modal-backdrop").innerText.includes("ESTACION") || document.querySelector(".modal-backdrop").innerText.includes("MEDICION")', 'registros en modal', 15000);
  const textoModal = await evalJs('document.querySelector(".modal-backdrop").innerText');
  check('modal Inspeccionar muestra registros reales de F001.dat', textoModal.includes('F001.dat') && (textoModal.includes('MEDICION') || textoModal.includes('ESTACION')),
    textoModal.split('\n').filter((l) => l.trim()).slice(0, 2).join(' | ').slice(0, 120));
  await screenshot('archivos_inspeccion');
  await evalJs('(document.querySelector(".modal-close") || {click(){}}).click(); true');
  await sleep(300);
  linea('');

  // ------------------------------------------------------------------ PASO 7: Purgar desde UI
  linea('PASO 7. PURGAR (ELIMINACION LOGICA) DESDE LA INTERFAZ CON CONFIRMACION');
  await navigate('procesamiento', 'Procesamiento');
  await waitFor('document.querySelector(\'form[data-op-form="purgar"]\')', 'form purgar');
  await waitFor('(() => { const el = document.querySelector("#purga-valor"); return el && (el.tagName === "INPUT" || Array.from(el.options || []).some(o => o.value === "7")); })()', 'opcion valor purga', 15000);
  const estAntesPurga = (await fetchJson(`${BASE}/api/estado`)).data.repositorio;
  const opPurga = await lanzarOperacion('purgar', { criterio: 'parametro', valor: 7, hilos: 4 }, { confirmar: true });
  check('operacion PURGAR completada', opPurga.estado === 'COMPLETADO', opPurga.resumen || opPurga.error || '');
  await waitText('PURGAR terminado', 'resumen purgar en UI');
  const estTrasPurga = (await fetchJson(`${BASE}/api/estado`)).data.repositorio;
  check('borrado logico: aumentan eliminados y bajan activos sin cambiar el tamano',
    estTrasPurga.eliminadosLogicos > 0 && estTrasPurga.registrosActivos < estAntesPurga.registrosActivos
      && estTrasPurga.registrosActivos + estTrasPurga.eliminadosLogicos === estAntesPurga.registrosActivos
      && estTrasPurga.tamanoDatos === estAntesPurga.tamanoDatos,
    `eliminados=${estTrasPurga.eliminadosLogicos}, activos=${estTrasPurga.registrosActivos}, bytes=${estTrasPurga.tamanoDatos}`);
  await screenshot('procesamiento_purgar');
  linea('');

  // ------------------------------------------------------------------ PASO 8: PACK desde UI
  linea('PASO 8. PACK() COMPACTACION + REINDEXACION DESDE LA INTERFAZ CON CONFIRMACION');
  const opPack = await lanzarOperacion('pack', { hilos: 4 }, { confirmar: true });
  check('operacion PACK completada', opPack.estado === 'COMPLETADO', opPack.resumen || opPack.error || '');
  await waitText('PACK terminado', 'resumen pack en UI');
  const estTrasPack = (await fetchJson(`${BASE}/api/estado`)).data.repositorio;
  const indTrasPack = (await fetchJson(`${BASE}/api/indices`)).data;
  check('PACK elimina fisicamente lo marcado y conserva los activos',
    estTrasPack.eliminadosLogicos === 0 && estTrasPack.registrosActivos === estTrasPurga.registrosActivos
      && estTrasPack.tamanoDatos <= estTrasPurga.tamanoDatos && estTrasPack.generacionDatos > estAntesPurga.generacionDatos,
    `activos=${estTrasPack.registrosActivos}, tamano=${estTrasPack.tamanoDatos}, gen=${estTrasPack.generacionDatos}`);
  check('los 5 indices quedan reconstruidos y actualizados tras PACK', indTrasPack.completos === true && indTrasPack.indices.length === 5,
    indTrasPack.indices.map((i) => `${i.campo}:${i.entradas}`).join(', '));
  check('logs reales de PACK/reindexacion visibles', (opPack.logs || []).some((l) => l.includes('[pack-')) && (opPack.logs || []).some((l) => l.includes('[index-') || l.includes('[fusion-')),
    `${(opPack.logs || []).length} lineas de log`);
  await screenshot('procesamiento_pack');
  linea('');

  // ------------------------------------------------------------------ PASO 9: Verificar desde UI
  linea('PASO 9. VERIFICAR CONSISTENCIA DESDE LA INTERFAZ');
  const opVer = await lanzarOperacion('verificar', { hilos: 4 });
  check('operacion VERIFICAR completada y correcta', opVer.estado === 'COMPLETADO' && (opVer.resumen || '').includes('VERIFICAR: CORRECTO'), opVer.resumen || opVer.error || '');
  await waitText('VERIFICAR: CORRECTO', 'resumen verificar en UI');
  await screenshot('procesamiento_verificar');
  linea('');

  // ------------------------------------------------------------------ PASO 10: Indices
  linea('PASO 10. VISTA DE INDICES (5 CAMPOS ACTUALIZADOS)');
  await navigate('indices', 'Índices');
  await waitFor('!document.querySelector("#idx-content") || document.querySelector("#idx-content").innerText.includes("Actualizado")', 'tarjetas indices', 15000);
  await sleep(300);
  const textoIdx = await bodyText();
  check('vista de indices muestra los 5 campos actualizados',
    ['id', 'estacion', 'parametro', 'fecha', 'cuenca'].every((c) => textoIdx.includes(c)) && textoIdx.includes('Actualizado'),
    indTrasPack.indices.map((i) => `${i.campo}(${i.particiones}p)`).join(', '));
  await screenshot('indices');
  linea('');

  // ------------------------------------------------------------------ PASO 11: Monitoreo
  linea('PASO 11. VISTA DE MONITOREO CON METRICAS REALES DE JVM Y OPERACION');
  await navigate('monitoreo', 'Monitoreo');
  await waitFor('document.querySelector("#mon-metrics") && document.querySelector("#mon-metrics").innerText.length > 40', 'metricas monitoreo', 15000);
  await sleep(400);
  const mon = (await fetchJson(`${BASE}/api/monitoreo`)).data;
  const textoMon = await bodyText();
  check('metricas reales de JVM disponibles en backend', mon && mon.hilosJvmActivos > 0 && mon.memoriaHeapMaxMB > 0 && mon.nucleos > 0,
    `nucleos=${mon.nucleos}, hilos=${mon.hilosJvmActivos}, heapMax=${mon.memoriaHeapMaxMB}MB`);
  check('vista de Monitoreo renderiza metricas y actividad reciente',
    /(Núcleos|Nucleos|Hilos JVM|Memoria|Tiempo activo)/i.test(textoMon) && /(VERIFICAR|PACK|INDEX)/.test(textoMon),
    textoMon.replace(/\s+/g, ' ').slice(0, 110));
  await screenshot('monitoreo');
  linea('');

  // ------------------------------------------------------------------ PASO 12: Benchmark desde UI
  linea('PASO 12. BENCHMARK PARALELO DESDE LA INTERFAZ (hilos 1,2)');
  await navigate('procesamiento', 'Procesamiento');
  await waitFor('document.querySelector(\'form[data-op-form="benchmark"]\')', 'form benchmark');
  const opBench = await lanzarOperacion('benchmark', { hilos: '1,2', repeticiones: 1 }, { confirmar: true });
  check('operacion BENCHMARK completada', opBench.estado === 'COMPLETADO', opBench.resumen || opBench.error || '');
  await waitText('BENCHMARK terminado', 'resumen benchmark en UI');
  const bench = (await fetchJson(`${BASE}/api/benchmark`)).data;
  check('benchmark.csv generado con filas reales de speedup', bench && bench.disponible === true && Array.isArray(bench.filas) && bench.filas.length >= 2,
    bench && bench.filas ? bench.filas.map((f) => `${f.hilos}h: index ${f.indexMs}ms, pack ${f.packMs}ms`).join(' | ') : 'sin datos');
  linea('');

  // ------------------------------------------------------------------ PASO 13: Reportes
  linea('PASO 13. REPORTES E HISTORIAL, BENCHMARK Y ARTEFACTOS');
  await navigate('reportes', 'Reportes e historial');
  await waitFor('document.querySelector("#rep-hist-body") && document.querySelector("#rep-hist-body").innerText.includes("PACK")', 'historial en reportes', 15000);
  await waitFor('document.querySelector("#rep-bench-body") && /INDEX|PACK|Speedup|speedup/i.test(document.querySelector("#rep-bench-body").innerText)', 'benchmark en reportes', 15000);
  await waitFor('document.querySelector("#rep-art-body") && document.querySelector("#rep-art-body").innerText.includes("historial.jsonl")', 'artefactos en reportes', 15000);
  const textoRep = await bodyText();
  check('Reportes muestra historial, benchmark y artefactos reales',
    textoRep.includes('PACK') && textoRep.includes('VERIFICAR') && textoRep.includes('historial.jsonl'), 'PACK/VERIFICAR/artefactos visibles');
  await screenshot('reportes');
  linea('');

  // ------------------------------------------------------------------ PASO 14: Configuracion
  linea('PASO 14. CONFIGURACION Y CATALOGOS DE DOMINIO');
  await navigate('configuracion', 'Configuración');
  await waitFor('document.body.innerText.includes("Turbidez")', 'catalogo parametros en configuracion', 15000);
  const textoCfg = await bodyText();
  check('Configuracion muestra catalogos, topologia y procedencia de datos',
    textoCfg.includes('Turbidez') && textoCfg.includes('Cuenca Alta') && /(topolog|Topolog)/i.test(textoCfg) && /(procedencia|Procedencia|hibrida|híbrida)/i.test(textoCfg),
    'catalogos + topologia + procedencia');
  await screenshot('configuracion');
  linea('');

  // ------------------------------------------------------------------ PASO 15: Cierre y verificaciones globales
  linea('PASO 15. VERIFICACIONES GLOBALES DE LA SESION');
  await sleep(500);
  check('sin errores de consola ni excepciones JS', cdp.consoleErrors.length === 0 && cdp.exceptions.length === 0,
    `consoleErrors=${cdp.consoleErrors.length}, excepciones=${cdp.exceptions.length}${cdp.consoleErrors.length ? ' -> ' + cdp.consoleErrors.slice(0, 2).join(' | ') : ''}`);
  const externas = cdp.requests.filter((u) => /^https?:\/\//i.test(u) && !u.startsWith(BASE) && !u.startsWith(`http://127.0.0.1:${CDP_PORT}`));
  check('sin peticiones externas (interfaz local/offline)', externas.length === 0, externas.slice(0, 3).join(', ') || 'solo recursos locales');
  const estadoFinal = (await fetchJson(`${BASE}/api/estado`)).data;
  const indFinal = (await fetchJson(`${BASE}/api/indices`)).data;
  const histFinal = (await fetchJson(`${BASE}/api/historial?limite=100`)).data;
  const tipos = new Set((histFinal.operaciones || []).map((o) => o.tipo));
  check('estado final coherente: repositorio, 5 indices y activos preservados',
    estadoFinal.repositorio.existe && estadoFinal.repositorio.archivos === 3
      && estadoFinal.repositorio.registrosActivos === estTrasPurga.registrosActivos
      && estadoFinal.repositorio.eliminadosLogicos === 0
      && indFinal.completos === true && indFinal.indices.length === 5,
    `archivos=${estadoFinal.repositorio.archivos}, activos=${estadoFinal.repositorio.registrosActivos}, indices=${indFinal.indices.filter((i) => i.actualizado).length}/5`);
  check('historial persistente contiene todas las operaciones de la sesion',
    ['GENERAR', 'INDEX', 'PURGAR', 'PACK', 'VERIFICAR', 'BENCHMARK'].every((t) => tipos.has(t)),
    Array.from(tipos).join(', '));
  linea('');
  linea('Capturas generadas en: ' + resultadosDir + ' (ui_e2e_*.png)');
  linea('Operaciones registradas en: ' + path.join(resultadosDir, 'historial.jsonl'));
}

function escribirArtefacto(ok) {
  linea('------------------------------------------------------------------------------');
  linea(`RESULTADO: ${ok ? 'PASS' : 'FAIL'}`);
  linea(`  Artefacto ....... ${ARTIFACT}`);
  linea(`  Repetible con ... node herramientas/e2e_web.mjs`);
  linea(`  Codigo de salida . ${ok ? 0 : 2}`);
  linea('==============================================================================');
  fs.writeFileSync(ARTIFACT, lines.join('\n') + '\n', 'utf8');
}

main().catch((error) => {
  fallo = fallo || error;
  try {
    linea('');
    linea('ERROR EN LA PRUEBA E2E WEB: ' + (error && error.message ? error.message : String(error)));
    if (cdp) {
      if (cdp.consoleErrors.length) linea('Errores de consola: ' + cdp.consoleErrors.slice(0, 5).join(' | '));
      if (cdp.exceptions.length) linea('Excepciones JS: ' + cdp.exceptions.slice(0, 5).join(' | '));
    }
    if (backendLogs.length) linea('Ultimos logs del backend: ' + backendLogs.slice(-10).join('').slice(-1200));
  } catch { /* nada */ }
}).finally(async () => {
  try { if (cdp) cdp.close(); } catch { /* ignorar */ }
  matarProceso(chrome);
  matarProceso(backend);
  try { if (perfilChrome && fs.existsSync(perfilChrome)) fs.rmSync(perfilChrome, { recursive: true, force: true }); } catch { /* ignorar */ }
  const ok = !fallo && checks.length > 0 && checks.every((c) => c.ok);
  escribirArtefacto(ok);
  process.exitCode = ok ? 0 : 1;
});
