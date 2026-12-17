'use strict';

// AquaData LSDFMS: interfaz conectada a la API real (/api/...). No hay datos de demostración:
// todo lo que se muestra sale del backend o se indica como no disponible.

const estado = { esquema: null, estaciones: null, operacion: null, ultima: null, entorno: null, temporizador: null, vista: null, refresco: null, secuencia: 0 };

const VISTAS = {
  inicio: ['Inicio', 'Estado del repositorio de monitoreo del río Rímac'],
  como: ['Cómo funciona', 'Los esquemas del enunciado (Data, Index, MetaData, Registro K, DATA → INDEX) con los datos reales'],
  mediciones: ['Mediciones', 'Consultas por índice sobre la bitácora de calidad del agua'],
  estaciones: ['Puntos de muestreo', 'Estaciones a lo largo del cauce, de la cabecera a la desembocadura'],
  archivos: ['Archivos F1..Fn', 'Componentes del LSDFMS: ranuras de acceso directo y metadatos'],
  indices: ['Índices', 'indice.idx: una columna por campo, construida por su propio hilo'],
  procesamiento: ['Procesamiento', 'INDEX, PACK, purga lógica, verificación y recuperación'],
  monitoreo: ['Monitoreo', 'Hilos, CPU, memoria y disco del servidor en tiempo real'],
  reportes: ['Reportes e historial', 'Benchmark serial vs paralelo, prueba E2E y operaciones ejecutadas'],
  configuracion: ['Configuración', 'Parámetros del entorno, estructura de registros y catálogos'],
};

// ------------------------------------------------------------------ utilidades

const $ = (sel, raiz = document) => raiz.querySelector(sel);
const fmt = new Intl.NumberFormat('es-PE');
const n = (v) => (v === null || v === undefined ? '—' : fmt.format(v));
const mb = (b) => (b === null || b === undefined ? '—' : `${(b / 1048576).toLocaleString('es-PE', { maximumFractionDigits: 1 })} MB`);
const tamano = (b) => (b < 1024 ? `${b} B` : b < 1048576 ? `${(b / 1024).toLocaleString('es-PE', { maximumFractionDigits: 1 })} KB` : mb(b));
const pct = (a, b) => (b ? `${((100 * a) / b).toLocaleString('es-PE', { maximumFractionDigits: 1 })} %` : '—');
const ms = (v) => (v === null || v === undefined ? '—' : v < 1000 ? `${v} ms` : `${(v / 1000).toLocaleString('es-PE', { maximumFractionDigits: 2 })} s`);

// Duraciones largas (tiempo activo del servidor, antigüedad de una operación).
function lapso(v) {
  const s = Math.round(v / 1000);
  if (s < 60) return `${s} s`;
  const m = Math.floor(s / 60);
  if (m < 60) return `${m} min`;
  const h = Math.floor(m / 60);
  if (h < 48) return `${h} h ${m % 60} min`;
  return `${Math.floor(h / 24)} días`;
}

function fechaCorta(iso) {
  return (iso || '').replace('T', ' ').slice(0, 16);
}

function esc(v) {
  return String(v ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

const ESTADOS = { COMPLETADO: 'Completado', FALLIDO: 'Fallido', EJECUTANDO: 'Ejecutando', PASS: 'Aprobada', FAIL: 'Fallida', INCOMPLETO: 'Incompleta' };

function etiqueta(texto, clase = texto) {
  const c = String(clase).normalize('NFD').replace(/[̀-ͯ]/g, '');
  return `<span class="etiqueta-estado e-${esc(c)}">${esc(ESTADOS[texto] || texto)}</span>`;
}

function procesadores(e) {
  if (!e) return '—';
  return e.nucleosFisicos ? `${e.nucleos} hilos de CPU en ${e.nucleosFisicos} núcleos físicos` : `${e.nucleos} procesadores lógicos`;
}

const hilosPorDefecto = () => (estado.entorno ? estado.entorno.nucleos : 4);
const maxHilos = () => (estado.entorno && estado.entorno.maxHilos ? estado.entorno.maxHilos : 16);

function parametrosLegibles(p) {
  const nombres = { hilos: 'hilos', paso: 'paso', criterio: 'criterio', valor: 'valor', archivos: 'archivos', mb: 'MB/archivo', semilla: 'semilla', repeticiones: 'repeticiones', id: 'id', copia: 'copia en' };
  return Object.entries(p || {}).map(([k, v]) => `${nombres[k] || k} ${v}`).join(' · ');
}

async function api(ruta, opciones = {}) {
  const cab = { Accept: 'application/json' };
  if (opciones.body) cab['Content-Type'] = 'application/json';
  const token = sessionStorage.getItem('aquadata-token');
  if (token) cab['X-AquaData-Token'] = token;
  const r = await fetch(ruta, { ...opciones, headers: cab });
  let datos = null;
  try {
    datos = await r.json();
  } catch (e) {
    throw new Error(`Respuesta no válida del servidor (${r.status})`);
  }
  if (r.status === 401) {
    const t = prompt('Este servidor protege las operaciones. Ingrese el token de operación (AQUADATA_TOKEN):');
    if (t) {
      sessionStorage.setItem('aquadata-token', t);
      return api(ruta, opciones);
    }
  }
  if (!r.ok) {
    const err = new Error(datos && datos.error ? datos.error : `Error HTTP ${r.status}`);
    err.status = r.status;
    throw err;
  }
  return datos;
}

function error(e) {
  return `<div class="aviso error" role="alert">${esc(e.message || e)}</div>`;
}

function confirmar(texto) {
  const d = $('#confirmar');
  $('#confirmar-texto').textContent = texto;
  d.showModal();
  return new Promise((res) => {
    d.addEventListener('close', () => res(d.returnValue === 'si'), { once: true });
  });
}

async function catalogos() {
  if (!estado.esquema) estado.esquema = await api('/api/esquema');
  return estado.esquema;
}

function opcionesEstaciones(sel) {
  const lista = estado.estaciones || [];
  return lista.map((e) => `<option value="${e.codigo}" ${String(e.codigo) === String(sel) ? 'selected' : ''}>${esc(e.nombre)}</option>`).join('');
}

// ------------------------------------------------------------------ operación en curso

async function sondearOperacion() {
  clearTimeout(estado.temporizador);
  let siguiente = 5000;
  try {
    const op = await api('/api/operacion');
    const antes = estado.operacion;
    estado.operacion = op;
    pintarOperacion(op);
    if (op.activa) siguiente = 1000;
    if (antes && antes.activa && !op.activa) {
      const d = op.detalle;
      if (d) avisar(d.estado === 'COMPLETADO' ? d.resumen || `${d.tipo} completado` : `${d.tipo} falló: ${d.error}`, d.estado === 'COMPLETADO' ? 'ok' : 'error');
      estado.esquema = null;
      estado.estaciones = null;
      estado.ultima = null;
      if (estado.vista) mostrar(location.hash.slice(1) || 'inicio');
    } else if (op.activa && estado.vista === 'procesamiento') {
      pintarDetalleOperacion(op);
    }
  } catch (e) {
    $('#estado-op').innerHTML = `<div class="caja">${etiqueta('Sin conexión', 'error')} ${esc(e.message)}</div>`;
  }
  estado.temporizador = setTimeout(sondearOperacion, siguiente);
}

// El servidor solo guarda en memoria la operación de su ejecución actual; si se reinició, la cabecera
// muestra la última del historial persistente (resultados/historial.jsonl).
async function ultimaOperacion() {
  if (!estado.ultima) {
    const h = await api('/api/historial?limite=1');
    estado.ultima = h.operaciones[0] || { vacio: true };
  }
  return estado.ultima.vacio ? null : estado.ultima;
}

function textoUltima(u) {
  const hace = Date.now() - new Date(u.fecha).getTime();
  return `Última: <strong>${esc(u.tipo)}</strong> ${u.estado === 'COMPLETADO' ? 'completado' : 'fallido'}, hace ${lapso(Math.max(0, hace))}`;
}

async function pintarOperacion(op) {
  const d = op.detalle;
  const caja = $('#estado-op');
  if (!d) {
    let u = null;
    try {
      u = await ultimaOperacion();
    } catch (e) {
      u = null;
    }
    caja.innerHTML = `<div class="caja">${etiqueta('Disponible', 'ok')} ${u ? textoUltima(u) : 'Sin operaciones registradas'}</div>`;
    return;
  }
  const prog = d.progreso === null || d.progreso === undefined ? null : Math.round(d.progreso * 100);
  caja.innerHTML = `<div class="caja">
      ${etiqueta(op.activa ? 'Ejecutando' : d.estado === 'COMPLETADO' ? 'Completado' : 'Fallido', d.estado)}
      <strong>${esc(d.tipo)}</strong> · ${ms(d.duracionMs)}
      <div class="tenue">${esc(op.activa ? d.etapa : d.resumen || d.error || '')}</div>
      ${op.activa ? `<div class="barra" role="progressbar" aria-valuenow="${prog ?? 0}" aria-valuemin="0" aria-valuemax="100"><span style="width:${prog ?? 5}%"></span></div>
      <div class="tenue">${d.tareasTotal ? `${d.tareasHechas}/${d.tareasTotal} tareas de la etapa` : 'preparando'}</div>` : ''}
    </div>`;
}

function pintarDetalleOperacion(op) {
  const caja = $('#detalle-op');
  if (!caja) return;
  const d = op.detalle;
  if (!d) {
    const u = estado.ultima && !estado.ultima.vacio ? estado.ultima : null;
    caja.innerHTML = `<p class="vacio">No hay operaciones en curso ni lanzadas desde que el servidor arrancó.</p>
      ${u ? `<dl class="pares">
        <dt>Última registrada</dt><dd><strong>${esc(u.tipo)}</strong> ${etiqueta(u.estado)}</dd>
        <dt>Fecha</dt><dd class="num">${esc(fechaCorta(u.fecha))}</dd>
        <dt>Duración</dt><dd class="num">${ms(u.duracionMs)}</dd>
        <dt>Resultado</dt><dd>${esc(u.resumen || u.error || '')}</dd>
      </dl><p><a href="#reportes">Ver el historial completo</a></p>` : ''}`;
    return;
  }
  caja.innerHTML = `
    <dl class="pares">
      <dt>Operación</dt><dd><strong>${esc(d.tipo)}</strong> ${etiqueta(d.estado)}</dd>
      <dt>Etapa</dt><dd>${esc(d.etapa)}</dd>
      <dt>Tareas</dt><dd class="num">${d.tareasTotal ? `${d.tareasHechas} de ${d.tareasTotal}` : '—'}</dd>
      <dt>Duración</dt><dd class="num">${ms(d.duracionMs)}</dd>
      <dt>Parámetros</dt><dd>${esc(parametrosLegibles(d.parametros))}</dd>
      ${d.resumen ? `<dt>Resultado</dt><dd>${esc(d.resumen)}</dd>` : ''}
      ${d.error ? `<dt>Error</dt><dd>${error(d.error)}</dd>` : ''}
    </dl>
    <h3 style="margin:1rem 0 .4rem">Registro de la operación (líneas reales, con el hilo que las emitió)</h3>
    <pre class="log" id="log-op">${esc((d.logs || []).join('\n')) || 'Sin líneas todavía.'}</pre>`;
  const log = $('#log-op');
  log.scrollTop = log.scrollHeight;
}

async function lanzar(cuerpo, aviso) {
  if (aviso && !(await confirmar(aviso))) return;
  try {
    await api('/api/operaciones', { method: 'POST', body: JSON.stringify({ ...cuerpo, confirmar: Boolean(aviso) }) });
    location.hash = '#procesamiento';
    sondearOperacion();
  } catch (e) {
    avisar(e.message, 'error');
  }
}

// ------------------------------------------------------------------ vistas

async function vInicio(v) {
  const [est, hist] = await Promise.all([api('/api/estado'), api('/api/historial?limite=6')]);
  const r = est.repositorio;
  if (!r.existe) {
    v.innerHTML = `<div class="panel vacio">
        <h2>Aún no hay repositorio</h2>
        <p>Genere la bitácora de monitoreo (archivos F001..Fn) desde Procesamiento.</p>
        <p><a class="boton" href="#procesamiento">Ir a Procesamiento</a></p>
      </div>`;
    return;
  }
  const archivos = await api('/api/archivos');
  v.innerHTML = `
    <div class="rejilla k">
      ${kpi('Archivos', n(r.archivos), `F001 a F${String(r.archivos).padStart(3, '0')}`)}
      ${kpi('Registros activos', n(r.registrosActivos), `de ${n(r.registrosTotales)} ranuras ocupadas`)}
      ${kpi('Eliminados lógicos', n(r.eliminadosLogicos), r.eliminadosLogicos ? `${mb(r.bytesEliminados)} por recuperar con PACK` : 'nada pendiente de PACK')}
      ${kpi('Datos en disco', mb(r.tamanoDatos), `ranura W = ${r.anchoRanura} bytes`)}
      ${kpi('Relleno de ranuras', pct(r.bytesRelleno, r.tamanoDatos), `${mb(r.bytesRelleno)}: costo del acceso directo`)}
      ${kpi('Índice', r.indiceVigente ? 'Vigente' : 'Pendiente', r.indiceVigente ? `${mb(r.tamanoIndice)} · 5 columnas en indice.idx` : r.problemaIndice || 'ejecute INDEX tras el último cambio')}
    </div>
    <div class="rejilla dos">
      <section class="panel">
        <h2>Ocupación por archivo</h2>
        <div class="grafico">${graficoArchivos(archivos.archivos)}</div>
        <div class="leyenda"><span><i style="background:var(--agua)"></i>Datos útiles (activos)</span>
          <span><i style="background:var(--menta)"></i>Relleno de ranura</span>
          <span><i style="background:var(--peligro)"></i>Ranuras eliminadas</span></div>
      </section>
      <section class="panel">
        <h2>Actividad reciente</h2>
        ${tablaHistorial(hist.operaciones, true)}
      </section>
    </div>
    <section class="panel">
      <h2>Entorno de ejecución</h2>
      <dl class="pares">
        <dt>Servidor</dt><dd>${esc(est.entorno.host)} · ${esc(est.entorno.so)} (${esc(est.entorno.arquitectura)})</dd>
        <dt>Despliegue</dt><dd>${esc(est.entorno.despliegue)}</dd>
        <dt>CPU</dt><dd>${esc(procesadores(est.entorno))}${est.entorno.cpu ? ` · ${esc(est.entorno.cpu)}` : ''}</dd>
        <dt>Java</dt><dd>${esc(est.entorno.java)} · heap máximo ${mb(est.entorno.memoriaMaxMB * 1048576)}</dd>
        <dt>Última escritura del catálogo</dt><dd>${esc(r.ultimaOperacion)} · ${esc(r.actualizado)}</dd>
        <dt>Carpeta de datos</dt><dd class="mono">${esc(r.ruta)}</dd>
      </dl>
    </section>`;
}

function kpi(etiquetaTexto, valor, nota) {
  return `<div class="panel kpi"><div class="etiqueta">${esc(etiquetaTexto)}</div><div class="valor num">${valor}</div><div class="nota">${esc(nota)}</div></div>`;
}

function graficoArchivos(lista) {
  if (!lista.length) return '<p class="vacio">Sin archivos.</p>';
  const max = Math.max(...lista.map((a) => a.tamano));
  const ancho = (x) => `${Math.max(0, (100 * x) / max).toFixed(2)}%`;
  return `<div class="barras" role="img" aria-label="Ocupación de cada archivo">${lista.map((a) => {
    const eliminados = a.bytesEliminados;
    const util = a.bytesUtiles * (a.activos / Math.max(1, a.total));
    const relleno = Math.max(0, a.tamano - util - eliminados);
    return `<div class="barra-fila">
        <span class="mono">${esc(a.nombre)}</span>
        <div class="pila" title="${esc(a.nombre)}: ${n(a.activos)} activos, ${n(a.eliminados)} eliminados">
          <i style="width:${ancho(util)};background:var(--agua)"></i><i style="width:${ancho(relleno)};background:var(--menta)"></i><i style="width:${ancho(eliminados)};background:var(--peligro)"></i>
        </div>
        <span class="num">${mb(a.tamano)}</span>
      </div>`;
  }).join('')}</div>`;
}

function tablaHistorial(ops, corta) {
  if (!ops || !ops.length) return '<p class="vacio">Todavía no hay operaciones registradas.</p>';
  return `<div class="tabla"><table>
      <thead><tr><th>Fecha</th><th>Operación</th><th>Estado</th><th class="d">Duración</th>${corta ? '' : '<th>Resultado</th>'}</tr></thead>
      <tbody>${ops.map((o) => `<tr>
        <td class="num">${esc((o.fecha || '').replace('T', ' ').slice(0, 19))}</td>
        <td><strong>${esc(o.tipo)}</strong>${corta ? '' : `<div class="tenue">${esc(parametrosLegibles(o.parametros))}</div>`}</td>
        <td>${etiqueta(o.estado)}</td>
        <td class="d num">${ms(o.duracionMs)}</td>
        ${corta ? '' : `<td>${esc(o.resumen || o.error || '')}</td>`}</tr>`).join('')}</tbody></table></div>`;
}

async function cargarEstaciones() {
  if (!estado.estaciones) {
    const r = await api('/api/estaciones');
    estado.estaciones = r.estaciones;
  }
  return estado.estaciones;
}

async function vMediciones(v, params) {
  const esq = await catalogos();
  try {
    await cargarEstaciones();
  } catch (e) {
    estado.estaciones = [];
  }
  const campo = params.get('campo') || 'estacion';
  v.innerHTML = `
    <section class="panel">
      <h2>Consulta por índice</h2>
      <form class="fila" id="f-consulta">
        <label>Campo indexado
          <select name="campo" id="c-campo">
            ${[['estacion', 'Estación'], ['parametro', 'Parámetro'], ['fecha', 'Rango de fechas'], ['cuenca', 'Cuenca'], ['id', 'Id de registro']]
              .map(([k, t]) => `<option value="${k}" ${k === campo ? 'selected' : ''}>${t}</option>`).join('')}
          </select>
        </label>
        <span id="c-valor" class="fila"></span>
        <label>Resultados <input type="number" name="limite" min="1" max="200" value="${esc(params.get('limite') || 25)}"></label>
        <button class="boton">Consultar</button>
      </form>
      <p class="tenue" style="margin:.7rem 0 0">Cada consulta ubica el rango con dos búsquedas binarias en la columna del índice, lee las entradas consecutivas y trae cada registro con un único seek a su ranura. El índice solo contiene registros activos: purgar o eliminar lo reconstruye.</p>
    </section>
    <section class="panel" id="c-resultado"><p class="cargando">Consultando el índice…</p></section>
    ${panelSerie(esq, params.get('serie') || params.get('clave') || 110, params.get('parametro') || 2)}`;
  $('#f-serie').addEventListener('submit', (e) => {
    e.preventDefault();
    cargarSerie(e.target);
  });
  cargarSerie($('#f-serie'));
  const valor = () => {
    const c = $('#c-campo').value;
    const caja = $('#c-valor');
    if (c === 'estacion') caja.innerHTML = `<label>Estación <select name="clave">${opcionesEstaciones(params.get('clave') || 110)}</select></label>`;
    else if (c === 'parametro') caja.innerHTML = `<label>Parámetro <select name="clave">${esq.parametros.map((p) => `<option value="${p.codigo}" ${String(p.codigo) === params.get('clave') ? 'selected' : ''}>${esc(p.nombre)}</option>`).join('')}</select></label>`;
    else if (c === 'cuenca') caja.innerHTML = `<label>Cuenca <select name="clave">${esq.cuencas.map((k) => `<option value="${k.codigo}">${esc(k.nombre)}</option>`).join('')}</select></label>`;
    else if (c === 'id') caja.innerHTML = `<label>Id <input name="clave" inputmode="numeric" required value="${esc(params.get('clave') || '10000000013')}"></label>`;
    else caja.innerHTML = `<label>Desde <input type="datetime-local" name="desde" value="${esc(params.get('desde') || '2025-01-02T08:00')}"></label>
        <label>Hasta <input type="datetime-local" name="hasta" value="${esc(params.get('hasta') || '2025-01-02T08:59')}"></label>`;
  };
  $('#c-campo').addEventListener('change', valor);
  valor();
  const ejecutar = async (saltar = 0) => {
    const datos = new URLSearchParams(new FormData($('#f-consulta')));
    if (saltar) datos.set('saltar', saltar);
    const caja = $('#c-resultado');
    caja.innerHTML = '<p class="cargando">Consultando el índice…</p>';
    try {
      const r = await api(`/api/consultas?${datos}`);
      caja.innerHTML = `
        <div class="fila" style="justify-content:space-between">
          <h2>${n(r.total)} coincidencias en la columna <span class="mono">${esc(r.consulta.campo)}</span></h2>
          <span class="tenue num" title="Una búsqueda binaria para cada extremo del rango; luego se leen las entradas consecutivas de la columna">${n(r.sondeosBusqueda)} sondeos de búsqueda binaria (2 × ⌈log₂ ${n(r.indice.entradas)}⌉ = ${2 * Math.ceil(r.log2Entradas)}) · ${ms(r.ms)} en el servidor${r.omitidosEliminados ? ` · ${n(r.omitidosEliminados)} eliminados omitidos` : ''}</span>
        </div>
        ${tablaRegistros(r.resultados)}
        ${r.siguiente !== null ? `<p><button class="boton secundario" id="c-mas">Siguientes resultados</button></p>` : ''}`;
      const mas = $('#c-mas');
      if (mas) mas.addEventListener('click', () => ejecutar(r.siguiente));
    } catch (e) {
      caja.innerHTML = error(e) + (e.status === 409 ? '<p><a href="#indices">Ver estado del índice</a></p>' : '');
    }
  };
  $('#f-consulta').addEventListener('submit', (e) => {
    e.preventDefault();
    ejecutar();
  });
  ejecutar();
}

function valorRegistro(r) {
  if (r.tipo === 'MEDICION') {
    const v = r.detalle.valor;
    return `${Math.abs(v) < 0.1 && v !== 0 ? v.toFixed(4) : v.toFixed(2)} ${esc(r.detalle.unidad)}`;
  }
  if (r.tipo === 'ALERTA') return esc(r.detalle.mensaje);
  return `${esc(r.detalle.distrito)} · ${n(r.detalle.altitud)} msnm`;
}

function tablaRegistros(lista, conPosicion) {
  if (!lista.length) return '<p class="vacio">Sin registros activos para esta consulta.</p>';
  return `<div class="tabla"><table>
    <thead><tr>${conPosicion ? '<th class="d">Pos.</th>' : ''}<th>Tipo</th><th>Fecha (Lima)</th><th>Estación</th><th>Parámetro</th><th>Valor / detalle</th><th>Nivel</th><th>Ubicación</th><th class="d">Bytes</th></tr></thead>
    <tbody>${lista.map((r) => `<tr class="${r.marca === 'ELIMINADO' ? 'eliminado' : ''}">
      ${conPosicion ? `<td class="d num">${n(r.ubicacion.posicion)}</td>` : ''}
      <td>${esc(r.tipo)}${r.marca === 'ELIMINADO' ? ` ${etiqueta('ELIMINADO')}` : ''}</td>
      <td class="num">${esc(r.fecha)}</td>
      <td>${esc(r.estacionNombre)}</td>
      <td>${esc(r.parametroNombre)}</td>
      <td>${valorRegistro(r)}</td>
      <td>${r.nivelNombre ? etiqueta(r.nivelNombre) : '—'}</td>
      <td class="mono">${esc(r.ubicacion.archivoNombre)}@${n(r.ubicacion.offset)}</td>
      <td class="d num" title="${r.relleno} bytes de relleno en la ranura">${r.longitud}</td>
    </tr>`).join('')}</tbody></table></div>`;
}

async function vEstaciones(v) {
  const r = await api('/api/estaciones');
  estado.estaciones = r.estaciones;
  if (!r.estaciones.length) {
    v.innerHTML = '<div class="panel vacio">No hay repositorio todavía. Genere los datos en Procesamiento.</div>';
    return;
  }
  v.innerHTML = `
    <section class="panel">
      <h2>Mapa del cauce</h2>
      ${mapaEstaciones(r.estaciones)}
    </section>
    <section class="panel">
      <h2>Perfil longitudinal</h2>
      ${perfilCauce(r.estaciones)}
      <p class="tenue">Datos leídos del repositorio: ${esc(r.fuente)}. Coordenadas y altitudes referenciales, no oficiales.</p>
    </section>
    <div class="rejilla dos">
      ${r.estaciones.map((e) => `<article class="panel estacion-tarjeta c${e.cuenca}">
        <h3>${esc(e.nombre)}</h3>
        <p class="tenue">${esc(e.distrito)} · ${esc(e.cuencaNombre)} · ${n(e.altitud)} msnm</p>
        <p>${esc(e.descripcion)}</p>
        <p class="num">${e.registros === null || e.registros === undefined ? 'Registros: requiere índice' : `${n(e.registros)} registros en la bitácora`}</p>
        <a href="#mediciones?campo=estacion&clave=${e.codigo}&serie=${e.codigo}">Ver mediciones y serie</a>
      </article>`).join('')}
    </div>`;
}

async function vArchivos(v, params) {
  const r = await api('/api/archivos');
  if (!r.archivos.length) {
    v.innerHTML = '<div class="panel vacio">No hay archivos de datos. Genere la bitácora en Procesamiento.</div>';
    return;
  }
  const sel = Number(params.get('archivo') || 1);
  v.innerHTML = `
    <section class="panel">
      <h2>Catálogo de componentes (metadata.cat)</h2>
      <div class="tabla"><table>
        <thead><tr><th>Archivo</th><th class="d">Tamaño</th><th class="d">Ranuras</th><th class="d">Activos</th><th class="d">Eliminados</th><th class="d">Relleno</th><th class="d">Gen.</th><th>Rango de id</th><th></th></tr></thead>
        <tbody>${r.archivos.map((a) => `<tr>
          <td class="mono">${esc(a.nombre)}</td><td class="d num">${mb(a.tamano)}</td><td class="d num">${n(a.total)}</td>
          <td class="d num">${n(a.activos)}</td><td class="d num">${n(a.eliminados)}</td>
          <td class="d num">${pct(a.bytesRelleno, a.tamano)}</td><td class="d num">${a.generacion}</td>
          <td class="mono num">${a.idMin} – ${a.idMax}</td>
          <td><a href="#archivos?archivo=${a.num}">Explorar</a></td></tr>`).join('')}</tbody>
        <tfoot><tr><th>Total</th><th class="d">${mb(r.totalTamano)}</th><th class="d">${n(r.totalRegistros)}</th><th class="d">${n(r.totalActivos)}</th><th></th><th class="d">${pct(r.totalRelleno, r.totalTamano)}</th><th></th><th></th><th></th></tr></tfoot>
      </table></div>
    </section>
    <section class="panel">
      <h2>Acceso directo por posición</h2>
      <form class="fila" id="f-pos">
        <label>Archivo <select name="archivo">${r.archivos.map((a) => `<option value="${a.num}" ${a.num === sel ? 'selected' : ''}>${esc(a.nombre)}</option>`).join('')}</select></label>
        <label>Posición <input type="number" name="pos" min="1" value="${esc(params.get('pos') || 1)}"></label>
        <button class="boton">Leer registro</button>
      </form>
      <div id="pos-resultado" style="margin-top:.8rem"></div>
    </section>
    <section class="panel">
      <h2>Ranuras de ${esc(r.archivos[sel - 1] ? r.archivos[sel - 1].nombre : '')}</h2>
      <div id="ranuras"><p class="cargando">Leyendo ranuras…</p></div>
    </section>`;
  $('#f-pos').addEventListener('submit', async (e) => {
    e.preventDefault();
    const caja = $('#pos-resultado');
    try {
      const d = await api(`/api/registro?${new URLSearchParams(new FormData(e.target))}`);
      caja.innerHTML = `<div class="formula mono">${esc(d.formula)}</div>${tablaRegistros([d.registro], true)}`;
    } catch (err) {
      caja.innerHTML = error(err);
    }
  });
  const pagina = async (desde) => {
    const caja = $('#ranuras');
    try {
      const d = await api(`/api/archivos/${sel}/registros?desde=${desde}&limite=20`);
      caja.innerHTML = `${tablaRegistros(d.registros, true)}
        <div class="fila" style="margin-top:.6rem">
          ${desde > 0 ? '<button class="boton secundario" id="r-ant">Anteriores</button>' : ''}
          ${d.siguiente !== null ? '<button class="boton secundario" id="r-sig">Siguientes</button>' : ''}
          <span class="tenue">Ranuras ${n(desde + 1)}–${n(desde + d.leidos)} de ${n(d.archivo.total)} · W = ${d.archivo.anchoRanura} bytes</span>
        </div>`;
      if ($('#r-ant')) $('#r-ant').addEventListener('click', () => pagina(Math.max(0, desde - 20)));
      if ($('#r-sig')) $('#r-sig').addEventListener('click', () => pagina(d.siguiente));
    } catch (err) {
      caja.innerHTML = error(err);
    }
  };
  pagina(0);
}

async function vIndices(v) {
  const r = await api('/api/indices');
  v.innerHTML = `
    <section class="panel">
      <h2>Columnas del índice</h2>
      <div class="tabla"><table>
        <thead><tr><th>Campo</th><th>Hilo que la construye</th><th>Tipo</th><th>Uso en el monitoreo</th><th class="d">Entradas</th><th class="d">Tamaño</th><th>Estado</th></tr></thead>
        <tbody>${r.indices.map((i) => `<tr>
          <td class="mono">${esc(i.campo)}</td><td class="mono">${esc(i.hilo)}</td><td>${esc(i.tipo)}</td><td>${esc(i.proposito)}</td>
          <td class="d num">${n(i.entradas)}</td><td class="d num">${mb(i.tamano)}</td>
          <td>${!i.construido ? etiqueta('No construido', 'pendiente') : i.actualizado ? etiqueta('Vigente', 'ok') : etiqueta('Obsoleto', 'obsoleto')}</td></tr>`).join('')}</tbody>
      </table></div>
      <p class="tenue">Archivo único <span class="mono">${esc(r.archivo)}</span> · ${mb(r.tamanoArchivo)} · generación de datos ${r.generacionDatos}. Cada entrada mide 16 bytes (clave + ubicación = archivo &lt;&lt; 48 | offset).</p>
    </section>
    <div class="rejilla dos">
      <section class="panel">
        <h2>Cómo se construye INDEX()</h2>
        <p><strong>Fase 1 · paralelismo de datos.</strong> Las ranuras de F1..Fn se reparten en tramos de 262 144 ranuras. Los hilos trabajadores toman tramos de una cola sincronizada, extraen las 5 claves de cada registro activo, ordenan con merge sort propio y vuelcan un run por campo.</p>
        <p><strong>Fase 2 · paralelismo funcional.</strong> Cinco hilos, uno por índice, fusionan sus runs con un montículo propio y escriben su columna en el mismo archivo, en regiones disjuntas.</p>
      </section>
      <section class="panel">
        <h2>Reconstruir el índice</h2>
        <form class="fila" id="f-index">
          <label>Hilos de la fase 1 <input type="number" name="hilos" min="1" max="${maxHilos()}" value="${hilosPorDefecto()}"></label>
          <button class="boton">Ejecutar INDEX</button>
        </form>
        <p class="tenue">El valor inicial es el número de hilos de CPU del servidor (${esc(procesadores(estado.entorno))}). Con 1 hilo todo se ejecuta en serie: es la referencia para comparar (ver Reportes).</p>
      </section>
    </div>`;
  $('#f-index').addEventListener('submit', (e) => {
    e.preventDefault();
    lanzar({ tipo: 'index', hilos: Number(e.target.hilos.value) });
  });
}

async function vProcesamiento(v) {
  const esq = await catalogos();
  try {
    await cargarEstaciones();
  } catch (e) {
    estado.estaciones = [];
  }
  v.innerHTML = `
    <div class="rejilla dos">
      <section class="panel">
        <h2>Operación actual</h2>
        <div id="detalle-op"><p class="cargando">Consultando…</p></div>
      </section>
      <div>
        <section class="panel">
          <h2>INDEX y verificación</h2>
          <form class="fila" id="f-op-index">
            <label>Hilos <input type="number" name="hilos" min="1" max="${maxHilos()}" value="${hilosPorDefecto()}"></label>
            <button class="boton" data-tipo="index">INDEX</button>
            <button class="boton secundario" data-tipo="verificar">Verificar</button>
            <button class="boton secundario" data-tipo="recuperar">Recuperar</button>
          </form>
        </section>
        <section class="panel">
          <h2>Purga lógica (marca, no borra)</h2>
          <p class="tenue">Marca los registros y reconstruye el índice sin ellos. Las ranuras siguen ocupadas hasta el PACK.</p>
          <form class="fila" id="f-purgar">
            <label>Criterio
              <select name="criterio" id="p-criterio">
                <option value="estacion">Estación dada de baja</option>
                <option value="parametro">Parámetro invalidado</option>
                <option value="nivel">Nivel</option>
                <option value="antes">Retención: anteriores a</option>
              </select>
            </label>
            <span id="p-valor" class="fila"></span>
            <button class="boton">Purgar</button>
          </form>
        </section>
        <section class="panel">
          <h2>PACK() y eliminación puntual</h2>
          <form class="fila" id="f-pack">
            <label>Hilos <input type="number" name="hilos" min="1" max="${maxHilos()}" value="${hilosPorDefecto()}"></label>
            <button class="boton peligro">PACK + reindexar</button>
          </form>
          <form class="fila" id="f-eliminar" style="margin-top:.8rem">
            <label>Id <input name="id" inputmode="numeric" required placeholder="10000000013"></label>
            <button class="boton secundario">Eliminar registro</button>
          </form>
        </section>
        <section class="panel">
          <h2>Generar la bitácora</h2>
          <form class="fila" id="f-generar">
            <label>Archivos <input type="number" name="archivos" min="1" max="999" value="5"></label>
            <label>MB por archivo <input type="number" name="mb" min="1" value="16"></label>
            <label>Semilla <input type="number" name="semilla" value="2026"></label>
            <button class="boton peligro">Generar</button>
          </form>
          <p class="tenue">Reemplaza todo el repositorio actual.</p>
        </section>
      </div>
    </div>`;
  const valor = () => {
    const c = $('#p-criterio').value;
    const caja = $('#p-valor');
    if (c === 'estacion') caja.innerHTML = `<label>Estación <select name="valor">${opcionesEstaciones(103)}</select></label>`;
    else if (c === 'parametro') caja.innerHTML = `<label>Parámetro <select name="valor">${esq.parametros.filter((p) => p.codigo > 0).map((p) => `<option value="${p.codigo}">${esc(p.nombre)}</option>`).join('')}</select></label>`;
    else if (c === 'nivel') caja.innerHTML = `<label>Nivel <select name="valor">${esq.niveles.map((x) => `<option value="${x.codigo}">${esc(x.nombre)}</option>`).join('')}</select></label>`;
    else caja.innerHTML = '<label>Fecha <input type="date" name="valor" value="2025-01-02" required></label>';
  };
  $('#p-criterio').addEventListener('change', valor);
  valor();
  $('#f-op-index').addEventListener('submit', (e) => {
    e.preventDefault();
    lanzar({ tipo: e.submitter.dataset.tipo, hilos: Number(e.target.hilos.value) });
  });
  $('#f-purgar').addEventListener('submit', (e) => {
    e.preventDefault();
    const f = new FormData(e.target);
    const campo = e.target.valor;
    const legible = campo.tagName === 'SELECT' ? campo.options[campo.selectedIndex].text : f.get('valor');
    const criterio = { estacion: 'de la estación', parametro: 'del parámetro', nivel: 'con nivel', antes: 'anteriores a' }[f.get('criterio')];
    lanzar({ tipo: 'purgar', criterio: f.get('criterio'), valor: f.get('valor') },
      `Se marcarán como eliminados los registros ${criterio} ${legible}. El índice se reconstruye sin ellos; seguirán en disco hasta ejecutar PACK.`);
  });
  $('#f-pack').addEventListener('submit', (e) => {
    e.preventDefault();
    lanzar({ tipo: 'pack', hilos: Number(e.target.hilos.value) },
      'PACK elimina físicamente los registros marcados y reescribe F1..Fn. Los índices se reconstruyen al terminar. No se puede deshacer.');
  });
  $('#f-eliminar').addEventListener('submit', (e) => {
    e.preventDefault();
    lanzar({ tipo: 'eliminar', id: e.target.id.value.trim() }, `Se marcará como eliminado el registro ${e.target.id.value.trim()} y se reconstruirá el índice sin él.`);
  });
  $('#f-generar').addEventListener('submit', (e) => {
    e.preventDefault();
    const f = new FormData(e.target);
    lanzar({ tipo: 'generar', archivos: Number(f.get('archivos')), mb: Number(f.get('mb')), semilla: Number(f.get('semilla')) },
      `Se borrará el repositorio actual y se generarán ${f.get('archivos')} archivos de ${f.get('mb')} MB.`);
  });
  try {
    await ultimaOperacion();
  } catch (e) {
    estado.ultima = null;
  }
  pintarDetalleOperacion(await api('/api/operacion'));
}

async function vMonitoreo(v) {
  const m = await api('/api/monitoreo');
  const porc = (x) => (x === null || x === undefined ? 'No disponible' : `${(x * 100).toFixed(0)} %`);
  const gb = (v) => `${(v / 1024).toLocaleString('es-PE', { maximumFractionDigits: 1 })} GB`;
  v.innerHTML = `
    <div class="rejilla k">
      ${kpi('CPU del sistema', porc(m.cpuSistema), procesadores(m.entorno))}
      ${kpi('CPU de AquaData', porc(m.cpuProceso), 'proceso de la JVM')}
      ${kpi('Heap usado', mb(m.memoriaHeapUsadaMB * 1048576), `de ${gb(m.memoriaHeapMaxMB)} máximo`)}
      ${kpi('Memoria del servidor', m.memoriaSistemaMB ? gb(m.memoriaSistemaMB - m.memoriaSistemaLibreMB) : '—', m.memoriaSistemaMB ? `en uso de ${gb(m.memoriaSistemaMB)}` : 'no expuesta')}
      ${kpi('Disco libre', gb(m.discoLibreMB), `de ${gb(m.discoTotalMB)} en la carpeta de datos`)}
      ${kpi('Carga del sistema', m.cargaSistema === null ? 'No expuesta' : m.cargaSistema.toLocaleString('es-PE', { maximumFractionDigits: 2 }), m.cargaSistema === null ? 'Windows no la publica' : `promedio de 1 min · ${m.nucleos} hilos de CPU`)}
    </div>
    <section class="panel">
      <h2>CPU en los últimos minutos</h2>
      ${graficoHistorial(m.historialCpu || [])}
    </section>
    <div class="rejilla dos">
      <section class="panel">
        <h2>Hilos de AquaData ahora (${n(m.hilosJvmActivos)} en la JVM, pico ${n(m.picoHilosJvm)})</h2>
        ${tablaHilos(m.hilos)}
        <p class="tenue">Durante INDEX aparecen <span class="mono">index-N</span> (tramos de datos) y luego <span class="mono">indice-id</span>, <span class="mono">indice-estacion</span>… (un hilo por índice). Los <span class="mono">http-N</span> atienden las solicitudes de esta interfaz.</p>
      </section>
      <section class="panel">
        <h2>Últimas operaciones</h2>
        ${tablaHistorial(m.ultimasOperaciones, true)}
      </section>
    </div>
    <p class="tenue">Servidor ${esc(m.entorno.host)} · ${esc(m.entorno.despliegue)} · en ejecución desde hace ${lapso(m.tiempoActivoMs)}. Se actualiza cada 2 s.</p>`;
  estado.refresco = setTimeout(() => {
    if (estado.vista === 'monitoreo') mostrar('monitoreo', true);
  }, 2000);
}

async function vReportes(v) {
  const [b, e2e, hist, art] = await Promise.all([api('/api/benchmark'), api('/api/e2e'), api('/api/historial?limite=30'), api('/api/artefactos')]);
  v.innerHTML = `
    <section class="panel">
      <h2>Benchmark: serial vs paralelo</h2>
      ${b.disponible ? `
        <div class="rejilla bench">
          <div class="grafico">${graficoSpeedup(b.filas)}</div>
          <div class="tabla"><table>
            <thead><tr><th class="d">Hilos</th><th class="d">INDEX</th><th class="d">Fase 1</th><th class="d">Fase 2</th><th class="d">Speedup</th><th class="d">PACK</th><th class="d">Speedup</th><th title="SHA-256 de indice.idx igual al de la corrida con 1 hilo">Índice</th></tr></thead>
            <tbody>${b.filas.map((f) => `<tr><td class="d num">${f.hilos}</td><td class="d num">${ms(f.indexMs)}</td>
              <td class="d num">${ms(f.indexFase1Ms)}</td><td class="d num">${ms(f.indexFase2Ms)}</td><td class="d num"><strong>${f.indexSpeedup.toFixed(2)}×</strong></td>
              <td class="d num">${ms(f.packMs)}</td><td class="d num"><strong>${f.packSpeedup.toFixed(2)}×</strong></td>
              <td>${f.igualASerial === undefined ? '—' : f.igualASerial ? etiqueta('Idéntico', 'ok') : etiqueta('Distinto', 'error')}</td></tr>`).join('')}</tbody>
          </table></div>
        </div>
        <p class="tenue">resultados/benchmark.csv · ${esc(b.modificado)} · ${b.filas[0].almacenamiento ? `datos en <strong>${esc(b.filas[0].almacenamiento)}</strong>` : 'sistema de archivos no registrado'} · mejor de varias corridas sobre los mismos datos. Fase 1 reparte tramos de ranuras entre los hilos pedidos; con más de un hilo, la fase 2 usa cinco, uno por índice (con 1 hilo es serial), e incluye la escritura sincronizada de <span class="mono">indice.idx</span>. ${esc(notaAlmacenamiento(b.filas[0].almacenamiento))}</p>`
      : '<p class="vacio">Aún no hay benchmark. Ejecútelo con el formulario de abajo.</p>'}
      <form class="fila" id="f-bench">
        <label>Hilos a comparar <input name="hilos" value="${esc(listaHilosPorDefecto())}"></label>
        <label>Repeticiones <input type="number" name="repeticiones" min="1" max="10" value="3"></label>
        <button class="boton secundario">Ejecutar benchmark</button>
      </form>
    </section>
    <section class="panel">
      <h2>Prueba E2E</h2>
      ${e2e.disponible ? `<p>${etiqueta(e2e.resultado)} ${esc(e2e.archivo)} · ${esc(e2e.fecha)}</p>
        <details><summary>Ver artefacto completo</summary><pre class="log">${esc(e2e.texto)}</pre></details>`
      : '<p class="vacio">No hay artefacto E2E todavía.</p>'}
      <form class="fila" id="f-e2e" style="margin-top:.8rem">
        <label>Archivos <input type="number" name="archivos" min="2" max="64" value="5"></label>
        <label>MB por archivo <input type="number" name="mb" min="2" value="16"></label>
        <button class="boton secundario">Ejecutar E2E</button>
      </form>
      <p class="tenue">La prueba usa una carpeta aparte (datos_e2e) y no modifica el repositorio principal.</p>
    </section>
    <section class="panel">
      <h2>Historial de operaciones</h2>
      ${tablaHistorial(hist.operaciones, false)}
    </section>
    <section class="panel">
      <h2>Artefactos de evidencia</h2>
      ${art.artefactos.length ? `<ul>${art.artefactos.map((a) => `<li><a href="/resultados/${encodeURIComponent(a.nombre)}" target="_blank" rel="noopener">${esc(a.nombre)}</a> <span class="tenue">${tamano(a.tamano)} · ${esc(a.modificado)}</span></li>`).join('')}</ul>` : '<p class="vacio">Sin artefactos.</p>'}
    </section>`;
  $('#f-bench').addEventListener('submit', (e) => {
    e.preventDefault();
    lanzar({ tipo: 'benchmark', hilos: e.target.hilos.value, repeticiones: Number(e.target.repeticiones.value) },
      'El benchmark reconstruye el índice varias veces y puede tardar varios minutos.');
  });
  $('#f-e2e').addEventListener('submit', (e) => {
    e.preventDefault();
    lanzar({ tipo: 'e2e', archivos: Number(e.target.archivos.value), mb: Number(e.target.mb.value) });
  });
}

function listaHilosPorDefecto() {
  const l = [];
  for (let h = 1; h <= hilosPorDefecto(); h *= 2) l.push(h);
  if (l[l.length - 1] !== hilosPorDefecto()) l.push(hilosPorDefecto());
  return l.join(',');
}

function notaAlmacenamiento(tipo) {
  if (tipo === 'tmpfs') return 'La copia en memoria aísla la CPU: en el disco administrado de la VM la escritura final de INDEX y PACK queda limitada por el ancho de banda del disco y oculta el paralelismo.';
  if (!tipo) return '';
  return 'En disco, la escritura sincronizada al final de INDEX y de PACK no se paraleliza; cuanto más lento el disco, menor el speedup total aunque la fase 1 escale.';
}

function graficoSpeedup(filas) {
  const maxH = Math.max(...filas.map((f) => f.hilos));
  const maxS = Math.max(2, 1.3 * Math.max(...filas.map((f) => Math.max(f.indexSpeedup, f.packSpeedup))));
  const tope = Math.min(maxH, maxS);
  const X = (h) => 40 + (300 * (h - 1)) / Math.max(1, maxH - 1);
  const Y = (s) => 190 - (170 * s) / maxS;
  const linea = (k, color) => `<polyline fill="none" stroke="${color}" stroke-width="2.5" points="${filas.map((f) => `${X(f.hilos)},${Y(f[k])}`).join(' ')}"></polyline>
      ${filas.map((f) => `<circle cx="${X(f.hilos)}" cy="${Y(f[k])}" r="3.5" fill="${color}"><title>${f.hilos} hilos: ${f[k].toFixed(2)}x</title></circle>`).join('')}`;
  return `<svg viewBox="0 0 360 226" role="img" aria-label="Speedup de INDEX y PACK por cantidad de hilos">
      <line x1="40" y1="190" x2="345" y2="190" stroke="var(--borde)"></line>
      <line x1="40" y1="15" x2="40" y2="190" stroke="var(--borde)"></line>
      <line x1="${X(1)}" y1="${Y(1)}" x2="${X(tope)}" y2="${Y(tope)}" stroke="var(--tenue)" stroke-dasharray="4 4"></line>
      ${filas.map((f) => `<text x="${X(f.hilos)}" y="205" text-anchor="middle">${f.hilos}</text>`).join('')}
      ${[1, 2, 3, 4, 6, 8].filter((s) => s <= maxS).map((s) => `<line x1="40" x2="345" y1="${Y(s)}" y2="${Y(s)}" stroke="var(--borde)" stroke-dasharray="2 4"></line><text x="34" y="${Y(s) + 4}" text-anchor="end">${s}×</text>`).join('')}
      <text x="34" y="194" text-anchor="end">0</text>
      <text x="192" y="223" text-anchor="middle">hilos</text>
      ${linea('indexSpeedup', 'var(--bosque)')}${linea('packSpeedup', 'var(--agua)')}
    </svg>
    <div class="leyenda"><span><i style="background:var(--bosque)"></i>INDEX completo</span><span><i style="background:var(--agua)"></i>PACK (copia paralela)</span><span>- - - speedup ideal (lineal)</span></div>`;
}

async function vConfiguracion(v) {
  const [c, esq] = await Promise.all([api('/api/config'), catalogos()]);
  v.innerHTML = `
    <div class="rejilla dos">
      <section class="panel">
        <h2>Entorno</h2>
        <dl class="pares">
          <dt>Servidor</dt><dd>${esc(c.entorno.host)} (${esc(c.host)}:${c.puerto})</dd>
          <dt>Despliegue</dt><dd>${esc(c.entorno.despliegue)}</dd>
          <dt>Topología</dt><dd>${esc(c.topologia)}</dd>
          <dt>CPU</dt><dd>${esc(procesadores(c.entorno))}${c.entorno.cpu ? ` · ${esc(c.entorno.cpu)}` : ''}</dd>
          <dt>Benchmark</dt><dd>${c.directorioBenchmark ? `sobre una copia en <span class="mono">${esc(c.directorioBenchmark)}</span>` : 'sobre la carpeta de datos'}</dd>
          <dt>Operaciones protegidas</dt><dd>${c.operacionesProtegidas ? 'Sí (AQUADATA_TOKEN)' : 'No (solo acceso local)'}</dd>
          <dt>Datos</dt><dd class="mono">${esc(c.directorioDatos)}</dd>
          <dt>Resultados</dt><dd class="mono">${esc(c.directorioResultados)}</dd>
        </dl>
      </section>
      <section class="panel">
        <h2>Formato de almacenamiento</h2>
        <dl class="pares">
          <dt>Archivo</dt><dd>Fnnn.dat · magic ${esc(esq.formato.magic)} · versión ${esq.formato.version}</dd>
          <dt>Cabecera</dt><dd>${esq.formato.cabeceraBytes} bytes</dd>
          <dt>Ranura W</dt><dd>${esq.formato.anchoRanura} bytes = máximo del esquema (MEDICION ${esq.formato.maxMedicion}, ESTACION ${esq.formato.maxEstacion}, ALERTA ${esq.formato.maxAlerta})</dd>
          <dt>Tramo de INDEX</dt><dd>${n(c.ranurasPorTarea)} ranuras por tarea</dd>
          <dt>Procedencia</dt><dd>${esc(esq.procedenciaDatos)}</dd>
        </dl>
      </section>
    </div>
    <section class="panel">
      <h2>Parámetros y umbrales operativos</h2>
      <div class="tabla"><table><thead><tr><th class="d">Código</th><th>Parámetro</th><th>Unidad</th><th>Método</th><th>Óptimo / Vigilancia / Alerta / Emergencia</th></tr></thead>
      <tbody>${esq.parametros.filter((p) => p.codigo > 0).map((p) => `<tr><td class="d">${p.codigo}</td><td>${esc(p.nombre)}</td><td>${esc(p.unidad)}</td><td>${esc(p.metodo)}</td><td>${esc(p.umbral)}</td></tr>`).join('')}</tbody></table></div>
    </section>
    <section class="panel">
      <h2>Estructura de los registros</h2>
      <div class="tabla"><table><thead><tr><th>Registro</th><th>Campo</th><th>Tipo</th><th>Descripción</th></tr></thead>
      <tbody>${esq.esquema.map((e) => `<tr><td>${esc(e.registro)}</td><td class="mono">${esc(e.campo)}</td><td>${esc(e.tipo)}</td><td>${esc(e.descripcion)}</td></tr>`).join('')}</tbody></table></div>
    </section>`;
}

// ------------------------------------------------------------------ cómo funciona

// Colores de los campos indexados (mismos en DATA, INDEX y las barras de bytes).
const COLOR_CAMPO = { id: '#cfe3f5', estacion: '#f6d6c3', parametro: '#d4edc4', fecha: '#e8dcf3', cuenca: '#f3ecc0' };

async function vComo(v) {
  const [arch, idx, cfg] = await Promise.all([api('/api/archivos'), api('/api/indices'), api('/api/config')]);
  if (!arch.archivos.length) {
    v.innerHTML = '<div class="panel vacio">Genere la bitácora en Procesamiento para ver los conceptos con datos reales.</div>';
    return;
  }
  const primero = arch.archivos[0];
  v.innerHTML = `
    <p class="intro">Esta página reproduce los esquemas del enunciado del trabajo con los datos reales del repositorio: cada número sale de los archivos <span class="mono">F001…F${String(arch.archivos.length).padStart(3, '0')}</span>, de <span class="mono">indice.idx</span> y de <span class="mono">metadata.cat</span>.</p>
    <section class="panel">
      <h2>1. El LSDFMS: Data, Index y MetaData</h2>
      ${diagramaLsdfms(arch, idx)}
      <p class="tenue">El enunciado dibuja un índice por archivo (I1…IN). Siguiendo la indicación del docente ("un solo índice, cada índice un hilo"), AquaData guarda un único <span class="mono">indice.idx</span> con una columna por campo; cada columna referencia registros de todos los archivos mediante (archivo, offset).</p>
    </section>
    <section class="panel">
      <h2>2. Acceso directo al Registro K</h2>
      <form class="fila" id="f-k">
        <label>Archivo <select name="archivo">${arch.archivos.map((a) => `<option value="${a.num}">${esc(a.nombre)}</option>`).join('')}</select></label>
        <label>Registro K <input type="number" name="pos" min="1" max="${primero.total}" value="16"></label>
        <button class="boton">Ir al registro</button>
      </form>
      <div id="k-vista" class="separado"></div>
    </section>
    <section class="panel">
      <h2>3. Registros y campos de longitud variable</h2>
      <p>Un registro ocupa una ranura de <strong>${cfg.anchoRanura} bytes</strong>, el máximo que admite el esquema. Su longitud real depende del tipo (medición, ficha de estación o alerta) y del largo de sus textos. Lo que sobra es relleno: el "desperdicio" que permite calcular la posición de cualquier registro.</p>
      <div id="variables"><p class="cargando">Leyendo registros…</p></div>
    </section>
    <section class="panel">
      <h2>4. DATA → INDEX</h2>
      <p>El índice no copia los datos: para cada campo guarda las posiciones de los registros ordenadas por el valor de ese campo. Aquí, 9 registros reales de un archivo y el orden que INDEX() produce para cada columna, calculado en el servidor con el mismo merge sort del motor.</p>
      <form class="fila" id="f-ej">
        <label>Archivo <select name="archivo">${arch.archivos.map((a) => `<option value="${a.num}">${esc(a.nombre)}</option>`).join('')}</select></label>
        <label>Desde la posición <input type="number" name="desde" min="1" value="13"></label>
        <label>Salto entre registros <input type="number" name="paso" min="1" value="37"></label>
        <button class="boton">Recalcular</button>
      </form>
      <div id="ej-indice" class="separado"></div>
    </section>
    <section class="panel">
      <h2>5. INDEX() y PACK() en paralelo</h2>
      ${diagramaParalelo(arch, cfg)}
    </section>`;

  const verK = async (archivo, pos) => {
    const caja = $('#k-vista');
    try {
      const desde = Math.max(0, pos - 4);
      const [d, r] = await Promise.all([
        api(`/api/archivos/${archivo}/registros?desde=${desde}&limite=7`),
        api(`/api/registro?archivo=${archivo}&pos=${pos}`),
      ]);
      caja.innerHTML = `${cintaRanuras(d.registros, pos, d.archivo.anchoRanura)}
        <div class="formula mono">${esc(r.formula)}</div>
        ${tablaRegistros([r.registro], true)}`;
    } catch (e) {
      caja.innerHTML = error(e);
    }
  };
  $('#f-k').addEventListener('submit', (e) => {
    e.preventDefault();
    verK(Number(e.target.archivo.value), Number(e.target.pos.value));
  });
  verK(1, 16);

  const verEjemplo = async (f) => {
    const caja = $('#ej-indice');
    try {
      const d = await api(`/api/ejemplo-indice?${new URLSearchParams(f)}&n=9`);
      caja.innerHTML = tablaDataIndex(d);
    } catch (e) {
      caja.innerHTML = error(e);
    }
  };
  $('#f-ej').addEventListener('submit', (e) => {
    e.preventDefault();
    verEjemplo(new FormData(e.target));
  });
  verEjemplo(new FormData($('#f-ej')));

  try {
    const muestra = await api('/api/archivos/1/registros?desde=0&limite=200');
    const tipos = {};
    muestra.registros.forEach((r) => { if (!tipos[r.tipo]) tipos[r.tipo] = r; });
    $('#variables').innerHTML = ['ESTACION', 'MEDICION', 'ALERTA'].filter((t) => tipos[t])
      .map((t) => barraCampos(tipos[t], cfg.anchoRanura)).join('') + leyendaCampos();
  } catch (e) {
    $('#variables').innerHTML = error(e);
  }
}

function diagramaLsdfms(arch, idx) {
  const lista = arch.archivos;
  const visibles = lista.length > 8 ? [...lista.slice(0, 5), null, ...lista.slice(-2)] : lista;
  const caja = (a) => (a ? `<div class="bloque" title="${esc(a.nombre)}: ${n(a.total)} ranuras">
      <span class="mono">${esc(a.nombre.replace('.dat', ''))}</span><small>${mb(a.tamano)}</small></div>`
    : '<div class="bloque vacio-bloque">…</div>');
  return `<div class="lsdfms">
      <div class="lsdfms-capas">
        <div class="capa"><span class="capa-nombre">Data</span><div class="bloques">${visibles.map(caja).join('')}</div></div>
        <div class="capa"><span class="capa-nombre">Index</span><div class="bloques">${idx.indices.map((c) => `<div class="bloque" style="background:${COLOR_CAMPO[c.campo]}" title="${esc(c.proposito)}">
            <span class="mono">${esc(c.campo)}</span><small>${n(c.entradas)}</small></div>`).join('')}</div></div>
      </div>
      <div class="flecha-doble" aria-hidden="true">⟷</div>
      <div class="metadata-caja">
        <strong>MetaData</strong>
        <span class="mono">metadata.cat</span>
        <ul>
          <li>esquema de 3 tipos de registro</li>
          <li>${n(lista.length)} archivos · ${n(arch.totalRegistros)} registros</li>
          <li>relleno de ranuras ${pct(arch.totalRelleno, arch.totalTamano)}</li>
          <li>índice ${idx.completos ? 'vigente' : 'pendiente'} (${mb(idx.tamanoArchivo)})</li>
        </ul>
      </div>
    </div>`;
}

function cintaRanuras(regs, k, ancho) {
  return `<div class="cinta" role="img" aria-label="Ranuras vecinas del registro ${k}">
      <div class="ranura-extremo">…</div>
      ${regs.map((r) => {
        const pos = r.ubicacion.posicion;
        const util = Math.round((100 * r.longitud) / ancho);
        return `<div class="ranura ${pos === k ? 'ranura-k' : ''} ${r.marca === 'ELIMINADO' ? 'ranura-eliminada' : ''}" title="${esc(r.resumen)}">
            <div class="ranura-uso"><span style="width:${util}%"></span></div>
            <strong>${pos === k ? `Registro K = ${n(pos)}` : `#${n(pos)}`}</strong>
            <small>${esc(r.tipo)} · ${r.longitud} B</small>
            <small class="mono">@${n(r.ubicacion.offset)}</small>
          </div>`;
      }).join('')}
      <div class="ranura-extremo">…</div>
    </div>
    <p class="tenue">Cada ranura mide ${ancho} bytes; la parte coloreada es el registro real y el resto es relleno. Para llegar al registro K no se recorre el archivo: se hace un único seek.</p>`;
}

const UTF8 = new TextEncoder();
const bytesCadena = (s) => 2 + UTF8.encode(s ?? '').length;

function camposRegistro(r) {
  const comun = [['longitud', 4], ['tipo', 1], ['marca', 1], ['id', 8], ['estacion', 8], ['fecha', 8], ['parametro', 4], ['cuenca', 4]];
  const d = r.detalle;
  if (r.tipo === 'MEDICION') {
    return [...comun, ['valor', 8], ['nivel', 1], ['unidad', bytesCadena(d.unidad)], ['metodo', bytesCadena(d.metodo)], ['observacion', bytesCadena(d.observacion)]];
  }
  if (r.tipo === 'ESTACION') {
    return [...comun, ['altitud', 4], ['latitud', 4], ['longitud geo.', 4], ['nombre', bytesCadena(d.nombre)], ['distrito', bytesCadena(d.distrito)], ['descripcion', bytesCadena(d.descripcion)]];
  }
  return [...comun, ['nivel', 1], ['mensaje', bytesCadena(d.mensaje)], ['accion', bytesCadena(d.accion)]];
}

function colorSegmento(nombre, i) {
  if (COLOR_CAMPO[nombre]) return COLOR_CAMPO[nombre];
  if (['longitud', 'tipo', 'marca'].includes(nombre)) return '#c9d6d0';
  return i % 2 ? '#9fd8c6' : '#7cc7b2';
}

function barraCampos(r, ancho) {
  const campos = camposRegistro(r);
  const usados = campos.reduce((s, c) => s + c[1], 0);
  return `<div class="registro-var">
      <div class="registro-var-titulo"><strong>${esc(r.tipo)}</strong> <span class="tenue">${esc(r.resumen)}</span>
        <span class="num tenue">${r.longitud} B útiles + ${ancho - r.longitud} B de relleno</span></div>
      <div class="segmentos">
        ${campos.map(([nom, b], i) => `<span style="flex:${b};background:${colorSegmento(nom, i)}" title="${esc(nom)}: ${b} bytes"><em>${b >= 8 ? esc(nom) : ''}</em></span>`).join('')}
        <span class="relleno" style="flex:${ancho - r.longitud}" title="relleno: ${ancho - r.longitud} bytes"><em>relleno</em></span>
      </div>
      ${usados !== r.longitud ? `<p class="aviso atencion">La suma de campos (${usados}) no coincide con la longitud (${r.longitud}).</p>` : ''}
    </div>`;
}

function leyendaCampos() {
  return `<div class="leyenda">
      <span><i style="background:#c9d6d0"></i>control (longitud, tipo, marca)</span>
      ${Object.entries(COLOR_CAMPO).map(([k, c]) => `<span><i style="background:${c}"></i>${k} (indexado)</span>`).join('')}
      <span><i style="background:#7cc7b2"></i>carga útil variable</span>
      <span><i class="i-relleno"></i>relleno de la ranura</span>
    </div>`;
}

function tablaDataIndex(d) {
  const col = ['id', 'estacion', 'parametro', 'fecha', 'cuenca'];
  const valor = (r, c) => ({ id: r.id, estacion: r.estacionNombre.slice(0, 5), parametro: r.parametroNombre, fecha: r.fecha.slice(5, 16), cuenca: r.cuencaNombre.replace('Cuenca ', '') }[c]);
  return `<div class="data-index">
      <div class="tabla">
        <table class="tabla-data">
          <caption>DATA · ${esc(d.archivoNombre)}, posiciones ${n(d.desde)}, ${n(d.desde + d.paso)}, …</caption>
          <thead><tr><th class="d">Pos.</th>${col.map((c) => `<th style="background:${COLOR_CAMPO[c]}">${c}</th>`).join('')}</tr></thead>
          <tbody>${d.registros.map((r) => `<tr><td class="d num"><strong>${r.pos}</strong> →</td>
            ${col.map((c) => `<td style="background:${COLOR_CAMPO[c]}" class="${c === 'id' ? 'mono' : ''}">${esc(valor(r, c))}</td>`).join('')}</tr>`).join('')}</tbody>
        </table>
      </div>
      <div class="tabla">
        <table class="tabla-index">
          <caption>INDEX (posiciones ordenadas por cada campo)</caption>
          <thead><tr>${col.map((c) => `<th style="background:${COLOR_CAMPO[c]}">${c}</th>`).join('')}</tr></thead>
          <tbody>${d.registros.map((_, i) => `<tr>${col.map((c) => `<td style="background:${COLOR_CAMPO[c]}" class="num">${d.indice[c][i]}</td>`).join('')}</tr>`).join('')}</tbody>
        </table>
      </div>
    </div>
    <p class="tenue">Lectura: la primera fila del INDEX dice qué registro tiene el menor valor en cada campo. En la columna <span class="mono">id</span> el orden coincide con el físico porque los ids se asignan al escribir. En el repositorio, cada entrada guarda además el archivo y el offset (16 bytes), y la búsqueda binaria sobre la columna da acceso en tiempo logarítmico.</p>`;
}

function diagramaParalelo(arch, cfg) {
  const tramos = arch.archivos.reduce((s, a) => s + Math.ceil(a.total / cfg.ranurasPorTarea), 0);
  return `<div class="fases">
      <div class="fase">
        <h3>INDEX · fase 1, paralelismo de datos</h3>
        <p>${n(arch.totalRegistros)} ranuras divididas en <strong>${n(tramos)} tramos</strong> de ${n(cfg.ranurasPorTarea)}. Los hilos <span class="mono">index-1…index-${cfg.hilosPorDefecto}</span> toman tramos de una cola sincronizada y producen 5 runs ordenados cada uno.</p>
        <div class="fila-chips">${Array.from({ length: Math.min(tramos, 24) }, (_, i) => `<span class="chip">T${i + 1}</span>`).join('')}${tramos > 24 ? '<span class="chip">…</span>' : ''}</div>
      </div>
      <div class="fase">
        <h3>INDEX · fase 2, paralelismo funcional</h3>
        <p>Un hilo por índice fusiona sus runs (mezcla de k vías) y escribe su columna en una región propia de <span class="mono">indice.idx</span>.</p>
        <div class="fila-chips">${['id', 'estacion', 'parametro', 'fecha', 'cuenca'].map((c) => `<span class="chip" style="background:${COLOR_CAMPO[c]}">indice-${c}</span>`).join('')}</div>
      </div>
      <div class="fase">
        <h3>PACK · un hilo por archivo</h3>
        <p>Cada hilo copia solo las ranuras activas de su archivo a un temporal; luego un journal confirma y los temporales reemplazan a los originales. Si algo se corta, la recuperación termina o revierte.</p>
        <div class="fila-chips">${arch.archivos.slice(0, 12).map((a) => `<span class="chip">pack · ${esc(a.nombre.replace('.dat', ''))}</span>`).join('')}</div>
      </div>
    </div>
    <p><a href="#reportes">Ver el benchmark serial vs paralelo</a> · <a href="#monitoreo">Ver los hilos en ejecución</a></p>`;
}

// ------------------------------------------------------------------ gráficos de dominio

const COLOR_NIVEL = ['#2f7d4f', '#2a8c7e', '#b7791f', '#b3412e'];
const NOMBRE_NIVEL = ['ÓPTIMO', 'VIGILANCIA', 'ALERTA', 'EMERGENCIA'];

function panelSerie(esq, estacion, parametro) {
  return `<section class="panel">
      <h2>Serie temporal por estación y parámetro</h2>
      <form class="fila" id="f-serie">
        <label>Estación <select name="estacion">${opcionesEstaciones(estacion)}</select></label>
        <label>Parámetro <select name="parametro">${esq.parametros.filter((p) => p.codigo > 0).map((p) => `<option value="${p.codigo}" ${String(p.codigo) === String(parametro) ? 'selected' : ''}>${esc(p.nombre)}</option>`).join('')}</select></label>
        <label>Mediciones <select name="limite"><option>100</option><option selected>200</option><option>500</option></select></label>
        <button class="boton">Graficar</button>
      </form>
      <div id="serie" class="separado"><p class="cargando">Leyendo la serie…</p></div>
    </section>`;
}

async function cargarSerie(form) {
  const caja = $('#serie');
  if (!caja) return;
  try {
    const d = await api(`/api/serie?${new URLSearchParams(new FormData(form))}`);
    caja.innerHTML = graficoSerie(d);
  } catch (e) {
    caja.innerHTML = error(e) + (e.status === 409 ? '<p><a href="#indices">Ver estado del índice</a></p>' : '');
  }
}

function graficoSerie(d) {
  const p = d.puntos;
  if (!p.length) return '<p class="vacio">No hay mediciones activas de este parámetro en la estación.</p>';
  const W = 760, H = 280, L = 56, R = 16, T = 14, B = 42;
  const valores = p.map((x) => x.valor);
  const umbrales = d.lineas.map((l) => l.valor);
  let min = Math.min(...valores), max = Math.max(...valores);
  // Se muestran los umbrales cercanos al rango observado, no los que lo aplastarían.
  umbrales.forEach((u) => { if (u <= max * 1.6 && u >= min / 1.6) { min = Math.min(min, u); max = Math.max(max, u); } });
  const margen = (max - min || Math.abs(max) || 1) * 0.08;
  min -= margen;
  max += margen;
  const X = (i) => L + ((W - L - R) * i) / Math.max(1, p.length - 1);
  const Y = (val) => T + ((H - T - B) * (max - val)) / (max - min);
  const fmtV = (val) => (Math.abs(val) < 0.1 && val !== 0 ? val.toFixed(4) : val.toFixed(Math.abs(val) < 10 ? 2 : 0));
  const ticks = [0, 0.25, 0.5, 0.75, 1].map((f) => min + (max - min) * f);
  const etiquetasX = [0, Math.floor(p.length / 2), p.length - 1];
  const conteo = [0, 0, 0, 0];
  p.forEach((x) => { conteo[x.nivel] += 1; });
  return `<div class="grafico"><svg viewBox="0 0 ${W} ${H}" role="img" aria-label="${esc(d.parametroNombre)} en ${esc(d.estacionNombre)}">
      ${ticks.map((t) => `<line x1="${L}" x2="${W - R}" y1="${Y(t)}" y2="${Y(t)}" stroke="var(--borde)"></line>
        <text x="${L - 6}" y="${Y(t) + 4}" text-anchor="end">${fmtV(t)}</text>`).join('')}
      ${d.lineas.filter((l) => l.valor >= min && l.valor <= max).map((l) => `<line x1="${L}" x2="${W - R}" y1="${Y(l.valor)}" y2="${Y(l.valor)}" stroke="${COLOR_NIVEL[l.nivel + 1] || COLOR_NIVEL[3]}" stroke-dasharray="5 4" stroke-width="1.4"><title>Umbral ${NOMBRE_NIVEL[l.nivel]}: ${fmtV(l.valor)} ${esc(d.unidad)}</title></line>`).join('')}
      <polyline fill="none" stroke="var(--bosque)" stroke-width="1.6" points="${p.map((x, i) => `${X(i)},${Y(x.valor)}`).join(' ')}"></polyline>
      ${p.map((x, i) => (x.nivel > 0 || p.length <= 120 ? `<circle cx="${X(i)}" cy="${Y(x.valor)}" r="${x.nivel > 1 ? 3.6 : 2.4}" fill="${COLOR_NIVEL[x.nivel]}"><title>${esc(x.fecha)}: ${fmtV(x.valor)} ${esc(d.unidad)} (${NOMBRE_NIVEL[x.nivel]})</title></circle>` : '')).join('')}
      ${etiquetasX.map((i) => `<text x="${X(i)}" y="${H - 18}" text-anchor="${i === 0 ? 'start' : i === p.length - 1 ? 'end' : 'middle'}">${esc(p[i].fecha.slice(0, 16))}</text>`).join('')}
      <text x="${L}" y="${H - 2}">${esc(d.unidad)}</text>
    </svg></div>
    <div class="leyenda">
      ${NOMBRE_NIVEL.map((nom, i) => `<span><i style="background:${COLOR_NIVEL[i]}"></i>${nom}: ${n(conteo[i])}</span>`).join('')}
      <span>— — umbrales operativos (${esc(d.umbral)})</span>
    </div>
    <p class="tenue">${n(p.length)} mediciones más recientes de ${esc(d.parametroNombre)} en ${esc(d.estacionNombre)}, leídas desde la columna <span class="mono">estacion</span> del índice (${n(d.examinados)} registros examinados de ${n(d.registrosEstacion)}, ${ms(d.ms)}).</p>`;
}

function mapaEstaciones(lista) {
  const W = 760, H = 330, M = 46;
  const lats = lista.map((e) => e.latitud), lons = lista.map((e) => e.longitud);
  const minLat = Math.min(...lats), maxLat = Math.max(...lats), minLon = Math.min(...lons), maxLon = Math.max(...lons);
  const esc_ = Math.min((W - 2 * M) / (maxLon - minLon), (H - 2 * M) / (maxLat - minLat));
  const X = (lon) => M + (lon - minLon) * esc_;
  const Y = (lat) => M + (maxLat - lat) * esc_;
  const colorCuenca = { 1: 'var(--bosque)', 2: 'var(--agua)', 3: '#5b8fa8' };
  const rio = lista.map((e) => `${X(e.longitud)},${Y(e.latitud)}`).join(' ');
  return `<div class="grafico mapa"><svg viewBox="0 0 ${W} ${H}" role="img" aria-label="Ubicación de las estaciones sobre el cauce del Rímac">
      <polyline points="${rio}" fill="none" stroke="#9fd3e6" stroke-width="9" stroke-linecap="round" stroke-linejoin="round"></polyline>
      <polyline points="${rio}" fill="none" stroke="#5fb4d4" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"></polyline>
      <text x="8" y="${H - 10}" text-anchor="start">← Océano Pacífico</text>
      ${lista.map((e, i) => `<a href="#mediciones?campo=estacion&clave=${e.codigo}&serie=${e.codigo}">
          <circle cx="${X(e.longitud)}" cy="${Y(e.latitud)}" r="7" fill="${colorCuenca[e.cuenca]}" stroke="#fff" stroke-width="2"><title>${esc(e.nombre)} · ${esc(e.distrito)} · ${n(e.altitud)} msnm</title></circle>
          <text x="${X(e.longitud)}" y="${Y(e.latitud) + (i % 2 ? 22 : -12)}" text-anchor="middle" class="etiqueta-mapa">${esc(e.nombre.slice(0, 5))}</text></a>`).join('')}
    </svg></div>
    <div class="leyenda"><span><i style="background:var(--bosque)"></i>Cuenca Alta</span><span><i style="background:var(--agua)"></i>Cuenca Media</span><span><i style="background:#5b8fa8"></i>Cuenca Baja</span><span>Coordenadas referenciales; clic en un punto para ver sus mediciones</span></div>`;
}

function perfilCauce(lista) {
  const W = 760, H = 260, L = 58, R = 18, T = 26, B = 40;
  const tope = Math.ceil(Math.max(...lista.map((e) => e.altitud)) / 1000) * 1000;
  const X = (i) => L + 22 + ((W - L - R - 44) * i) / (lista.length - 1);
  const Y = (alt) => T + (H - T - B) * (1 - alt / tope);
  const pts = lista.map((e, i) => `${X(i)},${Y(e.altitud)}`).join(' ');
  const marcas = [];
  for (let a = 0; a <= tope; a += 1000) marcas.push(a);
  const colorCuenca = { 1: 'var(--bosque)', 2: 'var(--agua)', 3: '#5b8fa8' };
  return `<div class="grafico"><svg viewBox="0 0 ${W} ${H}" role="img" aria-label="Altitud de cada estación, de la cabecera a la desembocadura">
      ${marcas.map((a) => `<line x1="${L}" x2="${W - R}" y1="${Y(a)}" y2="${Y(a)}" stroke="var(--borde)"></line>
        <text x="${L - 8}" y="${Y(a) + 4}" text-anchor="end">${n(a)}</text>`).join('')}
      <text x="12" y="${T + (H - T - B) / 2}" transform="rotate(-90 12 ${T + (H - T - B) / 2})" text-anchor="middle">msnm</text>
      <polygon points="${X(0)},${Y(0)} ${pts} ${X(lista.length - 1)},${Y(0)}" fill="var(--agua-claro)"></polygon>
      <polyline points="${pts}" fill="none" stroke="var(--agua)" stroke-width="2.5" stroke-linejoin="round"></polyline>
      ${lista.map((e, i) => `<circle cx="${X(i)}" cy="${Y(e.altitud)}" r="4.5" fill="${colorCuenca[e.cuenca]}" stroke="#fff" stroke-width="1.5"><title>${esc(e.nombre)}: ${n(e.altitud)} msnm</title></circle>
        <text x="${X(i)}" y="${Y(e.altitud) - 9}" text-anchor="middle" class="etiqueta-valor">${n(e.altitud)}</text>
        <text x="${X(i)}" y="${H - 22}" text-anchor="middle">${esc(e.nombre.slice(0, 5))}</text>`).join('')}
      <text x="${L}" y="${H - 4}">Cabecera (Chicla)</text>
      <text x="${W - R}" y="${H - 4}" text-anchor="end">Desembocadura (Callao)</text>
    </svg></div>`;
}

function tablaHilos(hilos) {
  const operacion = hilos.filter((h) => !h.nombre.startsWith('http-'));
  const http = hilos.filter((h) => h.nombre.startsWith('http-'));
  const ocupados = http.filter((h) => h.estado === 'RUNNABLE').length;
  return `<div class="tabla"><table><thead><tr><th>Hilo</th><th>Estado</th></tr></thead><tbody>
      ${operacion.length ? operacion.map((h) => `<tr><td class="mono">${esc(h.nombre)}</td><td>${esc(h.estado)}</td></tr>`).join('')
        : '<tr><td colspan="2" class="tenue">Ningún hilo de INDEX, PACK, purga o verificación en este momento.</td></tr>'}
      <tr><td class="mono">http-1…http-${http.length}</td><td>${ocupados} atendiendo, ${http.length - ocupados} en espera</td></tr>
    </tbody></table></div>`;
}

function graficoHistorial(hist) {
  if (hist.length < 2) return '<p class="tenue">El servidor acaba de arrancar; las muestras aparecen cada 2 s.</p>';
  const W = 760, H = 190, L = 40, R = 12, T = 10, B = 26;
  const t0 = hist[0].t, t1 = hist[hist.length - 1].t;
  const X = (t) => L + ((W - L - R) * (t - t0)) / Math.max(1, t1 - t0);
  const Y = (v) => T + (H - T - B) * (1 - v);
  const linea = (k, color, ancho) => `<polyline fill="none" stroke="${color}" stroke-width="${ancho}" stroke-linejoin="round" points="${hist.filter((h) => h[k] !== null).map((h) => `${X(h.t).toFixed(1)},${Y(h[k]).toFixed(1)}`).join(' ')}"></polyline>`;
  const pico = Math.max(...hist.map((h) => h.proceso || 0));
  const marcasT = [];
  for (let s = 60; s * 1000 < t1 - t0; s += 60) marcasT.push(t1 - s * 1000);
  return `<div class="grafico"><svg viewBox="0 0 ${W} ${H}" role="img" aria-label="Uso de CPU del servidor en los últimos minutos">
      ${[0, 0.25, 0.5, 0.75, 1].map((t) => `<line x1="${L}" x2="${W - R}" y1="${Y(t)}" y2="${Y(t)}" stroke="var(--borde)"></line><text x="${L - 6}" y="${Y(t) + 4}" text-anchor="end">${t * 100} %</text>`).join('')}
      ${marcasT.map((t) => `<line x1="${X(t)}" x2="${X(t)}" y1="${T}" y2="${H - B}" stroke="var(--borde)" stroke-dasharray="2 4"></line><text x="${X(t)}" y="${H - 8}" text-anchor="middle">−${Math.round((t1 - t) / 60000)} min</text>`).join('')}
      ${linea('sistema', 'var(--agua)', 1.6)}${linea('proceso', 'var(--bosque)', 2.2)}
      <text x="${W - R}" y="${H - 8}" text-anchor="end">ahora</text>
    </svg></div>
    <div class="leyenda"><span><i style="background:var(--agua)"></i>CPU de todo el servidor</span><span><i style="background:var(--bosque)"></i>CPU de AquaData (pico ${(pico * 100).toFixed(0)} %)</span><span>Muestras cada 2 s tomadas por el servidor; lance INDEX o PACK y observe el salto</span></div>`;
}

// ------------------------------------------------------------------ avisos

function avisar(texto, tipo = 'ok') {
  const cont = $('#avisos');
  const div = document.createElement('div');
  div.className = `toast toast-${tipo}`;
  div.setAttribute('role', tipo === 'error' ? 'alert' : 'status');
  div.textContent = texto;
  cont.append(div);
  setTimeout(() => div.classList.add('saliendo'), 5200);
  setTimeout(() => div.remove(), 5600);
}

// ------------------------------------------------------------------ navegación

const RENDER = {
  inicio: vInicio, como: vComo, mediciones: vMediciones, estaciones: vEstaciones, archivos: vArchivos, indices: vIndices,
  procesamiento: vProcesamiento, monitoreo: vMonitoreo, reportes: vReportes, configuracion: vConfiguracion,
};

// Cada render va a su propio contenedor: si el usuario cambia de vista antes de que llegue la
// respuesta, el contenedor viejo se descarta y no pisa la vista nueva.
async function mostrar(nombre, refresco = false) {
  clearTimeout(estado.refresco);
  const [vista, consulta] = nombre.split('?');
  const clave = RENDER[vista] ? vista : 'inicio';
  estado.vista = clave;
  const id = ++estado.secuencia;
  const [t, s] = VISTAS[clave];
  $('#titulo').textContent = t;
  $('#subtitulo').textContent = s;
  document.title = `${t} · AquaData LSDFMS`;
  document.querySelectorAll('nav a').forEach((a) => {
    if (a.dataset.vista === clave) a.setAttribute('aria-current', 'page');
    else a.removeAttribute('aria-current');
  });
  const main = $('#vista');
  const cont = document.createElement('div');
  if (refresco) {
    cont.hidden = true;
    main.append(cont);
  } else {
    main.replaceChildren(cont);
    cont.innerHTML = '<p class="cargando">Cargando…</p>';
  }
  try {
    await RENDER[clave](cont, new URLSearchParams(consulta || ''));
  } catch (e) {
    cont.innerHTML = error(e);
  }
  if (id !== estado.secuencia) {
    cont.remove();
    return;
  }
  [...main.children].forEach((c) => c !== cont && c.remove());
  cont.hidden = false;
  if (!refresco) main.focus({ preventScroll: true });
}

window.addEventListener('hashchange', () => {
  $('#nav').classList.remove('abierto');
  mostrar(location.hash.slice(1) || 'inicio');
});

$('.menu-movil').addEventListener('click', (e) => {
  const abierto = $('#nav').classList.toggle('abierto');
  e.currentTarget.setAttribute('aria-expanded', String(abierto));
});

(async function iniciar() {
  try {
    const c = await api('/api/estado');
    const e = c.entorno;
    estado.entorno = e;
    const cpu = e.nucleosFisicos ? `${e.nucleos} hilos de CPU · ${e.nucleosFisicos} núcleos` : `${e.nucleos} procesadores lógicos`;
    $('#pie-entorno').innerHTML = `<strong>${esc(e.host)}</strong>
      <span>${esc(e.despliegue.split(',')[0])}</span>
      <span>${esc(cpu)} · Java ${esc(e.java.split('.')[0])}</span>`;
  } catch (e) {
    $('#pie-entorno').textContent = 'Servidor no disponible';
  }
  mostrar(location.hash.slice(1) || 'inicio');
  sondearOperacion();
}());
