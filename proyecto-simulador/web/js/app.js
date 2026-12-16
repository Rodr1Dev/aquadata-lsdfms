'use strict';

// AquaData LSDFMS: interfaz conectada a la API real (/api/...). No hay datos de demostración:
// todo lo que se muestra sale del backend o se indica como no disponible.

const estado = { esquema: null, estaciones: null, operacion: null, temporizador: null, vista: null, refresco: null, secuencia: 0 };

const VISTAS = {
  inicio: ['Inicio', 'Estado del repositorio de monitoreo del río Rímac'],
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
const pct = (a, b) => (b ? `${((100 * a) / b).toLocaleString('es-PE', { maximumFractionDigits: 1 })} %` : '—');
const ms = (v) => (v === null || v === undefined ? '—' : v < 1000 ? `${v} ms` : `${(v / 1000).toLocaleString('es-PE', { maximumFractionDigits: 2 })} s`);

function esc(v) {
  return String(v ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

function etiqueta(texto, clase = texto) {
  return `<span class="etiqueta-estado e-${esc(clase)}">${esc(texto)}</span>`;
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
      estado.esquema = null;
      estado.estaciones = null;
      if (estado.vista) mostrar(location.hash.slice(1) || 'inicio');
    } else if (op.activa && estado.vista === 'procesamiento') {
      pintarDetalleOperacion(op);
    }
  } catch (e) {
    $('#estado-op').innerHTML = `<div class="caja">${etiqueta('Sin conexión', 'error')} ${esc(e.message)}</div>`;
  }
  estado.temporizador = setTimeout(sondearOperacion, siguiente);
}

function pintarOperacion(op) {
  const d = op.detalle;
  const caja = $('#estado-op');
  if (!d) {
    caja.innerHTML = `<div class="caja">${etiqueta('Disponible', 'ok')} Sin operaciones ejecutadas en esta sesión</div>`;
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
    caja.innerHTML = '<p class="vacio">Aún no se ha ejecutado ninguna operación.</p>';
    return;
  }
  caja.innerHTML = `
    <dl class="pares">
      <dt>Operación</dt><dd><strong>${esc(d.tipo)}</strong> ${etiqueta(d.estado)}</dd>
      <dt>Etapa</dt><dd>${esc(d.etapa)}</dd>
      <dt>Tareas</dt><dd class="num">${d.tareasTotal ? `${d.tareasHechas} de ${d.tareasTotal}` : '—'}</dd>
      <dt>Duración</dt><dd class="num">${ms(d.duracionMs)}</dd>
      <dt>Parámetros</dt><dd class="mono">${esc(JSON.stringify(d.parametros))}</dd>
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
    alert(e.message);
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
      ${kpi('Archivos', n(r.archivos), 'componentes F1..Fn')}
      ${kpi('Registros activos', n(r.registrosActivos), `${n(r.registrosTotales)} ranuras ocupadas`)}
      ${kpi('Eliminados lógicos', n(r.eliminadosLogicos), `${mb(r.bytesEliminados)} por recuperar con PACK`)}
      ${kpi('Datos en disco', mb(r.tamanoDatos), `ranura W = ${r.anchoRanura} bytes`)}
      ${kpi('Relleno de ranuras', pct(r.bytesRelleno, r.tamanoDatos), `${mb(r.bytesRelleno)}: costo del acceso directo`)}
      ${kpi('Índice', r.indiceVigente ? 'Vigente' : 'Pendiente', r.indiceVigente ? `${mb(r.tamanoIndice)} · generación ${r.generacionDatos}` : 'ejecute INDEX')}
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
        <dt>Núcleos lógicos</dt><dd class="num">${n(est.entorno.nucleos)}</dd>
        <dt>Java</dt><dd>${esc(est.entorno.java)} · heap máx. ${n(est.entorno.memoriaMaxMB)} MB</dd>
        <dt>Última operación</dt><dd>${esc(r.ultimaOperacion)} · ${esc(r.actualizado)}</dd>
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
        <td><strong>${esc(o.tipo)}</strong>${corta ? '' : `<div class="tenue mono">${esc(JSON.stringify(o.parametros || {}))}</div>`}</td>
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
      <p class="tenue" style="margin:.7rem 0 0">Cada consulta hace búsqueda binaria en la columna del índice (≈ log₂ N lecturas) y lee los registros por acceso directo. Los eliminados lógicamente se omiten.</p>
    </section>
    <section class="panel" id="c-resultado"><p class="vacio">Elija un campo y consulte.</p></section>`;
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
          <span class="tenue num">${n(r.lecturasIndice)} lecturas del índice (log₂ ${n(r.indice.entradas)} = ${r.log2Entradas.toFixed(1)}) · ${ms(r.ms)}${r.omitidosEliminados ? ` · ${n(r.omitidosEliminados)} eliminados omitidos` : ''}</span>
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
  if (params.get('clave') || params.get('desde')) ejecutar();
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
  const max = Math.max(...r.estaciones.map((e) => e.altitud));
  const pts = r.estaciones.map((e, i) => `${30 + i * (620 / (r.estaciones.length - 1))},${150 - (130 * e.altitud) / max}`);
  v.innerHTML = `
    <section class="panel">
      <h2>Perfil del cauce</h2>
      <div class="grafico"><svg viewBox="0 0 680 175" role="img" aria-label="Altitud de cada estación aguas abajo">
        <polygon points="30,150 ${pts.join(' ')} 650,150" fill="var(--agua-claro)"></polygon>
        <polyline points="${pts.join(' ')}" fill="none" stroke="var(--agua)" stroke-width="2.5"></polyline>
        ${r.estaciones.map((e, i) => {
          const [x, y] = pts[i].split(',');
          return `<circle cx="${x}" cy="${y}" r="4" fill="var(--bosque)"><title>${esc(e.nombre)}: ${n(e.altitud)} msnm</title></circle>
            <text x="${x}" y="168" text-anchor="middle">${esc(e.nombre.slice(0, 5))}</text>`;
        }).join('')}
      </svg></div>
      <p class="tenue">Fuente: ${esc(r.fuente)}. Coordenadas referenciales, no oficiales.</p>
    </section>
    <div class="rejilla dos">
      ${r.estaciones.map((e) => `<article class="panel estacion-tarjeta c${e.cuenca}">
        <h3>${esc(e.nombre)}</h3>
        <p class="tenue">${esc(e.distrito)} · ${esc(e.cuencaNombre)} · ${n(e.altitud)} msnm</p>
        <p>${esc(e.descripcion)}</p>
        <p class="num">${e.registros === null || e.registros === undefined ? 'Registros: requiere índice' : `${n(e.registros)} registros en la bitácora`}</p>
        <a href="#mediciones?campo=estacion&clave=${e.codigo}">Ver mediciones</a>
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
          <label>Hilos de la fase 1 <input type="number" name="hilos" min="1" max="256" value="8"></label>
          <button class="boton">Ejecutar INDEX</button>
        </form>
        <p class="tenue">Con 1 hilo todo se ejecuta en serie: es la referencia para comparar (ver Reportes).</p>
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
            <label>Hilos <input type="number" name="hilos" min="1" max="256" value="8"></label>
            <button class="boton" data-tipo="index">INDEX</button>
            <button class="boton secundario" data-tipo="verificar">Verificar</button>
            <button class="boton secundario" data-tipo="recuperar">Recuperar</button>
          </form>
        </section>
        <section class="panel">
          <h2>Purga lógica (marca, no borra)</h2>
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
            <label>Hilos <input type="number" name="hilos" min="1" max="256" value="8"></label>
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
    lanzar({ tipo: 'purgar', criterio: f.get('criterio'), valor: f.get('valor') },
      `Se marcarán como eliminados los registros con ${f.get('criterio')} = ${f.get('valor')}. Seguirán en disco hasta ejecutar PACK.`);
  });
  $('#f-pack').addEventListener('submit', (e) => {
    e.preventDefault();
    lanzar({ tipo: 'pack', hilos: Number(e.target.hilos.value) },
      'PACK elimina físicamente los registros marcados y reescribe F1..Fn. Los índices se reconstruyen al terminar. No se puede deshacer.');
  });
  $('#f-eliminar').addEventListener('submit', (e) => {
    e.preventDefault();
    lanzar({ tipo: 'eliminar', id: e.target.id.value.trim() }, `Se marcará como eliminado el registro ${e.target.id.value.trim()}.`);
  });
  $('#f-generar').addEventListener('submit', (e) => {
    e.preventDefault();
    const f = new FormData(e.target);
    lanzar({ tipo: 'generar', archivos: Number(f.get('archivos')), mb: Number(f.get('mb')), semilla: Number(f.get('semilla')) },
      `Se borrará el repositorio actual y se generarán ${f.get('archivos')} archivos de ${f.get('mb')} MB.`);
  });
  pintarDetalleOperacion(await api('/api/operacion'));
}

async function vMonitoreo(v) {
  const m = await api('/api/monitoreo');
  const porc = (x) => (x === null || x === undefined ? 'No disponible' : `${(x * 100).toFixed(0)} %`);
  v.innerHTML = `
    <div class="rejilla k">
      ${kpi('CPU del sistema', porc(m.cpuSistema), `${m.nucleos} núcleos lógicos`)}
      ${kpi('CPU del proceso', porc(m.cpuProceso), 'JVM de AquaData')}
      ${kpi('Heap usado', `${n(m.memoriaHeapUsadaMB)} MB`, `máximo ${n(m.memoriaHeapMaxMB)} MB`)}
      ${kpi('Hilos JVM', n(m.hilosJvmActivos), `pico ${n(m.picoHilosJvm)}`)}
      ${kpi('Disco libre', `${n(Math.round(m.discoLibreMB / 1024))} GB`, `de ${n(Math.round(m.discoTotalMB / 1024))} GB`)}
      ${kpi('Carga del sistema', m.cargaSistema === null ? 'No expuesta' : m.cargaSistema.toFixed(2), m.cargaSistema === null ? 'el SO no la publica' : 'promedio 1 min')}
    </div>
    <div class="rejilla dos">
      <section class="panel">
        <h2>Hilos de AquaData ahora</h2>
        ${m.hilos.length ? `<div class="tabla"><table><thead><tr><th>Hilo</th><th>Estado</th></tr></thead><tbody>
          ${m.hilos.map((h) => `<tr><td class="mono">${esc(h.nombre)}</td><td>${esc(h.estado)}</td></tr>`).join('')}</tbody></table></div>`
          : '<p class="vacio">No hay hilos de operación activos.</p>'}
        <p class="tenue">Durante INDEX aparecen <span class="mono">index-N</span> (tramos de datos) y luego <span class="mono">indice-id</span>, <span class="mono">indice-estacion</span>… (un hilo por índice).</p>
      </section>
      <section class="panel">
        <h2>Últimas operaciones</h2>
        ${tablaHistorial(m.ultimasOperaciones, true)}
      </section>
    </div>
    <p class="tenue">Servidor ${esc(m.entorno.host)} · ${esc(m.entorno.despliegue)} · activo hace ${ms(m.tiempoActivoMs)}. Se actualiza cada 2 s.</p>`;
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
        <div class="rejilla dos">
          <div class="grafico">${graficoSpeedup(b.filas)}</div>
          <div class="tabla"><table>
            <thead><tr><th class="d">Hilos</th><th class="d">INDEX</th><th class="d">Speedup</th><th class="d">PACK</th><th class="d">Speedup</th><th>Índice = serial</th></tr></thead>
            <tbody>${b.filas.map((f) => `<tr><td class="d num">${f.hilos}</td><td class="d num">${ms(f.indexMs)}</td><td class="d num">${f.indexSpeedup.toFixed(2)}</td>
              <td class="d num">${ms(f.packMs)}</td><td class="d num">${f.packSpeedup.toFixed(2)}</td>
              <td>${f.igualASerial === undefined ? '—' : f.igualASerial ? etiqueta('Idéntico', 'ok') : etiqueta('Distinto', 'error')}</td></tr>`).join('')}</tbody>
          </table></div>
        </div>
        <p class="tenue">Archivo resultados/benchmark.csv · ${esc(b.modificado)}. Mejor de varias corridas sobre los mismos datos.</p>`
      : '<p class="vacio">Aún no hay benchmark. Ejecútelo con el formulario de abajo.</p>'}
      <form class="fila" id="f-bench">
        <label>Hilos a comparar <input name="hilos" value="1,2,4,8"></label>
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
      ${art.artefactos.length ? `<ul>${art.artefactos.map((a) => `<li><a href="/resultados/${encodeURIComponent(a.nombre)}" target="_blank" rel="noopener">${esc(a.nombre)}</a> <span class="tenue">${mb(a.tamano)} · ${esc(a.modificado)}</span></li>`).join('')}</ul>` : '<p class="vacio">Sin artefactos.</p>'}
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

function graficoSpeedup(filas) {
  const maxH = Math.max(...filas.map((f) => f.hilos));
  const maxS = Math.max(2, 1.3 * Math.max(...filas.map((f) => Math.max(f.indexSpeedup, f.packSpeedup))));
  const tope = Math.min(maxH, maxS);
  const X = (h) => 40 + (300 * (h - 1)) / Math.max(1, maxH - 1);
  const Y = (s) => 190 - (170 * s) / maxS;
  const linea = (k, color) => `<polyline fill="none" stroke="${color}" stroke-width="2.5" points="${filas.map((f) => `${X(f.hilos)},${Y(f[k])}`).join(' ')}"></polyline>
      ${filas.map((f) => `<circle cx="${X(f.hilos)}" cy="${Y(f[k])}" r="3.5" fill="${color}"><title>${f.hilos} hilos: ${f[k].toFixed(2)}x</title></circle>`).join('')}`;
  return `<svg viewBox="0 0 360 215" role="img" aria-label="Speedup de INDEX y PACK por cantidad de hilos">
      <line x1="40" y1="190" x2="345" y2="190" stroke="var(--borde)"></line>
      <line x1="40" y1="15" x2="40" y2="190" stroke="var(--borde)"></line>
      <line x1="${X(1)}" y1="${Y(1)}" x2="${X(tope)}" y2="${Y(tope)}" stroke="var(--tenue)" stroke-dasharray="4 4"></line>
      ${filas.map((f) => `<text x="${X(f.hilos)}" y="205" text-anchor="middle">${f.hilos}</text>`).join('')}
      <text x="34" y="${Y(maxS) + 4}" text-anchor="end">${maxS.toFixed(1)}x</text><text x="34" y="194" text-anchor="end">0</text>
      ${linea('indexSpeedup', 'var(--bosque)')}${linea('packSpeedup', 'var(--agua)')}
    </svg>
    <div class="leyenda"><span><i style="background:var(--bosque)"></i>INDEX</span><span><i style="background:var(--agua)"></i>PACK (fase A)</span><span>— — ideal lineal</span></div>`;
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
          <dt>Hilos disponibles</dt><dd class="num">${c.hilosDisponibles}</dd>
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

// ------------------------------------------------------------------ navegación

const RENDER = {
  inicio: vInicio, mediciones: vMediciones, estaciones: vEstaciones, archivos: vArchivos, indices: vIndices,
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
    $('#pie-entorno').textContent = `${c.entorno.host} · ${c.entorno.nucleos} núcleos · Java ${c.entorno.java}`;
  } catch (e) {
    $('#pie-entorno').textContent = 'Servidor no disponible';
  }
  mostrar(location.hash.slice(1) || 'inicio');
  sondearOperacion();
}());
