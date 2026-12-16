/*
 * AquaData LSDFMS — View modules
 * Each view exposes mount(root, ctx) where ctx provides route query params,
 * cleanup registration, event delegation and the operation tracker feed.
 */
(function () {
  'use strict';

  const A = window.AquaData;
  const {
    escapeHtml,
    icon,
    api,
    ApiError,
    toast,
    modalManager,
    confirmAction,
    tracker,
    launchOperation,
    getEsquema,
    getEstaciones,
    getConfig,
    store,
    formatNumber,
    formatDecimal,
    formatBytes,
    formatDuration,
    formatDateTime,
    formatDetailValue,
    formatParamValue,
    formatParams,
    parseInteger,
    toFiniteNumber,
    safeArray,
    buildQuery,
    FIELDS,
    FIELD_INFO,
    opMeta
  } = A;
  const ui = A.ui;
  const views = A.views;

  const LIMITS = [10, 25, 50, 100, 200];
  const DESTRUCTIVE_KINDS = ['pack', 'purgar', 'generar', 'benchmark'];
  const PROCEDURE_ACTIONS = ['index', 'verificar', 'pack', 'purgar', 'recuperar', 'generar', 'benchmark'];

  const state = {
    mediciones: null,
    puntosFilter: 'all'
  };

  /* ------------------------------------------------------------------------
   * Shared helpers
   * ---------------------------------------------------------------------- */
  function isIsoDate(value) {
    return /^\d{4}-\d{2}-\d{2}$/.test(String(value || ''));
  }

  function sanitizeDateInput(value) {
    const text = String(value || '').trim();
    return isIsoDate(text) ? text : '';
  }

  function queryOptionsHtml(items, selectedValue, placeholder) {
    const selected = selectedValue === null || selectedValue === undefined ? '' : String(selectedValue);
    const parts = [];
    if (placeholder !== undefined && placeholder !== null) {
      parts.push(`<option value=""${selected === '' ? ' selected' : ''}>${escapeHtml(placeholder)}</option>`);
    }
    safeArray(items).forEach((item) => {
      const value = String(item.value);
      parts.push(`<option value="${escapeHtml(value)}"${value === selected ? ' selected' : ''}>${escapeHtml(item.label)}</option>`);
    });
    return parts.join('');
  }

  function errorMessage(error, fallback) {
    return error && error.message ? error.message : fallback || 'Ocurrió un error inesperado.';
  }

  function inlineErrorHtml(title, message) {
    return ui.emptyStateHtml({
      iconName: 'x-circle',
      tone: 'error',
      compact: true,
      title,
      text: message || 'No se pudo completar la solicitud.',
      actions: [ui.btnHtml({ label: 'Reintentar', variant: 'btn-ghost', size: 'btn-sm', iconName: 'refresh', attrs: 'data-action="retry-generic"' })]
    });
  }

  function reportSkeletonLines() {
    return `<div class="report-section-skeleton">${ui.skeletonLines([30, 96, 90, 94, 82, 88])}</div>`;
  }

  /* ------------------------------------------------------------------------
   * 1. Inicio
   * ---------------------------------------------------------------------- */
  function heroArtSvg() {
    return `<svg class="hero-art" viewBox="0 0 640 360" preserveAspectRatio="xMidYMax slice" aria-hidden="true" focusable="false">
      <defs>
        <linearGradient id="heroRiverGrad" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stop-color="#a9f3d8" stop-opacity=".95"/>
          <stop offset="1" stop-color="#4cc3d4" stop-opacity=".4"/>
        </linearGradient>
      </defs>
      <circle cx="486" cy="84" r="46" fill="#c9f7e4" opacity=".16"/>
      <circle cx="486" cy="84" r="72" fill="none" stroke="#c9f7e4" stroke-opacity=".16" stroke-width="1.5"/>
      <path d="M0 246 C 92 188 172 234 252 198 S 402 150 502 194 S 600 222 640 188 V360 H0Z" fill="#ffffff" opacity=".055"/>
      <path d="M0 284 C 112 234 202 278 302 244 S 472 204 640 248 V360 H0Z" fill="#ffffff" opacity=".075"/>
      <g fill="none" stroke="#b9f3dd" stroke-opacity=".34" stroke-width="1.3">
        <path d="M336 92c42-30 96-22 126 8s84 28 124-2"/>
        <path d="M304 124c52-34 114-24 148 10s90 30 130 2"/>
        <path d="M272 158c60-36 126-24 164 12s94 30 136 6"/>
      </g>
      <path d="M-20 330 C 62 300 122 322 192 300 C 262 278 312 300 374 280 C 442 258 502 292 562 270 C 602 256 632 262 672 246" fill="none" stroke="url(#heroRiverGrad)" stroke-width="3.6" stroke-linecap="round"/>
      <path d="M-20 348 C 72 322 142 344 222 322 C 302 300 362 326 434 304 C 502 284 562 314 664 284" fill="none" stroke="#8ef0d0" stroke-opacity=".4" stroke-width="2" stroke-linecap="round" stroke-dasharray="2 10"/>
      <g transform="translate(430 236)">
        <circle r="30" fill="#081f19" opacity=".35"/>
        <circle r="21" fill="#9ff0d4"/>
        <path d="M0-12c6 7.5 10.5 12.8 10.5 19a10.5 10.5 0 0 1-21 0c0-6.2 4.5-11.5 10.5-19z" fill="#0f5d50"/>
      </g>
    </svg>`;
  }

  function packConfirmOptions(repo, extraFacts) {
    const r = repo && typeof repo === 'object' ? repo : {};
    const activos = toFiniteNumber(r.registrosActivos);
    const eliminados = toFiniteNumber(r.eliminadosLogicos);
    const archivos = toFiniteNumber(r.archivos);
    const facts = [];
    if (archivos !== null) facts.push({ label: 'Archivos del repositorio', value: formatNumber(archivos) });
    if (activos !== null) facts.push({ label: 'Registros activos', value: formatNumber(activos) });
    if (eliminados !== null) facts.push({ label: 'Eliminados lógicos pendientes', value: `${formatNumber(eliminados)} registros` });
    safeArray(extraFacts).forEach((fact) => facts.push(fact));
    return {
      title: 'Confirmar compactación PACK',
      eyebrow: 'Operación destructiva',
      icon: 'package',
      tone: 'danger',
      message: 'PACK elimina físicamente los registros marcados como eliminados lógicos y reemplaza los archivos Fnnn.dat por versiones compactas.',
      facts,
      points: [
        eliminados !== null && eliminados > 0
          ? `Se eliminarán físicamente ${formatNumber(eliminados)} registros marcados como eliminados lógicos.`
          : 'No hay registros marcados como eliminados lógicos en el estado actual; PACK reescribirá los archivos para compactar.',
        'Los archivos Fnnn.dat se reescriben sin los registros eliminados y su generación aumenta.',
        'Los índices actuales quedarán obsoletos si cambia la generación de datos; podrás reconstruirlos con INDEX.',
        'La compactación no se puede deshacer.'
      ],
      confirmLabel: 'Ejecutar PACK',
      confirmIcon: 'package'
    };
  }

  function activityItemHtml(operation) {
    const op = operation && typeof operation === 'object' ? operation : {};
    const meta = opMeta(op.tipo);
    return `<li class="activity-item">
      <div class="activity-top">
        <span class="badge badge-outline">${escapeHtml(meta.label)}</span>
        ${ui.stateBadgeHtml(op.estado)}
        <span class="activity-time">${escapeHtml(formatDateTime(op.fecha, { seconds: false }))}</span>
      </div>
      <p class="activity-summary">${op.resumen ? escapeHtml(op.resumen) : '<span class="muted">Sin resumen registrado.</span>'}</p>
      ${op.error ? `<p class="activity-error">${escapeHtml(op.error)}</p>` : ''}
      <p class="activity-meta">Duración: ${escapeHtml(formatDuration(op.duracionMs))} · Parámetros: ${escapeHtml(formatParams(op.parametros))}</p>
    </li>`;
  }

  views.inicio = {
    mount(root, ctx) {
      let data = null;

      function updateBanner(stateObj) {
        const host = root.querySelector('#inicio-live');
        if (host) ui.createOpBanner(host).update(stateObj || tracker.snapshot());
        syncQuickActions();
      }

      function syncQuickActions() {
        const snap = tracker.snapshot();
        const repoKnown = Boolean(data && data.estado && data.estado.repositorio);
        const repoExists = Boolean(repoKnown && data.estado.repositorio.existe);
        const blocked = snap.active || !repoExists;
        root.querySelectorAll('[data-inicio-action]').forEach((button) => {
          button.disabled = blocked;
          button.title = snap.active ? 'Hay una operación en ejecución' : !repoKnown ? 'No se pudo verificar el estado del repositorio' : !repoExists ? 'El repositorio no existe; genera datos primero' : '';
        });
        const hint = root.querySelector('#inicio-quick-hint');
        if (hint) {
          let text = '';
          if (snap.active) text = `Operación ${opMeta(snap.detalle && snap.detalle.tipo).label} en ejecución: las acciones rápidas se habilitan al finalizar.`;
          else if (!repoKnown) text = 'No se pudo verificar el estado del repositorio; revisa la conexión con el servidor.';
          else if (!repoExists) text = 'Genera primero un repositorio para poder indexar, verificar o compactar.';
          hint.textContent = text;
          hint.hidden = !text;
        }
      }

      function heroHtml(model) {
        const estado = model.estado;
        const repo = estado && estado.repositorio ? estado.repositorio : null;
        const exists = Boolean(repo && repo.existe);
        let text = 'Consultando el estado del repositorio en el servidor…';
        if (!model.loading && !estado) text = 'No se pudo consultar el estado del repositorio. Revisa la conexión con el backend.';
        else if (estado && exists) {
          text = `El repositorio está disponible con ${formatNumber(repo.archivos)} componentes y ${formatNumber(repo.registrosActivos)} registros activos. Última operación registrada: ${repo.ultimaOperacion || 'sin registrar'}.`;
        } else if (estado && !exists) {
          text = 'Todavía no existe un repositorio de datos. Genera un conjunto inicial para comenzar a indexar, consultar y compactar.';
        }
        const chips = [];
        if (estado) {
          chips.push(`<span class="hero-chip">${icon('layers')}Formato v${escapeHtml(estado.formato === null || estado.formato === undefined ? '—' : estado.formato)}</span>`);
          if (exists) {
            if (repo.actualizado) chips.push(`<span class="hero-chip">${icon('clock')}Actualizado ${escapeHtml(formatDateTime(repo.actualizado))}</span>`);
            chips.push(`<span class="hero-chip">${icon('database')}Generación de datos ${escapeHtml(formatNumber(repo.generacionDatos))}</span>`);
          }
          if (repo && repo.ruta) {
            chips.push(`<span class="hero-chip" title="${escapeHtml(repo.ruta)}">${icon('folder')}<span class="hero-chip-path">${escapeHtml(repo.ruta)}</span></span>`);
          }
        }
        const snap = tracker.snapshot();
        const blocked = snap.active || !exists;
        const disabledAttr = blocked ? ' disabled' : '';
        return `<section class="hero" aria-labelledby="hero-title">
          ${heroArtSvg()}
          <div class="hero-content">
            <p class="hero-eyebrow">AquaData LSDFMS · Monitoreo de la cuenca del Rímac</p>
            <h1 class="hero-title" id="hero-title">Resumen del repositorio</h1>
            <p class="hero-text">${escapeHtml(text)}</p>
            ${chips.length ? `<div class="hero-meta">${chips.join('')}</div>` : ''}
            <div class="hero-actions">
              <button type="button" class="btn btn-hero" data-inicio-action="index"${disabledAttr}>${icon('layers')}<span>INDEX</span></button>
              <button type="button" class="btn btn-hero-ghost" data-inicio-action="verificar"${disabledAttr}>${icon('shield')}<span>Verificar</span></button>
              <button type="button" class="btn btn-hero-ghost" data-inicio-action="pack"${disabledAttr}>${icon('package')}<span>PACK</span></button>
              <a class="hero-link" href="#/procesamiento">Más operaciones ${icon('arrow-right')}</a>
            </div>
            <p class="hero-hint" id="inicio-quick-hint" hidden></p>
          </div>
        </section>
        <div class="op-banner-slot" id="inicio-live"></div>`;
      }

      function skeletonBodyHtml() {
        return `<div class="kpi-grid" aria-hidden="true">${Array.from({ length: 4 })
          .map(() => '<div class="skeleton sk-kpi"></div>')
          .join('')}</div>
        <div class="grid-dashboard" aria-hidden="true">
          <div class="sk-panel">${ui.skeletonLines([35, 92, 84, 90, 72])}</div>
          <div class="sk-panel">${ui.skeletonLines([42, 90, 76, 86, 64])}</div>
        </div>`;
      }

      function indicesFromModel(model, repo) {
        if (model.indices && Array.isArray(model.indices.indices)) {
          return model.indices.indices.map((entry) => Object.assign({}, entry));
        }
        if (repo && Array.isArray(repo.indices) && repo.indices.length) {
          return repo.indices.map((entry) => Object.assign({}, entry, { construido: entry.construido !== undefined ? entry.construido : true }));
        }
        return null;
      }

      function bodyHtml(model) {
        const estado = model.estado;
        const repo = estado && estado.repositorio ? estado.repositorio : null;
        const exists = Boolean(repo && repo.existe);

        if (!estado) {
          if (model.loading) return `<div class="panel">${ui.loadingRegionHtml('Cargando resumen del repositorio…', ui.skeletonLines([30, 92, 84, 60]))}</div>`;
          return `<div class="panel">${ui.errorStateHtml('No se pudo cargar el estado del repositorio', model.estadoError || 'Error al consultar /api/estado.', [
            ui.btnHtml({ label: 'Reintentar', variant: 'btn-ghost', iconName: 'refresh', attrs: 'data-inicio-retry' })
          ])}</div>`;
        }

        const indexEntries = indicesFromModel(model, repo);
        const readyCount = indexEntries ? indexEntries.filter((entry) => entry.construido !== false && entry.actualizado === true).length : 0;
        const activityPanel = () => {
          let activityBody;
          if (model.historialError) {
            activityBody = ui.alertHtml({ tone: 'error', title: 'No se pudo cargar la actividad reciente', text: model.historialError, actions: ui.btnHtml({ label: 'Reintentar', variant: 'btn-ghost', size: 'btn-sm', iconName: 'refresh', attrs: 'data-inicio-retry' }) });
          } else {
            const ops = safeArray(model.historial && model.historial.operaciones);
            activityBody = ops.length
              ? `<ul class="activity-list">${ops.map(activityItemHtml).join('')}</ul>`
              : ui.emptyStateHtml({ iconName: 'history', title: 'Aún no hay operaciones registradas', text: 'Cuando ejecutes INDEX, PACK o cualquier otra operación aparecerá aquí su resultado.', compact: true });
          }
          return `<section class="panel" aria-labelledby="home-activity-title">
            ${ui.panelHeadHtml({
              eyebrow: 'Trazabilidad',
              title: 'Actividad reciente',
              titleId: 'home-activity-title',
              sub: 'Últimas operaciones reportadas por el historial.',
              actions: `<a class="btn btn-ghost btn-sm" href="#/reportes">Ver historial ${icon('arrow-right')}</a>`
            })}
            ${activityBody}
          </section>`;
        };

        if (!exists) {
          const empty = ui.emptyStateHtml({
            iconName: 'database',
            title: 'El repositorio de datos aún no existe',
            text: 'Genera un conjunto inicial de archivos Fnnn.dat para comenzar a indexar, consultar y compactar la bitácora de monitoreo del río Rímac.',
            actions: [
              ui.btnHtml({ label: 'Generar datos', variant: 'btn-primary', iconName: 'sparkles', href: '#/procesamiento?accion=generar' }),
              ui.btnHtml({ label: 'Revisar configuración', variant: 'btn-ghost', iconName: 'settings', href: '#/configuracion' })
            ]
          });
          const indicesHint = `<div class="info-note mt-12">${icon('layers')}<div><p class="info-note-title">Índices configurados</p><p>El repositorio usa 5 índices en disco (id, estación, parámetro, fecha y cuenca) con búsqueda binaria O(log n). Cuando generes los datos podrás construir los índices con INDEX.</p></div></div>`;
          return `<div class="panel">${empty}${indicesHint}</div>
          <div class="grid-dashboard">
            <section class="panel" aria-labelledby="home-start-title">
              ${ui.panelHeadHtml({ eyebrow: 'Primeros pasos', title: 'Puesta en marcha', titleId: 'home-start-title' })}
              <ol class="confirm-points">
                <li>Genera el repositorio sintético calibrado desde <a href="#/procesamiento?accion=generar">Procesamiento</a>.</li>
                <li>Ejecuta <strong>INDEX</strong> para construir los cinco índices en disco.</li>
                <li>Explora las mediciones por ID, estación, parámetro, fecha o cuenca.</li>
              </ol>
            </section>
            ${activityPanel()}
          </div>`;
        }

        const dots = FIELDS.map((field) => {
          const entry = indexEntries ? indexEntries.find((item) => item.campo === field) : null;
          let dotClass = 'is-missing';
          let label = 'No construido';
          if (entry) {
            if (entry.construido !== false && entry.actualizado === true) {
              dotClass = 'is-ready';
              label = 'Actualizado';
            } else if (entry.construido === false) {
              dotClass = 'is-missing';
              label = 'No construido';
            } else {
              dotClass = 'is-stale';
              label = 'Obsoleto';
            }
          }
          return `<span class="kpi-dot ${dotClass}" title="${escapeHtml(`${FIELD_INFO[field].label}: ${label}`)}"></span>`;
        }).join('');

        const kpis = `<div class="kpi-grid">
          <article class="kpi-card">
            <div class="kpi-top"><span class="kpi-icon" aria-hidden="true">${icon('folder')}</span><span class="kpi-label">Archivos</span></div>
            <p class="kpi-value">${escapeHtml(formatNumber(repo.archivos))}</p>
            <p class="kpi-sub">${escapeHtml(formatNumber(repo.registrosTotales))} registros totales en disco</p>
          </article>
          <article class="kpi-card">
            <div class="kpi-top"><span class="kpi-icon" aria-hidden="true">${icon('droplet')}</span><span class="kpi-label">Registros activos</span></div>
            <p class="kpi-value">${escapeHtml(formatNumber(repo.registrosActivos))}</p>
            <p class="kpi-sub">${Number(repo.eliminadosLogicos) > 0 ? `${escapeHtml(formatNumber(repo.eliminadosLogicos))} eliminados lógicos pendientes` : 'Sin eliminados lógicos pendientes'}</p>
          </article>
          <article class="kpi-card">
            <div class="kpi-top"><span class="kpi-icon" aria-hidden="true">${icon('database')}</span><span class="kpi-label">Tamaño de datos</span></div>
            <p class="kpi-value">${escapeHtml(formatBytes(repo.tamanoDatos))}</p>
            <p class="kpi-sub">Índices: ${escapeHtml(formatBytes(repo.tamanoIndices))}</p>
          </article>
          <article class="kpi-card">
            <div class="kpi-top"><span class="kpi-icon" aria-hidden="true">${icon('layers')}</span><span class="kpi-label">Índices actualizados</span></div>
            <p class="kpi-value">${escapeHtml(String(readyCount))}/5</p>
            <p class="kpi-sub">Generación de datos ${escapeHtml(formatNumber(repo.generacionDatos))}</p>
            <div class="kpi-dots" role="img" aria-label="${escapeHtml(`${readyCount} de 5 índices actualizados`)}">${dots}</div>
          </article>
        </div>`;

        let indicesBody = '';
        if (model.indicesError && !indexEntries) {
          indicesBody = ui.alertHtml({ tone: 'error', title: 'No se pudo consultar el estado de los índices', text: model.indicesError, actions: ui.btnHtml({ label: 'Reintentar', variant: 'btn-ghost', size: 'btn-sm', iconName: 'refresh', attrs: 'data-inicio-retry' }) });
        } else if (!indexEntries) {
          indicesBody = ui.alertHtml({ tone: 'warning', title: 'Índices sin información', text: 'El servidor no devolvió el estado de los índices configurados.' });
        } else {
          indicesBody = `<ul class="index-list">${FIELDS.map((field) => {
            const info = FIELD_INFO[field];
            const entry = indexEntries.find((item) => item.campo === field) || { campo: field, construido: false, actualizado: false };
            const built = entry.construido !== false;
            const metaLine = built
              ? `${formatNumber(entry.entradas)} entradas · ${formatNumber(entry.particiones)} particiones${entry.tamano !== undefined && entry.tamano !== null ? ` · ${formatBytes(entry.tamano)}` : ''}`
              : 'Sin particiones en disco';
            return `<li class="index-row">
              <div class="index-row-main">
                <span class="index-field">${escapeHtml(field)}</span>
                <div>
                  <p class="index-name">${escapeHtml(info.title)}</p>
                  <p class="index-desc">${escapeHtml(entry.proposito || info.description)}</p>
                </div>
              </div>
              <div class="index-meta">
                ${ui.indexBadgeHtml(entry)}
                <span>${escapeHtml(metaLine)}</span>
              </div>
            </li>`;
          }).join('')}</ul>`;
        }

        const staleAlert = readyCount < 5
          ? `<div class="alert alert-warning" role="status">
              ${icon('alert-triangle')}
              <div class="alert-content">
                <p class="alert-title">${5 - readyCount} de 5 índices necesitan reconstrucción</p>
                <p class="alert-text">Hay índices obsoletos o sin construir; las consultas sobre esos campos responderán con error hasta ejecutar INDEX.</p>
                <div class="alert-actions"><a class="btn btn-ghost btn-sm" href="#/indices">Revisar índices ${icon('arrow-right')}</a></div>
              </div>
            </div>`
          : '';

        const indicesPanel = `<section class="panel" aria-labelledby="home-index-title">
          ${ui.panelHeadHtml({
            eyebrow: 'LSDFMS',
            title: 'Estado de los índices',
            titleId: 'home-index-title',
            sub: 'Cinco índices configurados sobre los campos de búsqueda del repositorio.',
            actions: `<a class="btn btn-ghost btn-sm" href="#/indices">Ver detalle ${icon('arrow-right')}</a>`
          })}
          ${indicesBody}
        </section>`;

        return `${kpis}
        ${staleAlert}
        <div class="grid-dashboard">
          ${indicesPanel}
          ${activityPanel()}
        </div>`;
      }

      function paint(model) {
        root.innerHTML = `<div class="view">
          ${heroHtml(model)}
          <div id="inicio-body">${bodyHtml(model)}</div>
        </div>`;
        updateBanner();
      }

      async function load(showSkeleton) {
        if (showSkeleton) paint({ loading: true, estado: null });
        const [estadoRes, indicesRes, historialRes] = await Promise.allSettled([api('estado'), api('indices'), api('historial?limite=5')]);
        if (!ctx.isCurrent()) return;
        data = {
          estado: estadoRes.status === 'fulfilled' ? estadoRes.value : null,
          estadoError: estadoRes.status === 'rejected' ? errorMessage(estadoRes.reason, 'Error al consultar /api/estado.') : null,
          indices: indicesRes.status === 'fulfilled' ? indicesRes.value : null,
          indicesError: indicesRes.status === 'rejected' ? errorMessage(indicesRes.reason, 'Error al consultar /api/indices.') : null,
          historial: historialRes.status === 'fulfilled' ? historialRes.value : null,
          historialError: historialRes.status === 'rejected' ? errorMessage(historialRes.reason, 'Error al consultar /api/historial.') : null
        };
        paint({ loading: false, estado: data.estado, indices: data.indices, historial: data.historial, estadoError: data.estadoError, indicesError: data.indicesError, historialError: data.historialError });
      }

      async function handleQuickAction(action) {
        if (!data || !data.estado || !data.estado.repositorio || !data.estado.repositorio.existe) {
          toast('El repositorio no existe. Genera datos primero en Procesamiento.', 'info');
          return;
        }
        if (tracker.snapshot().active) {
          toast('Ya hay una operación en ejecución. Espera a que termine.', 'info');
          return;
        }
        const repo = data.estado.repositorio;
        if (action === 'index') {
          await launchOperation('index', {});
        } else if (action === 'verificar') {
          await launchOperation('verificar', {});
        } else if (action === 'pack') {
          const confirmed = await confirmAction(packConfirmOptions(repo));
          if (confirmed) await launchOperation('pack', {}, { confirm: true });
        }
      }

      ctx.delegate('[data-inicio-action]', (event, button) => {
        handleQuickAction(button.getAttribute('data-inicio-action'));
      });
      ctx.delegate('[data-inicio-retry]', () => load(false));
      ctx.onTracker((stateObj) => updateBanner(stateObj));
      ctx.setReload(() => load(false));

      load(true);
    }
  };

  /* ------------------------------------------------------------------------
   * 2. Mediciones
   * ---------------------------------------------------------------------- */
  const QUERY_CHIPS = [
    { campo: 'id', label: 'Buscar por id', iconName: 'search' },
    { campo: 'fecha', label: 'Rango de fechas', iconName: 'clock' },
    { campo: 'estacion', label: 'Por estación', iconName: 'pin' },
    { campo: 'parametro', label: 'Por parámetro', iconName: 'droplet' },
    { campo: 'cuenca', label: 'Por cuenca', iconName: 'layers' }
  ];

  const QUERY_HINTS = {
    id: 'Búsqueda exacta O(log n) sobre el índice primario único: localiza el registro por su ID y lo lee directamente en Fnnn.dat.',
    estacion: 'Historial de una estación usando el índice secundario de estación (códigos 101–112).',
    parametro: 'Registros asociados a un parámetro del catálogo usando el índice de parámetro.',
    cuenca: 'Registros del ámbito territorial usando el índice de cuenca (1 Alta, 2 Media, 3 Baja).',
    fecha: 'Rango sobre el índice ordenado de fechas. Si omites un extremo se usa el mínimo o máximo disponible (hora local America/Lima, UTC-5).'
  };

  function medicionesState() {
    if (!state.mediciones) {
      state.mediciones = {
        campo: 'id',
        clave: '',
        desde: '',
        hasta: '',
        limite: 50,
        lastQuery: null,
        response: null,
        error: null,
        conflict: null
      };
    }
    return state.mediciones;
  }

  function medicionesSkeletonHtml() {
    return `<div class="panel">${ui.skeletonLines([24, 88, 70])}</div>
      <div class="panel">${ui.loadingRegionHtml('Cargando catálogos de consulta…', `<div class="sk-panel" style="border:0;padding:0;box-shadow:none;">${ui.skeletonLines([20, 96, 80, 40])}</div>`)}</div>`;
  }

  function valueFieldHtml(campo, vm, catalogs) {
    const esquema = catalogs.esquema;
    const estaciones = catalogs.estaciones;
    if (campo === 'fecha') {
      return `<div class="field-pair">
        <div class="field">
          <label for="q-desde">Desde <span class="field-optional">(opcional)</span></label>
          <input class="input" type="date" id="q-desde" name="desde" value="${escapeHtml(vm.desde || '')}">
        </div>
        <div class="field">
          <label for="q-hasta">Hasta <span class="field-optional">(opcional)</span></label>
          <input class="input" type="date" id="q-hasta" name="hasta" value="${escapeHtml(vm.hasta || '')}">
        </div>
      </div>`;
    }
    const labels = { id: 'ID del registro', estacion: 'Estación', parametro: 'Parámetro', cuenca: 'Cuenca' };
    const label = labels[campo] || 'Clave';
    let items = null;
    if (campo === 'estacion' && estaciones.length) {
      items = estaciones.map((e) => ({ value: e.codigo, label: `${e.codigo} · ${e.nombre || 'Estación'}` }));
    } else if (campo === 'parametro') {
      const parametros = safeArray(esquema && esquema.parametros);
      if (parametros.length) items = parametros.map((p) => ({ value: p.codigo, label: `${p.codigo} · ${p.nombre || 'Parámetro'}` }));
    } else if (campo === 'cuenca') {
      const cuencas = safeArray(esquema && esquema.cuencas);
      if (cuencas.length) items = cuencas.map((c) => ({ value: c.codigo, label: `${c.codigo} · ${c.nombre || 'Cuenca'}` }));
    }
    if (items) {
      const selected = vm.clave === null || vm.clave === undefined ? '' : String(vm.clave);
      const exists = items.some((item) => String(item.value) === selected);
      const extra = selected !== '' && !exists ? [{ value: selected, label: `Código ${selected}` }] : [];
      return `<div class="field">
        <label for="q-clave">${escapeHtml(label)}</label>
        <select class="input" id="q-clave" name="clave">${queryOptionsHtml(items.concat(extra), selected, 'Selecciona una opción…')}</select>
      </div>`;
    }
    const placeholders = {
      id: 'Ej. 10000000001',
      estacion: 'Código de estación (ej. 101)',
      parametro: 'Código de parámetro (ej. 1)',
      cuenca: 'Código de cuenca (1–3)'
    };
    return `<div class="field">
      <label for="q-clave">${escapeHtml(label)}</label>
      <input class="input" type="text" inputmode="numeric" autocomplete="off" id="q-clave" name="clave" value="${escapeHtml(vm.clave || '')}" placeholder="${escapeHtml(placeholders[campo] || 'Clave numérica')}">
    </div>`;
  }

  function isClaveCompatible(campo, raw, catalogs) {
    const value = String(raw === null || raw === undefined ? '' : raw).trim();
    if (!value) return false;
    if (campo === 'id') return /^-?\d+$/.test(value);
    if (campo === 'estacion') {
      if (catalogs.estaciones.length) return catalogs.estaciones.some((e) => String(e.codigo) === value);
      return /^-?\d+$/.test(value);
    }
    if (campo === 'parametro') {
      const list = safeArray(catalogs.esquema && catalogs.esquema.parametros);
      return list.length ? list.some((p) => String(p.codigo) === value) : /^-?\d+$/.test(value);
    }
    if (campo === 'cuenca') {
      const list = safeArray(catalogs.esquema && catalogs.esquema.cuencas);
      return list.length ? list.some((c) => String(c.codigo) === value) : /^-?\d+$/.test(value);
    }
    return false;
  }

  function describeQuery(consulta) {
    if (!consulta || typeof consulta !== 'object') return 'Consulta';
    const campo = String(consulta.campo || '');
    const label = FIELD_INFO[campo] ? FIELD_INFO[campo].label : campo || 'Consulta';
    if (campo === 'fecha') {
      return `${label}: ${consulta.desde || 'inicio disponible'} → ${consulta.hasta || 'fin disponible'}`;
    }
    return `${label} = ${formatParamValue(consulta.clave)} · límite ${formatParamValue(consulta.limite)}`;
  }

  function querySubLabel(campo) {
    if (campo === 'id') return 'Coincidencia exacta';
    if (campo === 'fecha') return 'En el rango consultado';
    return 'Coincidencias en índice';
  }

  views.mediciones = {
    mount(root, ctx) {
      const vm = medicionesState();
      let seq = 0;
      let catalogs = { esquema: null, estaciones: [] };
      let renderedCampo = vm.campo;

      root.innerHTML = `<div class="view">
        ${ui.viewHeadHtml({
          eyebrow: 'Consulta indexada',
          title: 'Mediciones',
          sub: 'Explora los registros activos del repositorio (mediciones, estaciones y alertas) usando los índices en disco.'
        })}
        <div class="op-banner-slot" id="med-banner"></div>
        <div id="med-body">${medicionesSkeletonHtml()}</div>
      </div>`;
      const bodyHost = root.querySelector('#med-body');
      const banner = ui.createOpBanner(root.querySelector('#med-banner'));
      banner.update(tracker.snapshot());
      ctx.onTracker((stateObj) => banner.update(stateObj));

      let form = null;

      ctx.onCleanup(() => {
        seq += 1;
        if (!form || !document.contains(form)) return;
        try {
          const campoEl = form.querySelector('#q-campo');
          if (campoEl && FIELDS.includes(campoEl.value)) vm.campo = campoEl.value;
          const claveEl = form.querySelector('#q-clave');
          if (claveEl && renderedCampo !== 'fecha') vm.clave = claveEl.value.trim();
          const desdeEl = form.querySelector('#q-desde');
          if (desdeEl) vm.desde = desdeEl.value;
          const hastaEl = form.querySelector('#q-hasta');
          if (hastaEl) vm.hasta = hastaEl.value;
          const limiteEl = form.querySelector('#q-limite');
          if (limiteEl) vm.limite = Number(limiteEl.value) || 50;
        } catch (error) {
          // Ignore snapshot errors while leaving the view.
        }
      });

      (async function setup() {
        const [esqRes, estRes] = await Promise.allSettled([getEsquema(), getEstaciones(true)]);
        if (!ctx.isCurrent()) return;
        const esquema = esqRes.status === 'fulfilled' && esqRes.value ? esqRes.value : null;
        const estaciones = estRes.status === 'fulfilled' && estRes.value && Array.isArray(estRes.value.estaciones) ? estRes.value.estaciones : [];
        catalogs = { esquema, estaciones };

        // Apply prefill from hash query (e.g. #/mediciones?campo=estacion&clave=101).
        let autoQuery = false;
        const queryCampo = String(ctx.query.get('campo') || '').trim().toLowerCase();
        if (FIELDS.includes(queryCampo)) {
          vm.campo = queryCampo;
          if (queryCampo === 'fecha') {
            vm.desde = sanitizeDateInput(ctx.query.get('desde'));
            vm.hasta = sanitizeDateInput(ctx.query.get('hasta'));
            autoQuery = Boolean(vm.desde || vm.hasta);
          } else {
            const queryClave = String(ctx.query.get('clave') || '').trim();
            if (queryClave) {
              vm.clave = queryClave;
              autoQuery = true;
            }
          }
          const queryLimite = Number(ctx.query.get('limite'));
          if (LIMITS.includes(queryLimite)) vm.limite = queryLimite;
          try {
            window.history.replaceState(null, '', `${window.location.pathname}${window.location.search}#/mediciones`);
          } catch (error) {
            // History replacement is optional (e.g. restricted contexts).
          }
        }
        if (!FIELDS.includes(vm.campo)) vm.campo = 'id';
        if (!LIMITS.includes(Number(vm.limite))) vm.limite = 50;
        renderedCampo = vm.campo;

        const shortcutsHtml = QUERY_CHIPS.map(
          (chip) => `<button type="button" class="chip" data-chip="${chip.campo}">${icon(chip.iconName)}<span>${escapeHtml(chip.label)}</span></button>`
        ).join('');
        const catalogWarning = !esquema && !estaciones.length
          ? `<div class="mb-12">${ui.alertHtml({
              tone: 'warning',
              title: 'Catálogos no disponibles',
              text: 'No se pudieron cargar los catálogos desde /api/esquema y /api/estaciones. Puedes ingresar códigos numéricos manualmente o reintentar con el botón Actualizar.'
            })}</div>`
          : '';

        bodyHost.innerHTML = `
          <section class="panel query-panel" aria-labelledby="q-title">
            ${ui.panelHeadHtml({
              eyebrow: 'Constructor de consultas',
              title: 'Buscar registros activos',
              titleId: 'q-title',
              actions: `<div class="query-shortcuts"><span class="query-shortcuts-label">Atajos</span><div class="chip-row" role="group" aria-label="Atajos de consulta">${shortcutsHtml}</div></div>`
            })}
            ${catalogWarning}
            <form id="query-form" class="query-form" novalidate>
              <div class="form-row query-row">
                <div class="field">
                  <label for="q-campo">Campo indexado</label>
                  <select class="input" id="q-campo" name="campo">${queryOptionsHtml(FIELDS.map((field) => ({ value: field, label: `${field} · ${FIELD_INFO[field].label}` })), vm.campo)}</select>
                </div>
                <div class="field-grow" id="q-value-field">${valueFieldHtml(vm.campo, vm, catalogs)}</div>
                <div class="field">
                  <label for="q-limite">Límite de resultados</label>
                  <select class="input" id="q-limite" name="limite">${queryOptionsHtml(LIMITS.map((limit) => ({ value: limit, label: `${limit} registros` })), vm.limite)}</select>
                </div>
                <div class="field field-actions">
                  <button type="submit" class="btn btn-primary" id="q-submit">${icon('search')}<span>Consultar</span></button>
                  <button type="button" class="btn btn-ghost" id="q-reset">Limpiar</button>
                </div>
              </div>
              <p class="form-error" id="q-error" role="alert" hidden></p>
              <p class="field-hint query-hint" id="q-hint">${escapeHtml(QUERY_HINTS[vm.campo])}</p>
            </form>
          </section>
          <p class="sr-only" id="q-announcer" role="status" aria-live="polite"></p>
          <section id="q-results" class="results-region" aria-label="Resultados de la consulta"></section>
        `;

        form = bodyHost.querySelector('#query-form');
        const selectCampo = form.querySelector('#q-campo');
        const valueFieldHost = form.querySelector('#q-value-field');
        const limitSelect = form.querySelector('#q-limite');
        const hintEl = form.querySelector('#q-hint');
        const errorEl = form.querySelector('#q-error');
        const resultsEl = bodyHost.querySelector('#q-results');
        const announcer = bodyHost.querySelector('#q-announcer');
        const submitBtn = form.querySelector('#q-submit');
        const resetBtn = form.querySelector('#q-reset');

        function setFormError(message, fieldId) {
          form.querySelectorAll('[aria-invalid="true"]').forEach((el) => el.removeAttribute('aria-invalid'));
          if (!message) {
            errorEl.hidden = true;
            errorEl.innerHTML = '';
            return;
          }
          errorEl.innerHTML = `${icon('alert-triangle')}<span>${escapeHtml(message)}</span>`;
          errorEl.hidden = false;
          if (fieldId) {
            const field = form.querySelector(`#${fieldId}`);
            if (field) {
              field.setAttribute('aria-invalid', 'true');
              field.focus();
            }
          }
        }

        function snapshotCurrentField() {
          if (renderedCampo === 'fecha') {
            const desdeEl = form.querySelector('#q-desde');
            const hastaEl = form.querySelector('#q-hasta');
            vm.desde = desdeEl ? desdeEl.value.trim() : '';
            vm.hasta = hastaEl ? hastaEl.value.trim() : '';
          } else {
            const claveEl = form.querySelector('#q-clave');
            vm.clave = claveEl ? claveEl.value.trim() : '';
          }
        }

        function renderValueField() {
          valueFieldHost.innerHTML = valueFieldHtml(vm.campo, vm, catalogs);
          renderedCampo = vm.campo;
          hintEl.textContent = QUERY_HINTS[vm.campo] || '';
          form.querySelectorAll('[aria-invalid="true"]').forEach((el) => el.removeAttribute('aria-invalid'));
        }

        function applyForm() {
          selectCampo.value = vm.campo;
          limitSelect.value = String(vm.limite);
          renderValueField();
          setFormError('');
        }

        function setSubmitting(busy) {
          submitBtn.disabled = busy;
          submitBtn.classList.toggle('is-busy', busy);
          submitBtn.innerHTML = busy ? `${icon('refresh')}<span>Consultando…</span>` : `${icon('search')}<span>Consultar</span>`;
          resultsEl.setAttribute('aria-busy', busy ? 'true' : 'false');
        }

        function conflictHtml(message) {
          return `<div class="alert alert-warning" role="alert">
            ${icon('alert-triangle')}
            <div class="alert-content">
              <p class="alert-title">El índice no está disponible para esta consulta</p>
              <p class="alert-text">${escapeHtml(message)} Los índices de este campo no existen o están obsoletos respecto a la generación de datos actual. Reconstruye los índices con INDEX y vuelve a intentar.</p>
              <div class="alert-actions">
                <button type="button" class="btn btn-primary btn-sm" data-action="run-index">${icon('layers')}<span>Reconstruir índices (INDEX)</span></button>
                <button type="button" class="btn btn-ghost btn-sm" data-action="retry-last-query">${icon('refresh')}<span>Reintentar consulta</span></button>
              </div>
            </div>
          </div>`;
        }

        function tileHtml(tile) {
          return `<div class="stat-tile">
            <p class="stat-label">${escapeHtml(tile.label)}</p>
            <p class="stat-value">${tile.valueHtml ? tile.value : escapeHtml(tile.value)}</p>
            <p class="stat-sub">${escapeHtml(tile.sub || '')}</p>
          </div>`;
        }

        function responseHtml(data, lastQuery) {
          const consulta = data.consulta && typeof data.consulta === 'object' ? data.consulta : lastQuery || {};
          const campo = String(consulta.campo || lastQuery && lastQuery.campo || '');
          const resultados = Array.isArray(data.resultados) ? data.resultados : [];
          const indexInfo = data.indice && typeof data.indice === 'object' ? data.indice : null;
          const truncated = data.truncado === true;
          const msValue = toFiniteNumber(data.ms);
          const msText = msValue === null ? '—' : `${formatDecimal(msValue, Number.isInteger(msValue) ? 0 : 2)} ms`;
          const tiles = [
            { label: 'Total', value: formatNumber(data.total), sub: querySubLabel(campo) },
            {
              label: 'Mostrados',
              value: formatNumber(data.mostrados),
              sub: truncated ? `Límite ${formatNumber(consulta.limite)} · truncado` : 'Resultados devueltos'
            },
            { label: 'Lecturas de índice', value: formatNumber(data.lecturasIndice), sub: 'Accesos al índice en disco' },
            { label: 'Tiempo', value: msText, sub: 'Medido por el servidor' },
            { label: 'Omitidos eliminados', value: formatNumber(data.omitidosEliminados), sub: 'Excluidos por marca ELIMINADO' },
            {
              label: 'Índice',
              value: `<span class="badge badge-success">${icon('check-circle')}Vigente</span>`,
              valueHtml: true,
              sub: indexInfo ? `${formatNumber(indexInfo.entradas)} entradas · ${formatNumber(indexInfo.particiones)} particiones` : 'Sin detalle del índice'
            }
          ];
          let notice = '';
          if (truncated) {
            notice = ui.alertHtml({
              tone: 'info',
              title: 'Resultados truncados',
              text:
                campo === 'fecha'
                  ? `Se alcanzó el límite de ${formatNumber(consulta.limite)} resultados. Ajusta el rango de fechas o aumenta el límite (máx. 200) para ver más registros.`
                  : `La consulta devolvió ${formatNumber(data.mostrados)} de ${formatNumber(data.total)} coincidencias porque alcanzó el límite de ${formatNumber(consulta.limite)}. Aumenta el límite (máx. 200) o precisa la búsqueda.`
            });
          }
          const subtitle = resultados.length
            ? `Se muestran ${formatNumber(resultados.length)} registros activos. Usa el botón de cada fila para expandir su detalle y ubicación en disco.`
            : 'La consulta no devolvió registros activos.';
          const tableHtml = resultados.length
            ? ui.renderRecordsTable(resultados, { prefix: 'q', caption: 'Resultados de la consulta' })
            : ui.emptyStateHtml({
                iconName: 'search',
                title: 'Sin resultados',
                text: 'No se encontraron registros activos para esta consulta. Prueba con otra clave o revisa el rango de fechas.',
                compact: true
              });
          return `<div class="panel">
            ${ui.panelHeadHtml({ eyebrow: 'Resultados', title: describeQuery(consulta), sub: subtitle, titleId: 'q-summary-title' })}
            <div class="stat-strip stat-strip-6">${tiles.map(tileHtml).join('')}</div>
            ${notice ? `<div class="mt-12">${notice}</div>` : ''}
            <div class="mt-12">${tableHtml}</div>
          </div>`;
        }

        function renderResults() {
          if (vm.response) {
            resultsEl.innerHTML = responseHtml(vm.response, vm.lastQuery);
            return;
          }
          if (vm.conflict) {
            resultsEl.innerHTML = `<div class="panel">${conflictHtml(vm.conflict)}</div>`;
            return;
          }
          if (vm.error) {
            resultsEl.innerHTML = `<div class="panel">${ui.errorStateHtml('No se pudo completar la consulta', vm.error, [
              ui.btnHtml({ label: 'Reintentar consulta', variant: 'btn-ghost', iconName: 'refresh', attrs: 'data-action="retry-last-query"' })
            ])}</div>`;
            return;
          }
          resultsEl.innerHTML = `<div class="panel">${ui.emptyStateHtml({
            iconName: 'compass',
            tone: 'plain',
            title: 'Arma tu consulta',
            text: 'Elige un campo indexado, define la clave o el rango de fechas y pulsa Consultar. Los resultados muestran solo registros activos y puedes expandir cada fila para ver su detalle.'
          })}</div>`;
        }

        function readQueryFromForm() {
          const campo = FIELDS.includes(selectCampo.value) ? selectCampo.value : 'id';
          const limite = Number(limitSelect.value) || 50;
          if (campo === 'fecha') {
            const desdeEl = form.querySelector('#q-desde');
            const hastaEl = form.querySelector('#q-hasta');
            const desde = desdeEl ? desdeEl.value.trim() : '';
            const hasta = hastaEl ? hastaEl.value.trim() : '';
            if (desde && !isIsoDate(desde)) return { error: 'La fecha "Desde" no tiene un formato válido (AAAA-MM-DD).', fieldId: 'q-desde' };
            if (hasta && !isIsoDate(hasta)) return { error: 'La fecha "Hasta" no tiene un formato válido (AAAA-MM-DD).', fieldId: 'q-hasta' };
            if (desde && hasta && desde > hasta) return { error: 'La fecha "Desde" no puede ser posterior a la fecha "Hasta".', fieldId: 'q-desde' };
            return { query: { campo, desde, hasta, limite } };
          }
          const claveEl = form.querySelector('#q-clave');
          const raw = claveEl ? claveEl.value.trim() : '';
          if (!raw) return { error: 'Ingresa o selecciona una clave para consultar.', fieldId: 'q-clave' };
          if (!/^-?\d+$/.test(raw)) return { error: 'La clave debe ser un número entero.', fieldId: 'q-clave' };
          return { query: { campo, clave: raw, limite } };
        }

        function announce(data) {
          announcer.textContent = `Consulta completada: ${formatNumber(data.mostrados)} mostrados de ${formatNumber(data.total)}. Tiempo ${formatParamValue(data.ms)} milisegundos.`;
        }

        async function runQuery(query, options) {
          const opts = options || {};
          const requestId = ++seq;
          vm.lastQuery = Object.assign({}, query);
          vm.response = null;
          vm.error = null;
          vm.conflict = null;
          if (opts.fromForm) {
            vm.campo = query.campo;
            vm.limite = Number(query.limite) || 50;
            if (query.campo === 'fecha') {
              vm.desde = query.desde || '';
              vm.hasta = query.hasta || '';
            } else {
              vm.clave = query.clave || '';
            }
            renderedCampo = query.campo;
          }
          resultsEl.innerHTML = ui.loadingRegionHtml(
            'Ejecutando consulta indexada…',
            `<div class="panel"><div class="sk-line sk-title skeleton" style="width: 34%; height: 18px;"></div><div class="stat-strip mt-16">${Array.from({ length: 6 })
              .map(() => '<div class="skeleton" style="height: 84px; border-radius: var(--radius-md);"></div>')
              .join('')}</div><div class="mt-16">${ui.skeletonLines([100, 100, 100, 100, 100])}</div></div>`
          );
          setSubmitting(true);
          try {
            const params = { campo: query.campo, limite: query.limite };
            if (query.campo === 'fecha') {
              if (query.desde) params.desde = query.desde;
              if (query.hasta) params.hasta = query.hasta;
            } else {
              params.clave = query.clave;
            }
            const data = await api(`consultas${buildQuery(params)}`);
            if (!ctx.isCurrent() || requestId !== seq) return;
            vm.response = data;
            announce(data);
          } catch (error) {
            if (!ctx.isCurrent() || requestId !== seq) return;
            if (error instanceof ApiError && error.status === 409) {
              vm.conflict = errorMessage(error, 'El índice no existe o está obsoleto.');
              announcer.textContent = 'No se pudo consultar: índice ausente u obsoleto.';
            } else {
              vm.error = errorMessage(error, 'No se pudo completar la consulta.');
              announcer.textContent = 'La consulta falló.';
            }
          } finally {
            if (ctx.isCurrent() && requestId === seq) {
              setSubmitting(false);
              renderResults();
            }
          }
        }

        function resetForm() {
          vm.campo = 'id';
          vm.clave = '';
          vm.desde = '';
          vm.hasta = '';
          vm.limite = 50;
          vm.lastQuery = null;
          vm.response = null;
          vm.error = null;
          vm.conflict = null;
          applyForm();
          renderResults();
          announcer.textContent = 'Consulta limpiada.';
          const claveEl = form.querySelector('#q-clave');
          if (claveEl) claveEl.focus();
        }

        ctx.listen(form, 'submit', (event) => {
          event.preventDefault();
          setFormError('');
          const parsed = readQueryFromForm();
          if (parsed.error) {
            setFormError(parsed.error, parsed.fieldId);
            return;
          }
          runQuery(parsed.query, { fromForm: true });
        });

        ctx.listen(selectCampo, 'change', () => {
          const previous = renderedCampo;
          snapshotCurrentField();
          const next = FIELDS.includes(selectCampo.value) ? selectCampo.value : 'id';
          if (next !== previous) {
            vm.campo = next;
            if (next !== 'fecha' && !isClaveCompatible(next, vm.clave, catalogs)) vm.clave = '';
          }
          renderValueField();
          setFormError('');
        });

        ctx.listen(resetBtn, 'click', resetForm);

        ctx.delegate('[data-chip]', (event, chip) => {
          const target = chip.getAttribute('data-chip');
          if (!FIELDS.includes(target)) return;
          const previous = renderedCampo;
          snapshotCurrentField();
          vm.campo = target;
          if (target === 'id' && previous !== 'id') {
            vm.clave = '';
          } else if (target === 'estacion' && previous !== 'estacion' && catalogs.estaciones.length) {
            vm.clave = String(catalogs.estaciones[0].codigo);
          } else if (target === 'parametro' && previous !== 'parametro') {
            const parametros = safeArray(esquema && esquema.parametros);
            if (parametros.length) {
              const preferred = parametros.find((p) => Number(p.codigo) === 1) || parametros[0];
              vm.clave = String(preferred.codigo);
            }
          } else if (target === 'cuenca' && previous !== 'cuenca') {
            const cuencas = safeArray(esquema && esquema.cuencas);
            if (cuencas.length) vm.clave = String(cuencas[0].codigo);
          }
          applyForm();
          const focusTarget = target === 'fecha' ? form.querySelector('#q-desde') : form.querySelector('#q-clave');
          if (focusTarget) focusTarget.focus();
        });

        ctx.delegate('[data-action="run-index"]', async () => {
          if (tracker.snapshot().active) {
            toast('Ya hay una operación en ejecución. Espera a que termine.', 'info');
            return;
          }
          await launchOperation('index', {});
        });

        ctx.delegate('[data-action="retry-last-query"]', () => {
          if (vm.lastQuery) runQuery(vm.lastQuery);
        });

        renderResults();

        ctx.setReload(async () => {
          if (vm.lastQuery) await runQuery(vm.lastQuery);
        });

        if (autoQuery) {
          const parsed = readQueryFromForm();
          if (parsed.query) runQuery(parsed.query, { fromForm: true });
          else if (parsed.error) setFormError(parsed.error, parsed.fieldId);
        }
      })();
    }
  };

  /* ------------------------------------------------------------------------
   * 3. Puntos de muestreo
   * ---------------------------------------------------------------------- */
  function puntosSkeletonHtml() {
    return `<div class="panel panel-tight" aria-hidden="true">${ui.skeletonLines([40])}</div>
      <div class="station-grid mt-12" aria-hidden="true">${Array.from({ length: 4 })
        .map(() => '<div class="skeleton sk-card"></div>')
        .join('')}</div>`;
  }

  function buildCuencas(esquema, estaciones) {
    const map = new Map();
    safeArray(esquema && esquema.cuencas).forEach((cuenca) => {
      if (cuenca && cuenca.codigo !== undefined && cuenca.codigo !== null) {
        map.set(String(cuenca.codigo), { codigo: cuenca.codigo, nombre: cuenca.nombre || `Cuenca ${cuenca.codigo}` });
      }
    });
    estaciones.forEach((estacion) => {
      const key = String(estacion.cuenca);
      if (estacion.cuenca !== undefined && estacion.cuenca !== null && !map.has(key)) {
        map.set(key, { codigo: estacion.cuenca, nombre: estacion.cuencaNombre || `Cuenca ${estacion.cuenca}` });
      }
    });
    return Array.from(map.values()).sort((a, b) => Number(a.codigo) - Number(b.codigo));
  }

  views.puntos = {
    mount(root, ctx) {
      let filterCuenca = state.puntosFilter || 'all';
      let estaciones = [];
      let cuencas = [];

      root.innerHTML = `<div class="view">
        ${ui.viewHeadHtml({
          eyebrow: 'Red de monitoreo',
          title: 'Puntos de muestreo',
          sub: 'Estaciones registradas en el repositorio a lo largo del valle del Rímac, con su ubicación, cuenca y volumen de registros.'
        })}
        <div class="op-banner-slot" id="puntos-banner"></div>
        <div id="puntos-content">${puntosSkeletonHtml()}</div>
      </div>`;
      const content = root.querySelector('#puntos-content');
      const banner = ui.createOpBanner(root.querySelector('#puntos-banner'));
      banner.update(tracker.snapshot());
      ctx.onTracker((stateObj) => banner.update(stateObj));

      function stationCardHtml(estacion) {
        const e = estacion && typeof estacion === 'object' ? estacion : {};
        const codigo = e.codigo === null || e.codigo === undefined ? '' : String(e.codigo);
        const safeCode = codigo.replace(/[^a-zA-Z0-9_-]/g, '') || 'estacion';
        const nombre = e.nombre || `Estación ${codigo || 'sin código'}`;
        const cuenca = cuencas.find((item) => String(item.codigo) === String(e.cuenca));
        const cuencaNombre = e.cuencaNombre || (cuenca ? cuenca.nombre : '—');
        const altitud = toFiniteNumber(e.altitud);
        const latitud = toFiniteNumber(e.latitud);
        const longitud = toFiniteNumber(e.longitud);
        const hasRegistros = e.registros !== null && e.registros !== undefined;
        const href = `#/mediciones?campo=estacion&clave=${encodeURIComponent(codigo)}`;
        return `<article class="station-card" aria-labelledby="st-${escapeHtml(safeCode)}">
          <div>
            <div class="station-idrow">
              <span class="station-code">${escapeHtml(codigo || '—')}</span>
              <span class="badge badge-water">${escapeHtml(cuencaNombre)}</span>
            </div>
            <h3 class="station-name" id="st-${escapeHtml(safeCode)}">${escapeHtml(nombre)}</h3>
            <p class="station-district">${icon('pin')}<span>${escapeHtml(e.distrito || 'Distrito no registrado')}</span></p>
          </div>
          <p class="station-desc">${escapeHtml(e.descripcion || 'Sin descripción registrada para esta estación.')}</p>
          <dl class="station-stats">
            <div><dt>Altitud</dt><dd>${altitud !== null ? `${formatNumber(altitud)} msnm` : '—'}</dd></div>
            <div><dt>Registros</dt><dd>${hasRegistros ? formatNumber(e.registros) : '<span class="muted" title="Disponible cuando existe el índice de estación">No disponible</span>'}</dd></div>
            <div><dt>Latitud</dt><dd class="mono">${latitud !== null ? formatDecimal(latitud, 4) : '—'}</dd></div>
            <div><dt>Longitud</dt><dd class="mono">${longitud !== null ? formatDecimal(longitud, 4) : '—'}</dd></div>
          </dl>
          <div class="station-foot">
            <a class="btn btn-soft btn-sm" href="${escapeHtml(href)}" aria-label="Ver mediciones de ${escapeHtml(nombre)}">${icon('pulse')}<span>Ver mediciones</span>${icon('arrow-right')}</a>
          </div>
        </article>`;
      }

      function filteredStations() {
        if (filterCuenca === 'all') return estaciones;
        return estaciones.filter((e) => String(e.cuenca) === String(filterCuenca));
      }

      function updateGrid() {
        const grid = content.querySelector('#puntos-grid');
        if (!grid) return;
        const list = filteredStations();
        const summary = content.querySelector('#puntos-count');
        if (summary) {
          summary.textContent = filterCuenca === 'all' ? `${formatNumber(list.length)} puntos de muestreo` : `${formatNumber(list.length)} de ${formatNumber(estaciones.length)} puntos`;
        }
        if (!list.length) {
          grid.innerHTML = ui.emptyStateHtml({
            iconName: 'pin',
            title: 'No hay puntos en esta cuenca',
            text: 'Selecciona otra cuenca o muestra todos los puntos de muestreo registrados.',
            actions: [ui.btnHtml({ label: 'Ver todos', variant: 'btn-ghost', iconName: 'filter', attrs: 'data-cuenca-filter="all"' })]
          });
          return;
        }
        grid.innerHTML = list.map(stationCardHtml).join('');
      }

      function syncChips() {
        root.querySelectorAll('[data-cuenca-filter]').forEach((chip) => {
          const active = chip.getAttribute('data-cuenca-filter') === filterCuenca;
          chip.classList.toggle('is-active', active);
          chip.setAttribute('aria-pressed', String(active));
        });
      }

      function paint() {
        if (!estaciones.length) {
          const repo = store.estado && store.estado.repositorio ? store.estado.repositorio : null;
          const missingRepo = Boolean(repo && repo.existe === false);
          content.innerHTML = `<div class="panel">${ui.emptyStateHtml({
            iconName: 'pin',
            title: missingRepo ? 'Aún no hay datos para mostrar' : 'Sin estaciones registradas',
            text: missingRepo
              ? 'El repositorio no existe todavía. Genera datos en Procesamiento para registrar los puntos de muestreo del valle del Rímac.'
              : 'No se encontraron registros de tipo ESTACION en el repositorio. Si acabas de generar los datos, ejecuta INDEX y vuelve a actualizar.',
            actions: missingRepo
              ? [
                  ui.btnHtml({ label: 'Generar datos', variant: 'btn-primary', iconName: 'sparkles', href: '#/procesamiento?accion=generar' }),
                  ui.btnHtml({ label: 'Revisar configuración', variant: 'btn-ghost', iconName: 'settings', href: '#/configuracion' })
                ]
              : [ui.btnHtml({ label: 'Actualizar', variant: 'btn-ghost', iconName: 'refresh', attrs: 'data-action="retry-puntos"' })]
          })}</div>`;
          return;
        }
        const chips = [{ key: 'all', label: 'Todas', count: estaciones.length }].concat(
          cuencas.map((cuenca) => ({
            key: String(cuenca.codigo),
            label: cuenca.nombre,
            count: estaciones.filter((e) => String(e.cuenca) === String(cuenca.codigo)).length
          }))
        );
        content.innerHTML = `
          <div class="panel panel-tight">
            <div class="filter-bar" role="group" aria-label="Filtrar puntos de muestreo por cuenca">
              <span class="filter-label">${icon('filter')} Cuenca</span>
              ${chips
                .map(
                  (chip) =>
                    `<button type="button" class="chip${chip.key === filterCuenca ? ' is-active' : ''}" data-cuenca-filter="${escapeHtml(chip.key)}" aria-pressed="${chip.key === filterCuenca}">${escapeHtml(chip.label)} <span class="chip-count">${formatNumber(chip.count)}</span></button>`
                )
                .join('')}
              <span class="filter-summary" id="puntos-count"></span>
            </div>
          </div>
          <div class="station-grid mt-16" id="puntos-grid"></div>
        `;
        updateGrid();
      }

      async function load(showSkeleton) {
        if (showSkeleton) content.innerHTML = puntosSkeletonHtml();
        try {
          const [estRes, esqRes] = await Promise.allSettled([getEstaciones(true), getEsquema()]);
          if (!ctx.isCurrent()) return;
          if (estRes.status === 'rejected') throw estRes.reason;
          const data = estRes.value && typeof estRes.value === 'object' ? estRes.value : {};
          estaciones = Array.isArray(data.estaciones) ? data.estaciones : [];
          const esquema = esqRes.status === 'fulfilled' && esqRes.value ? esqRes.value : null;
          cuencas = buildCuencas(esquema, estaciones);
          if (filterCuenca !== 'all' && !cuencas.some((cuenca) => String(cuenca.codigo) === String(filterCuenca))) {
            filterCuenca = 'all';
            state.puntosFilter = 'all';
          }
          paint();
        } catch (error) {
          if (!ctx.isCurrent()) return;
          content.innerHTML = `<div class="panel">${ui.errorStateHtml('No se pudieron cargar los puntos de muestreo', errorMessage(error, 'Error al consultar /api/estaciones.'), [
            ui.btnHtml({ label: 'Reintentar', variant: 'btn-ghost', iconName: 'refresh', attrs: 'data-action="retry-puntos"' })
          ])}</div>`;
        }
      }

      ctx.delegate('[data-cuenca-filter]', (event, chip) => {
        filterCuenca = chip.getAttribute('data-cuenca-filter') || 'all';
        state.puntosFilter = filterCuenca;
        syncChips();
        updateGrid();
      });
      ctx.delegate('[data-action="retry-puntos"]', () => load(true));
      ctx.setReload(() => load(false));
      load(true);
    }
  };

  /* ------------------------------------------------------------------------
   * 4. Archivos
   * ---------------------------------------------------------------------- */
  function archivosSkeletonHtml() {
    return `<div class="stat-strip" aria-hidden="true">${Array.from({ length: 4 })
      .map(() => '<div class="skeleton" style="height: 84px; border-radius: var(--radius-md);"></div>')
      .join('')}</div>
      <div class="sk-panel" aria-hidden="true">${ui.skeletonLines([30, 96, 86, 92, 78])}</div>
      <div class="sk-panel" aria-hidden="true">${ui.skeletonLines([30, 100, 100, 100, 100])}</div>`;
  }

  function inspectContentHtml(data, file) {
    const records = Array.isArray(data && data.registros) ? data.registros : [];
    const leidos = data && data.leidos !== null && data.leidos !== undefined ? data.leidos : records.length;
    const info = data && data.archivo && typeof data.archivo === 'object' ? data.archivo : file;
    const activos = toFiniteNumber(info.activos);
    const total = toFiniteNumber(info.total);
    const summaryParts = [`Mostrando los primeros <strong>${escapeHtml(formatNumber(leidos))}</strong> registros activos leídos de forma secuencial.`];
    if (activos !== null && total !== null) {
      summaryParts.push(`El archivo contiene ${escapeHtml(formatNumber(activos))} registros activos de ${escapeHtml(formatNumber(total))} totales.`);
    }
    const summary = `<p class="field-hint mb-12">${summaryParts.join(' ')}</p>`;
    if (!records.length) {
      return (
        summary +
        ui.emptyStateHtml({
          iconName: 'file',
          title: 'Sin registros activos',
          text: 'Este archivo no tiene registros activos para mostrar.',
          compact: true
        })
      );
    }
    return summary + ui.renderRecordsTable(records, { prefix: `m${file.num}`, caption: `Registros activos de ${file.nombre}` });
  }

  views.archivos = {
    mount(root, ctx) {
      let archivos = [];

      root.innerHTML = `<div class="view">
        ${ui.viewHeadHtml({
          eyebrow: 'Componentes LSDFMS',
          title: 'Archivos',
          sub: 'Cada componente Fnnn.dat es un archivo binario de acceso directo con cabecera, registros de longitud variable e índices asociados.'
        })}
        <div class="op-banner-slot" id="archivos-banner"></div>
        <div id="archivos-content" class="stack">${archivosSkeletonHtml()}</div>
      </div>`;
      const content = root.querySelector('#archivos-content');
      const banner = ui.createOpBanner(root.querySelector('#archivos-banner'));
      banner.update(tracker.snapshot());
      ctx.onTracker((stateObj) => banner.update(stateObj));

      function openInspect(file) {
        const modal = modalManager.open({
          title: `${file.nombre} · registros activos`,
          eyebrow: 'Inspección secuencial',
          icon: 'eye',
          size: 'xl',
          subtitle: `${formatBytes(file.tamano)} · generación ${formatNumber(file.generacion)} · ${formatNumber(file.activos)} activos de ${formatNumber(file.total)} registros`,
          content: ui.modalLoadingHtml('Leyendo los primeros registros activos del archivo…'),
          actions: [{ label: 'Cerrar', variant: 'ghost', value: null }]
        });
        let requestId = 0;
        modal.body.addEventListener('click', (event) => {
          const retry = event.target.closest('[data-action="retry-inspect"]');
          if (retry) fetchRecords();
        });
        async function fetchRecords() {
          const current = ++requestId;
          modal.setContent(ui.modalLoadingHtml('Leyendo los primeros registros activos del archivo…'));
          try {
            const data = await api(`archivos/${encodeURIComponent(String(file.num))}/registros?limite=20`);
            if (!modal.isOpen() || current !== requestId) return;
            modal.setContent(inspectContentHtml(data || {}, file));
          } catch (error) {
            if (!modal.isOpen() || current !== requestId) return;
            modal.setContent(
              ui.errorStateHtml('No se pudieron leer los registros', errorMessage(error, 'Error al consultar los registros del archivo.'), [
                ui.btnHtml({ label: 'Reintentar', variant: 'btn-ghost', iconName: 'refresh', attrs: 'data-action="retry-inspect"' })
              ])
            );
          }
        }
        fetchRecords();
      }

      function paint(data) {
        const files = Array.isArray(data.archivos) ? data.archivos : [];
        archivos = files;
        const strip = `<div class="stat-strip">
          <div class="stat-tile"><p class="stat-label">Archivos</p><p class="stat-value">${escapeHtml(formatNumber(files.length))}</p><p class="stat-sub">Componentes Fnnn.dat</p></div>
          <div class="stat-tile"><p class="stat-label">Tamaño total</p><p class="stat-value">${escapeHtml(formatBytes(data.totalTamano))}</p><p class="stat-sub">Suma de los archivos de datos</p></div>
          <div class="stat-tile"><p class="stat-label">Registros totales</p><p class="stat-value">${escapeHtml(formatNumber(data.totalRegistros))}</p><p class="stat-sub">Incluye eliminados lógicos</p></div>
          <div class="stat-tile"><p class="stat-label">Registros activos</p><p class="stat-value">${escapeHtml(formatNumber(data.totalActivos))}</p><p class="stat-sub">Disponibles para consulta</p></div>
        </div>`;

        if (!files.length) {
          const repo = store.estado && store.estado.repositorio ? store.estado.repositorio : null;
          const missingRepo = Boolean(repo && repo.existe === false);
          content.innerHTML = `${strip}<div class="panel">${ui.emptyStateHtml({
            iconName: 'folder',
            title: missingRepo ? 'El repositorio todavía no tiene archivos' : 'Sin archivos en el repositorio',
            text: missingRepo
              ? 'El repositorio de datos no existe. Genera datos en Procesamiento para crear los componentes Fnnn.dat.'
              : 'No hay componentes F001…Fnnn registrados. Genera datos o ejecuta la recuperación del repositorio desde Procesamiento.',
            actions: missingRepo
              ? [
                  ui.btnHtml({ label: 'Generar datos', variant: 'btn-primary', iconName: 'sparkles', href: '#/procesamiento?accion=generar' }),
                  ui.btnHtml({ label: 'Revisar configuración', variant: 'btn-ghost', iconName: 'settings', href: '#/configuracion' })
                ]
              : [ui.btnHtml({ label: 'Ir a Procesamiento', variant: 'btn-primary', iconName: 'sliders', href: '#/procesamiento' })]
          })}</div>`;
          return;
        }

        const maxTotal = Math.max(1, ...files.map((file) => Math.max(0, Number(file.total) || 0)));
        const ariaParts = files.map((file) => {
          const nombre = file.nombre || `F${String(file.num).padStart(3, '0')}.dat`;
          return `${nombre}: ${formatNumber(file.activos)} activos de ${formatNumber(file.total)}`;
        });
        const chartRows = files
          .map((file) => {
            const nombre = file.nombre || `F${String(file.num).padStart(3, '0')}.dat`;
            const total = Math.max(0, Number(file.total) || 0);
            const activos = Math.max(0, Number(file.activos) || 0);
            const eliminados = Math.max(0, Number(file.eliminados) || 0);
            const activePct = total > 0 ? Math.min(100, (activos / maxTotal) * 100) : 0;
            const deletedPct = total > 0 ? Math.min(100 - activePct, (eliminados / maxTotal) * 100) : 0;
            return `<div class="chart-row">
              <span class="chart-label">${escapeHtml(nombre)}</span>
              <div class="chart-track" aria-hidden="true">
                ${activos > 0 && activePct > 0 ? `<div class="chart-bar-active" style="width: ${activePct.toFixed(2)}%"></div>` : ''}
                ${eliminados > 0 && deletedPct > 0 ? `<div class="chart-bar-deleted" style="width: ${deletedPct.toFixed(2)}%"></div>` : ''}
              </div>
              <span class="chart-value">${escapeHtml(formatNumber(activos))} activos${eliminados > 0 ? ` · ${escapeHtml(formatNumber(eliminados))} elim.` : ''}</span>
            </div>`;
          })
          .join('');

        const hasAnyRecords = files.some((file) => (Number(file.total) || 0) > 0);
        const chartHtml = `<section class="panel" aria-labelledby="arch-chart-title">
          ${ui.panelHeadHtml({
            eyebrow: 'Visualización',
            title: 'Registros por archivo',
            titleId: 'arch-chart-title',
            sub: 'Composición real de cada componente: registros activos y eliminados lógicos pendientes de PACK.',
            actions: `<div class="chart-legend"><span class="legend-item"><span class="legend-swatch is-active"></span>Activos</span><span class="legend-item"><span class="legend-swatch is-deleted"></span>Eliminados lógicos</span></div>`
          })}
          ${
            hasAnyRecords
              ? `<div class="chart-list" role="img" aria-label="${escapeHtml(`Registros por archivo. ${ariaParts.join('; ')}.`)}">${chartRows}</div>`
              : `<p class="field-hint">Los archivos no contienen registros todavía; no hay datos para graficar.</p>`
          }
        </section>`;

        const tableRows = files
          .map((file) => {
            const nombre = file.nombre || `F${String(file.num).padStart(3, '0')}.dat`;
            const idRange =
              file.idMin !== null && file.idMin !== undefined && file.idMax !== null && file.idMax !== undefined
                ? `<span class="mono">${escapeHtml(formatNumber(file.idMin))}</span><span class="cell-sub">al <span class="mono">${escapeHtml(formatNumber(file.idMax))}</span></span>`
                : '<span class="muted">—</span>';
            return `<tr>
              <td><span class="mono strong">${escapeHtml(nombre)}</span><span class="cell-sub">Componente F${escapeHtml(String(file.num).padStart(3, '0'))}</span></td>
              <td class="num cell-nowrap">${escapeHtml(formatBytes(file.tamano))}</td>
              <td class="num">${escapeHtml(formatNumber(file.total))}</td>
              <td class="num">${escapeHtml(formatNumber(file.activos))}</td>
              <td class="num">${escapeHtml(formatNumber(file.eliminados))}</td>
              <td class="num cell-nowrap">${escapeHtml(formatBytes(file.bytesEliminados))}</td>
              <td>${idRange}</td>
              <td class="num">${escapeHtml(formatNumber(file.generacion))}</td>
              <td><button type="button" class="btn btn-soft btn-sm" data-inspect="${escapeHtml(String(file.num))}" aria-label="Inspeccionar registros de ${escapeHtml(nombre)}">${icon('eye')}<span>Inspeccionar</span></button></td>
            </tr>`;
          })
          .join('');

        const tableHtml = `<section class="panel" aria-labelledby="arch-table-title">
          ${ui.panelHeadHtml({
            eyebrow: 'Metadatos',
            title: 'Componentes del repositorio',
            titleId: 'arch-table-title',
            sub: 'Cabeceras, tamaños, rangos de ID y generación de cada archivo Fnnn.dat.'
          })}
          <div class="table-wrap" tabindex="0" role="region" aria-label="Componentes del repositorio">
            <table class="data-table">
              <caption class="sr-only">Componentes del repositorio y sus metadatos</caption>
              <thead>
                <tr>
                  <th scope="col">Archivo</th>
                  <th scope="col" class="num">Tamaño</th>
                  <th scope="col" class="num">Total</th>
                  <th scope="col" class="num">Activos</th>
                  <th scope="col" class="num">Eliminados lógicos</th>
                  <th scope="col" class="num">Bytes eliminados</th>
                  <th scope="col">Rango de IDs</th>
                  <th scope="col" class="num">Generación</th>
                  <th scope="col">Acción</th>
                </tr>
              </thead>
              <tbody>${tableRows}</tbody>
            </table>
          </div>
        </section>`;

        content.innerHTML = `${strip}${chartHtml}${tableHtml}`;
      }

      async function load(showSkeleton) {
        if (showSkeleton) content.innerHTML = archivosSkeletonHtml();
        try {
          const data = await api('archivos');
          if (!ctx.isCurrent()) return;
          paint(data && typeof data === 'object' ? data : {});
        } catch (error) {
          if (!ctx.isCurrent()) return;
          content.innerHTML = `<div class="panel">${ui.errorStateHtml('No se pudieron cargar los archivos', errorMessage(error, 'Error al consultar /api/archivos.'), [
            ui.btnHtml({ label: 'Reintentar', variant: 'btn-ghost', iconName: 'refresh', attrs: 'data-action="retry-archivos"' })
          ])}</div>`;
        }
      }

      ctx.delegate('[data-inspect]', (event, button) => {
        const num = button.getAttribute('data-inspect');
        const file = archivos.find((item) => String(item.num) === String(num));
        if (file) openInspect(file);
      });
      ctx.delegate('[data-action="retry-archivos"]', () => load(true));
      ctx.setReload(() => load(false));
      load(true);
    }
  };

  /* ------------------------------------------------------------------------
   * 5. Índices
   * ---------------------------------------------------------------------- */
  function indicesSkeletonHtml() {
    return `<div class="sk-panel" aria-hidden="true">${ui.skeletonLines([34, 86, 64])}</div>
      <div class="index-cards mt-16" aria-hidden="true">${Array.from({ length: 4 })
        .map(() => '<div class="skeleton sk-card"></div>')
        .join('')}</div>`;
  }

  views.indices = {
    mount(root, ctx) {
      let config = null;

      root.innerHTML = `<div class="view">
        ${ui.viewHeadHtml({
          eyebrow: 'Estructura de acceso directo',
          title: 'Índices',
          sub: 'Los cinco índices configurados sobre los campos del repositorio: estado, particiones, entradas y tamaño en disco.'
        })}
        <div class="op-banner-slot" id="idx-banner"></div>
        <div id="idx-content" class="stack">${indicesSkeletonHtml()}</div>
      </div>`;
      const content = root.querySelector('#idx-content');
      const banner = ui.createOpBanner(root.querySelector('#idx-banner'));
      banner.update(tracker.snapshot());
      ctx.onTracker((stateObj) => {
        banner.update(stateObj);
        syncControls();
      });

      let defaultNote = '';

      function syncControls() {
        const idxForm = content.querySelector('#idx-form');
        if (!idxForm) return;
        const active = tracker.snapshot().active;
        idxForm.querySelectorAll('input, button').forEach((el) => {
          el.disabled = active;
        });
        const note = content.querySelector('#idx-note');
        if (note) note.textContent = active ? 'Hay una operación en ejecución; los controles se habilitan al finalizar.' : defaultNote;
      }

      function indexCardHtml(entry, generation) {
        const field = String(entry.campo || '');
        const info = FIELD_INFO[field] || { label: field, title: `Índice por ${field}`, description: '' };
        const safeField = field.replace(/[^a-zA-Z0-9_-]/g, '');
        const stateMeta = A.indexStateMeta(entry);
        const built = entry.construido !== false;
        const cardClass = stateMeta.key === 'ready' ? '' : stateMeta.key === 'stale' ? ' is-stale' : ' is-missing';
        const purpose = entry.proposito || info.description || 'Sin propósito registrado.';
        const stats = [
          ['Particiones', built ? formatNumber(entry.particiones) : '—'],
          ['Entradas', built ? formatNumber(entry.entradas) : '—'],
          ['Tamaño', built ? formatBytes(entry.tamano) : '—'],
          ['Generación', built && entry.generacion !== null && entry.generacion !== undefined ? formatNumber(entry.generacion) : '—']
        ];
        let note = '';
        if (stateMeta.key === 'stale') {
          note =
            entry.generacion !== null && entry.generacion !== undefined
              ? `El índice se construyó con la generación ${formatNumber(entry.generacion)} y los datos están en la generación ${formatNumber(generation)}. Reconstruye con INDEX para volver a consultar este campo.`
              : 'El índice no corresponde a la generación de datos actual. Reconstruye con INDEX para volver a consultar este campo.';
        } else if (stateMeta.key === 'missing') {
          note = 'No hay particiones de este índice en disco. Ejecuta INDEX para construirlo.';
        }
        return `<article class="index-card${cardClass}" aria-labelledby="idx-${escapeHtml(safeField)}-title">
          <div class="index-card-head">
            <div>
              <span class="index-field">${escapeHtml(field)}</span>
              <h3 class="index-card-title" id="idx-${escapeHtml(safeField)}-title">${escapeHtml(info.title)}</h3>
            </div>
            ${ui.indexBadgeHtml(entry)}
          </div>
          <p class="index-card-purpose">${escapeHtml(purpose)}</p>
          <dl class="index-card-stats">${stats
            .map((pair) => `<div><dt class="index-stat-label">${escapeHtml(pair[0])}</dt><dd class="index-stat-value">${escapeHtml(pair[1])}</dd></div>`)
            .join('')}</dl>
          ${note ? `<p class="index-card-note">${escapeHtml(note)}</p>` : ''}
          <div class="index-card-foot">
            <span class="mono">${escapeHtml(entry.archivo || `indice_${field}_pNN.idx`)}</span>
            <span>${escapeHtml(entry.tipo || 'Índice en disco')}</span>
          </div>
        </article>`;
      }

      function paint(data) {
        const indices = safeArray(data.indices);
        const byField = {};
        indices.forEach((entry) => {
          if (entry && entry.campo) byField[String(entry.campo)] = entry;
        });
        const entries = FIELDS.map((field) => {
          const entry = byField[field];
          return entry ? Object.assign({ campo: field }, entry) : { campo: field, construido: false, actualizado: false };
        });
        const ready = entries.filter((entry) => entry.construido !== false && entry.actualizado === true).length;
        const pending = FIELDS.length - ready;
        const generation = data.generacionDatos;
        const incomplete = data.completos === false || pending > 0;

        let warning = '';
        if (incomplete) {
          warning = ui.alertHtml({
            tone: 'warning',
            role: 'status',
            title: pending > 0 ? `${pending} de 5 índices requieren reconstrucción` : 'El conjunto de índices está incompleto',
            text:
              pending > 0
                ? `Los índices obsoletos o no construidos hacen que las consultas sobre esos campos respondan con error (HTTP 409). Generación de datos actual: ${formatValueOrDash(generation)}. Ejecuta INDEX para regenerarlos.`
                : `El servidor reporta que el conjunto de índices no está completo (generación de datos ${formatValueOrDash(generation)}). Ejecuta INDEX para regenerarlos.`
          });
        }

        defaultNote =
          `Déjalo vacío para usar los hilos por defecto del servidor` +
          (config && toFiniteNumber(config.hilosPorDefecto) !== null
            ? ` (${formatNumber(config.hilosPorDefecto)} hilos; disponibles: ${formatNumber(config.hilosDisponibles)}).`
            : '.');
        const hilosPlaceholder = config && toFiniteNumber(config.hilosPorDefecto) !== null ? `Por defecto: ${config.hilosPorDefecto}` : 'Según configuración';

        content.innerHTML = `${warning}
          <div class="index-cards">${entries.map((entry) => indexCardHtml(entry, generation)).join('')}</div>
          <section class="panel index-launch" aria-labelledby="idx-launch-title">
            ${ui.panelHeadHtml({
              eyebrow: 'Mantenimiento',
              title: 'Reconstruir índices (INDEX)',
              titleId: 'idx-launch-title',
              sub: 'INDEX recorre los archivos activos y regenera las particiones de los cinco índices usando hilos en paralelo. No modifica los datos.',
              actions: `<span class="badge badge-success">${icon('shield')}No destructivo</span>`
            })}
            <form id="idx-form" class="index-launch-form" novalidate>
              <div class="field">
                <label for="idx-hilos">Hilos <span class="field-optional">(opcional)</span></label>
                <input class="input" id="idx-hilos" name="hilos" type="number" min="1" step="1" inputmode="numeric" placeholder="${escapeHtml(hilosPlaceholder)}">
              </div>
              <button type="submit" class="btn btn-primary">${icon('layers')}<span>Reconstruir índices (INDEX)</span></button>
            </form>
            <p class="form-error" id="idx-error" role="alert" hidden></p>
            <p class="field-hint" id="idx-note">${escapeHtml(defaultNote)}</p>
          </section>
          <div class="info-note">
            ${icon('database')}
            <div>
              <p class="info-note-title">Búsqueda binaria O(log n) sobre archivos en disco</p>
              <p>Cada índice se reparte en particiones <code>indice_&lt;campo&gt;_pNN.idx</code> con entradas ordenadas <code>(clave, ubicación)</code>. Las consultas localizan los registros con búsqueda binaria sobre esas entradas y leen el dato directamente en <code>Fnnn.dat</code> (acceso directo), sin cargar todo el índice ni el archivo en memoria. Generación de datos actual: <strong>${escapeHtml(formatValueOrDash(generation))}</strong>.</p>
            </div>
          </div>`;
        syncControls();
      }

      function formatValueOrDash(value) {
        return value === null || value === undefined || value === '' ? '—' : formatNumber(value);
      }

      async function load(showSkeleton) {
        if (showSkeleton) content.innerHTML = indicesSkeletonHtml();
        const [idxRes, cfgRes] = await Promise.allSettled([api('indices'), getConfig()]);
        if (!ctx.isCurrent()) return;
        config = cfgRes.status === 'fulfilled' ? cfgRes.value : null;
        if (idxRes.status === 'rejected') {
          content.innerHTML = `<div class="panel">${ui.errorStateHtml('No se pudieron cargar los índices', errorMessage(idxRes.reason, 'Error al consultar /api/indices.'), [
            ui.btnHtml({ label: 'Reintentar', variant: 'btn-ghost', iconName: 'refresh', attrs: 'data-action="retry-indices"' })
          ])}</div>`;
          return;
        }
        paint(idxRes.value && typeof idxRes.value === 'object' ? idxRes.value : {});
      }

      ctx.delegate('#idx-form', (event, idxForm) => {
        event.preventDefault();
        const errorEl = idxForm.parentElement.querySelector('#idx-error');
        const hilosInput = idxForm.querySelector('#idx-hilos');
        hilosInput.removeAttribute('aria-invalid');
        if (errorEl) {
          errorEl.hidden = true;
          errorEl.innerHTML = '';
        }
        const raw = hilosInput.value.trim();
        const params = {};
        if (raw) {
          const hilos = parseInteger(raw);
          if (hilos === null || hilos < 1) {
            if (errorEl) {
              errorEl.innerHTML = `${icon('alert-triangle')}<span>Los hilos deben ser un número entero mayor o igual a 1.</span>`;
              errorEl.hidden = false;
            }
            hilosInput.setAttribute('aria-invalid', 'true');
            hilosInput.focus();
            return;
          }
          params.hilos = hilos;
        }
        if (tracker.snapshot().active) {
          toast('Ya hay una operación en ejecución. Espera a que termine.', 'info');
          return;
        }
        launchOperation('index', params);
      }, 'submit');

      ctx.delegate('[data-action="retry-indices"]', () => load(false));
      ctx.setReload(() => load(false));
      load(true);
    }
  };

  /* ------------------------------------------------------------------------
   * 6. Procesamiento
   * ---------------------------------------------------------------------- */
  const PURGA_HINTS = {
    parametro: 'Marca los registros del parámetro seleccionado.',
    estacion: 'Marca los registros de la estación seleccionada.',
    nivel: 'Marca los registros cuyo nivel de alerta sea el seleccionado.',
    antes: 'Marca los registros con fecha anterior al inicio de la fecha indicada (UTC-5).'
  };

  const PURGA_CRITERIA_LABELS = {
    parametro: 'Parámetro',
    estacion: 'Estación',
    nivel: 'Nivel de alerta',
    antes: 'Fecha límite'
  };

  function purgaValueFieldHtml(criterio, catalogs) {
    const esquema = catalogs.esquema;
    const estaciones = catalogs.estaciones;
    const label = PURGA_CRITERIA_LABELS[criterio] || 'Valor';
    const hint = PURGA_HINTS[criterio] || '';
    if (criterio === 'antes') {
      return `<div class="field">
        <label for="purga-valor">${escapeHtml(label)}</label>
        <input class="input" type="date" id="purga-valor" name="valor">
        <p class="field-hint">${escapeHtml(hint)}</p>
      </div>`;
    }
    let items = null;
    if (criterio === 'parametro') {
      const parametros = safeArray(esquema && esquema.parametros);
      if (parametros.length) items = parametros.map((p) => ({ value: p.codigo, label: `${p.codigo} · ${p.nombre || 'Parámetro'}` }));
    } else if (criterio === 'estacion' && estaciones.length) {
      items = estaciones.map((e) => ({ value: e.codigo, label: `${e.codigo} · ${e.nombre || 'Estación'}` }));
    } else if (criterio === 'nivel') {
      const niveles = safeArray(esquema && esquema.niveles);
      if (niveles.length) items = niveles.map((n) => ({ value: n.codigo, label: `${n.codigo} · ${n.nombre || 'Nivel'}` }));
    }
    if (items) {
      return `<div class="field">
        <label for="purga-valor">${escapeHtml(label)}</label>
        <select class="input" id="purga-valor" name="valor">${queryOptionsHtml(items, '', 'Selecciona…')}</select>
        <p class="field-hint">${escapeHtml(hint)}</p>
      </div>`;
    }
    const placeholders = { parametro: 'Código de parámetro (ej. 1)', estacion: 'Código de estación (ej. 101)', nivel: 'Nivel (0–3)' };
    return `<div class="field">
      <label for="purga-valor">${escapeHtml(label)}</label>
      <input class="input" type="text" inputmode="numeric" autocomplete="off" id="purga-valor" name="valor" placeholder="${escapeHtml(placeholders[criterio] || 'Valor numérico')}">
      <p class="field-hint">${escapeHtml(hint)}</p>
    </div>`;
  }

  function purgaValueLabel(criterio, valor, catalogs) {
    if (criterio === 'parametro') {
      const found = safeArray(catalogs.esquema && catalogs.esquema.parametros).find((p) => Number(p.codigo) === Number(valor));
      return found && found.nombre ? `${found.nombre} (código ${valor})` : `Código ${valor}`;
    }
    if (criterio === 'estacion') {
      const found = catalogs.estaciones.find((e) => Number(e.codigo) === Number(valor));
      return found && found.nombre ? `${found.codigo} · ${found.nombre}` : `Código ${valor}`;
    }
    if (criterio === 'nivel') {
      const found = safeArray(catalogs.esquema && catalogs.esquema.niveles).find((n) => Number(n.codigo) === Number(valor));
      return found && found.nombre ? `${found.nombre} (código ${valor})` : `Código ${valor}`;
    }
    return `Anteriores a ${valor}`;
  }

  function purgeConfirmOptions(params, facts, catalogs) {
    return {
      title: 'Confirmar purga (eliminación lógica)',
      eyebrow: 'Operación destructiva',
      icon: 'trash',
      tone: 'danger',
      message: 'Purgar marca los registros que coinciden con el criterio como ELIMINADO (marca=1). No se borran físicamente del archivo hasta ejecutar PACK.',
      facts,
      points: [
        'Los registros coincidentes dejarán de aparecer en las consultas activas.',
        'Seguirán ocupando espacio en disco hasta ejecutar PACK.',
        'Los índices no cambian de generación; las consultas omitirán los registros marcados.',
        'La eliminación lógica no se puede revertir desde esta interfaz.'
      ],
      confirmLabel: 'Purgar registros',
      confirmIcon: 'trash'
    };
  }

  function generarConfirmOptions(params) {
    const repo = store.estado && store.estado.repositorio ? store.estado.repositorio : null;
    const facts = [
      { label: 'Archivos a generar', value: formatNumber(params.archivos) },
      { label: 'Tamaño por archivo', value: `${formatNumber(params.mb)} MB` },
      { label: 'Volumen solicitado', value: `≈ ${formatNumber(params.archivos * params.mb)} MB` },
      { label: 'Semilla', value: params.semilla !== undefined ? formatNumber(params.semilla) : 'No especificada' },
      { label: 'Hilos', value: params.hilos !== undefined ? formatNumber(params.hilos) : 'Por defecto del servidor' }
    ];
    if (repo && repo.existe) {
      facts.push({ label: 'Repositorio actual', value: `${formatNumber(repo.archivos)} archivos · ${formatNumber(repo.registrosActivos)} registros activos` });
    }
    return {
      title: 'Confirmar generación de datos',
      eyebrow: 'Operación destructiva',
      icon: 'sparkles',
      tone: 'danger',
      message: 'Generar crea un repositorio sintético nuevo desde cero y sustituye los datos existentes.',
      facts,
      points: [
        'Se reemplazarán por completo los datos actuales del repositorio por una nueva generación sintética.',
        'Los índices existentes quedarán obsoletos o serán eliminados; ejecuta INDEX después de generar.',
        'Si el repositorio tiene datos, se perderán y no podrás recuperarlos desde la interfaz.'
      ],
      confirmLabel: 'Generar y reemplazar',
      confirmIcon: 'sparkles'
    };
  }

  function benchmarkConfirmOptions(params) {
    return {
      title: 'Confirmar benchmark paralelo',
      eyebrow: 'Operación destructiva',
      icon: 'gauge',
      tone: 'danger',
      message: 'El benchmark ejecuta corridas reales de INDEX y PACK con distintos números de hilos para medir tiempos, speedup y eficiencia.',
      facts: [
        { label: 'Hilos a comparar', value: params.hilos.join(', ') },
        { label: 'Repeticiones', value: params.repeticiones !== undefined ? formatNumber(params.repeticiones) : 'Por defecto del servidor' }
      ],
      points: [
        'Se ejecutarán corridas reales de INDEX y PACK con cada cantidad de hilos.',
        'La operación consume CPU y E/S de forma intensiva y puede tardar varios minutos.',
        'Al finalizar se actualizan los resultados de benchmark y el historial.',
        'No lances otras operaciones hasta que el benchmark finalice.'
      ],
      confirmLabel: 'Ejecutar benchmark',
      confirmIcon: 'gauge'
    };
  }

  function procesamientoLauncherSkeletonHtml() {
    return `<div class="op-card" aria-hidden="true">${ui.skeletonLines([48, 94, 86, 38])}</div>
      <div class="op-card" aria-hidden="true">${ui.skeletonLines([44, 92, 80, 38])}</div>`;
  }

  views.procesamiento = {
    mount(root, ctx) {
      let catalogs = { esquema: null, estaciones: [] };
      let config = null;

      root.innerHTML = `<div class="view">
        ${ui.viewHeadHtml({
          eyebrow: 'Motor LSDFMS',
          title: 'Procesamiento',
          sub: 'Lanza operaciones reales sobre el repositorio, sigue su progreso y revisa los registros emitidos por el backend.'
        })}
        <section class="panel live-panel" aria-label="Estado de la operación">
          <div id="live-panel-host"></div>
        </section>
        <div id="op-lock" class="alert alert-info op-lock" role="status" hidden></div>
        <div class="op-grid" id="op-launcher">${procesamientoLauncherSkeletonHtml()}</div>
      </div>`;

      const live = ui.createLivePanel(root.querySelector('#live-panel-host'));

      function syncLock(stateObj) {
        const launcher = root.querySelector('#op-launcher');
        const lockBox = root.querySelector('#op-lock');
        if (!launcher) return;
        const active = Boolean(stateObj && stateObj.active);
        const meta = stateObj && stateObj.detalle ? opMeta(stateObj.detalle.tipo) : null;
        launcher.querySelectorAll('input, select, button').forEach((el) => {
          el.disabled = active;
        });
        launcher.querySelectorAll('.op-card').forEach((card) => {
          card.classList.toggle('is-locked', active);
        });
        if (lockBox) {
          lockBox.hidden = !active;
          if (active) {
            lockBox.innerHTML = `${icon('info')}<div class="alert-content"><p class="alert-title">Operación ${escapeHtml(meta ? meta.label : '')} en ejecución</p><p class="alert-text">Los controles de lanzamiento están bloqueados mientras la operación está activa. El panel superior muestra el progreso y los registros reales.</p></div>`;
          } else {
            lockBox.innerHTML = '';
          }
        }
      }

      function applyTracker(stateObj) {
        live.update(stateObj);
        syncLock(stateObj);
      }

      function cardsHtml() {
        const hilosPlaceholder = config && toFiniteNumber(config.hilosPorDefecto) !== null ? `Por defecto: ${config.hilosPorDefecto}` : 'Según configuración';
        const hilosHint = config && toFiniteNumber(config.hilosDisponibles) !== null ? `Hilos disponibles en el servidor: ${formatNumber(config.hilosDisponibles)}.` : '';
        const safeTag = `<span class="tag tag-safe">${icon('shield')}No destructivo</span>`;
        const dangerTag = `<span class="tag tag-danger">${icon('alert-triangle')}Requiere confirmación</span>`;
        const indexCard = `<article class="op-card" id="op-card-index" aria-labelledby="op-index-title">
          <div class="op-card-head">
            <span class="op-card-icon" aria-hidden="true">${icon('layers')}</span>
            <div class="op-card-heading">
              <h2 class="op-card-title" id="op-index-title"><code>INDEX</code> · Indexación paralela</h2>
              <p class="op-card-tagline">${safeTag}</p>
            </div>
          </div>
          <p class="op-card-desc">Construye los 5 índices en disco (id, estación, parámetro, fecha y cuenca) a partir de los registros activos, con particiones ordenadas para búsqueda binaria O(log n).</p>
          <form class="op-form" data-op-form="index" novalidate>
            <div class="form-row">
              <div class="field">
                <label for="index-hilos">Hilos <span class="field-optional">(opcional)</span></label>
                <input class="input" id="index-hilos" name="hilos" type="number" min="1" step="1" inputmode="numeric" placeholder="${escapeHtml(hilosPlaceholder)}">
              </div>
            </div>
            <p class="form-error" data-role="error" role="alert" hidden></p>
            <div class="op-card-actions"><button type="submit" class="btn btn-primary">${icon('layers')}<span>Ejecutar INDEX</span></button></div>
          </form>
        </article>`;

        const packCard = `<article class="op-card is-danger" id="op-card-pack" aria-labelledby="op-pack-title">
          <div class="op-card-head">
            <span class="op-card-icon" aria-hidden="true">${icon('package')}</span>
            <div class="op-card-heading">
              <h2 class="op-card-title" id="op-pack-title"><code>PACK</code> · Compactación</h2>
              <p class="op-card-tagline">${dangerTag}</p>
            </div>
          </div>
          <p class="op-card-desc">Elimina físicamente los registros marcados como eliminados lógicos, reescribe los archivos Fnnn.dat sin ellos y aumenta la generación de datos.</p>
          <form class="op-form" data-op-form="pack" novalidate>
            <div class="form-row">
              <div class="field">
                <label for="pack-hilos">Hilos <span class="field-optional">(opcional)</span></label>
                <input class="input" id="pack-hilos" name="hilos" type="number" min="1" step="1" inputmode="numeric" placeholder="${escapeHtml(hilosPlaceholder)}">
              </div>
            </div>
            <p class="form-error" data-role="error" role="alert" hidden></p>
            <div class="op-card-actions"><button type="submit" class="btn btn-outline-danger">${icon('package')}<span>Ejecutar PACK…</span></button></div>
          </form>
        </article>`;

        const verificarCard = `<article class="op-card" id="op-card-verificar" aria-labelledby="op-verificar-title">
          <div class="op-card-head">
            <span class="op-card-icon" aria-hidden="true">${icon('shield')}</span>
            <div class="op-card-heading">
              <h2 class="op-card-title" id="op-verificar-title">Verificar consistencia</h2>
              <p class="op-card-tagline">${safeTag}</p>
            </div>
          </div>
          <p class="op-card-desc">Comprueba catálogo, cabeceras, tamaños e índices: contrasta entradas de índice con registros activos mediante búsqueda binaria y reporta discrepancias.</p>
          <form class="op-form" data-op-form="verificar" novalidate>
            <div class="form-row">
              <div class="field">
                <label for="verificar-hilos">Hilos <span class="field-optional">(opcional)</span></label>
                <input class="input" id="verificar-hilos" name="hilos" type="number" min="1" step="1" inputmode="numeric" placeholder="${escapeHtml(hilosPlaceholder)}">
              </div>
              <div class="field">
                <label for="verificar-paso">Paso <span class="field-optional">(opcional)</span></label>
                <input class="input" id="verificar-paso" name="paso" type="number" min="1" step="1" inputmode="numeric" placeholder="Automático">
              </div>
            </div>
            <p class="form-error" data-role="error" role="alert" hidden></p>
            <div class="op-card-actions"><button type="submit" class="btn btn-primary">${icon('shield')}<span>Verificar</span></button></div>
          </form>
        </article>`;

        const recuperarCard = `<article class="op-card" id="op-card-recuperar" aria-labelledby="op-recuperar-title">
          <div class="op-card-head">
            <span class="op-card-icon" aria-hidden="true">${icon('refresh')}</span>
            <div class="op-card-heading">
              <h2 class="op-card-title" id="op-recuperar-title">Recuperar repositorio</h2>
              <p class="op-card-tagline">${safeTag}</p>
            </div>
          </div>
          <p class="op-card-desc">Completa una compactación PACK interrumpida usando el journal (o descarta temporales huérfanos si no hubo confirmación) y reconstruye los metadatos si es necesario.</p>
          <form class="op-form" data-op-form="recuperar" novalidate>
            <div class="form-row">
              <div class="field">
                <label for="recuperar-hilos">Hilos <span class="field-optional">(opcional)</span></label>
                <input class="input" id="recuperar-hilos" name="hilos" type="number" min="1" step="1" inputmode="numeric" placeholder="${escapeHtml(hilosPlaceholder)}">
              </div>
            </div>
            <p class="form-error" data-role="error" role="alert" hidden></p>
            <div class="op-card-actions"><button type="submit" class="btn btn-primary">${icon('refresh')}<span>Recuperar</span></button></div>
          </form>
        </article>`;

        const purgarCard = `<article class="op-card is-danger" id="op-card-purgar" aria-labelledby="op-purgar-title">
          <div class="op-card-head">
            <span class="op-card-icon" aria-hidden="true">${icon('trash')}</span>
            <div class="op-card-heading">
              <h2 class="op-card-title" id="op-purgar-title">Purgar · Eliminación lógica</h2>
              <p class="op-card-tagline">${dangerTag}</p>
            </div>
          </div>
          <p class="op-card-desc">Marca registros como ELIMINADO (marca=1) según el criterio elegido. Las consultas dejan de mostrarlos, pero siguen ocupando espacio en disco hasta ejecutar PACK.</p>
          <form class="op-form" data-op-form="purgar" novalidate>
            <div class="form-row">
              <div class="field">
                <label for="purga-criterio">Criterio</label>
                <select class="input" id="purga-criterio" name="criterio">
                  ${queryOptionsHtml(
                    [
                      { value: 'parametro', label: 'Por parámetro' },
                      { value: 'estacion', label: 'Por estación' },
                      { value: 'nivel', label: 'Por nivel de alerta' },
                      { value: 'antes', label: 'Anteriores a una fecha' }
                    ],
                    'parametro'
                  )}
                </select>
              </div>
              <div id="purga-value-host">${purgaValueFieldHtml('parametro', catalogs)}</div>
              <div class="field">
                <label for="purga-hilos">Hilos <span class="field-optional">(opcional)</span></label>
                <input class="input" id="purga-hilos" name="hilos" type="number" min="1" step="1" inputmode="numeric" placeholder="${escapeHtml(hilosPlaceholder)}">
              </div>
            </div>
            <p class="form-error" data-role="error" role="alert" hidden></p>
            <div class="op-card-actions"><button type="submit" class="btn btn-outline-danger">${icon('trash')}<span>Purgar registros…</span></button></div>
          </form>
        </article>`;

        const generarCard = `<article class="op-card is-danger" id="op-card-generar" aria-labelledby="op-generar-title">
          <div class="op-card-head">
            <span class="op-card-icon" aria-hidden="true">${icon('sparkles')}</span>
            <div class="op-card-heading">
              <h2 class="op-card-title" id="op-generar-title">Generar datos</h2>
              <p class="op-card-tagline">${dangerTag}</p>
            </div>
          </div>
          <p class="op-card-desc">Crea un repositorio sintético calibrado (estaciones, mediciones y alertas) desde cero. Reemplaza por completo los datos e índices existentes.</p>
          <form class="op-form" data-op-form="generar" novalidate>
            <div class="form-row">
              <div class="field">
                <label for="generar-archivos">Archivos</label>
                <input class="input" id="generar-archivos" name="archivos" type="number" min="1" step="1" inputmode="numeric" value="4">
              </div>
              <div class="field">
                <label for="generar-mb">MB por archivo</label>
                <input class="input" id="generar-mb" name="mb" type="number" min="1" step="1" inputmode="numeric" value="16">
              </div>
              <div class="field">
                <label for="generar-semilla">Semilla <span class="field-optional">(opcional)</span></label>
                <input class="input" id="generar-semilla" name="semilla" type="number" step="1" inputmode="numeric" placeholder="Opcional">
              </div>
              <div class="field">
                <label for="generar-hilos">Hilos <span class="field-optional">(opcional)</span></label>
                <input class="input" id="generar-hilos" name="hilos" type="number" min="1" step="1" inputmode="numeric" placeholder="${escapeHtml(hilosPlaceholder)}">
              </div>
            </div>
            <p class="total-hint" data-role="generar-total">Volumen solicitado: 64 MB (4 archivos × 16 MB)</p>
            <p class="form-error" data-role="error" role="alert" hidden></p>
            <div class="op-card-actions"><button type="submit" class="btn btn-outline-danger">${icon('sparkles')}<span>Generar datos…</span></button></div>
          </form>
        </article>`;

        const benchmarkCard = `<article class="op-card is-danger" id="op-card-benchmark" aria-labelledby="op-benchmark-title">
          <div class="op-card-head">
            <span class="op-card-icon" aria-hidden="true">${icon('gauge')}</span>
            <div class="op-card-heading">
              <h2 class="op-card-title" id="op-benchmark-title">Benchmark paralelo</h2>
              <p class="op-card-tagline">${dangerTag}</p>
            </div>
          </div>
          <p class="op-card-desc">Mide tiempos reales de INDEX y PACK con distintos números de hilos para calcular speedup y eficiencia. Consume CPU y E/S de forma intensiva.</p>
          <form class="op-form" data-op-form="benchmark" novalidate>
            <div class="form-row">
              <div class="field">
                <label for="bench-hilos">Hilos a comparar</label>
                <input class="input" id="bench-hilos" name="hilos" type="text" inputmode="numeric" autocomplete="off" value="1,2,4,8" placeholder="1,2,4,8">
                <p class="field-hint">Lista separada por comas.</p>
              </div>
              <div class="field">
                <label for="bench-reps">Repeticiones</label>
                <input class="input" id="bench-reps" name="repeticiones" type="number" min="1" step="1" inputmode="numeric" value="1">
              </div>
            </div>
            <p class="form-error" data-role="error" role="alert" hidden></p>
            <div class="op-card-actions"><button type="submit" class="btn btn-outline-danger">${icon('gauge')}<span>Ejecutar benchmark…</span></button></div>
          </form>
        </article>`;

        const cards = [indexCard, packCard, verificarCard, recuperarCard, purgarCard, generarCard, benchmarkCard].join('');
        return `${cards}<div class="info-note" style="grid-column: 1 / -1;">${icon('info')}<div><p class="info-note-title">Sobre las operaciones</p><p>${hilosHint ? `${escapeHtml(hilosHint)} ` : ''}Las operaciones destructivas (PACK, Purgar, Generar y Benchmark) piden confirmación explícita y el backend exige <code>confirmar: true</code>. Mientras una operación está en ejecución no se pueden lanzar otras.</p></div></div>`;
      }

      function captureLauncherState() {
        const launcher = root.querySelector('#op-launcher');
        if (!launcher) return null;
        const saved = {};
        launcher.querySelectorAll('form[data-op-form]').forEach((opForm) => {
          const kind = opForm.getAttribute('data-op-form');
          const values = {};
          opForm.querySelectorAll('input[name], select[name]').forEach((field) => {
            values[field.name] = field.value;
          });
          saved[kind] = values;
        });
        return saved;
      }

      function restoreLauncherState(saved) {
        if (!saved) return;
        const launcher = root.querySelector('#op-launcher');
        if (!launcher) return;
        Object.keys(saved).forEach((kind) => {
          const opForm = launcher.querySelector(`form[data-op-form="${kind}"]`);
          if (!opForm) return;
          const values = saved[kind];
          if (kind === 'purgar' && ['parametro', 'estacion', 'nivel', 'antes'].includes(values.criterio)) {
            const criterioField = opForm.querySelector('[name="criterio"]');
            const valueHost = opForm.querySelector('#purga-value-host');
            if (criterioField && valueHost) {
              criterioField.value = values.criterio;
              valueHost.innerHTML = purgaValueFieldHtml(values.criterio, catalogs);
            }
          }
          Object.keys(values).forEach((name) => {
            const field = opForm.querySelector(`[name="${name}"]`);
            if (!field) return;
            if (field.tagName === 'SELECT' && !Array.from(field.options).some((option) => option.value === values[name])) return;
            field.value = values[name];
          });
          if (kind === 'generar') updateGenerarTotal(opForm);
        });
      }

      function renderLauncher() {
        const launcher = root.querySelector('#op-launcher');
        if (!launcher) return;
        const saved = captureLauncherState();
        launcher.innerHTML = cardsHtml();
        restoreLauncherState(saved);
        applyTracker(tracker.snapshot());
      }

      function clearFormError(form) {
        const errorEl = form.querySelector('[data-role="error"]');
        if (errorEl) {
          errorEl.hidden = true;
          errorEl.innerHTML = '';
        }
        form.querySelectorAll('[aria-invalid="true"]').forEach((el) => el.removeAttribute('aria-invalid'));
      }

      function showFormError(form, message, fieldName) {
        const errorEl = form.querySelector('[data-role="error"]');
        if (errorEl) {
          errorEl.innerHTML = `${icon('alert-triangle')}<span>${escapeHtml(message)}</span>`;
          errorEl.hidden = false;
        }
        if (fieldName) {
          const field = form.querySelector(`[name="${fieldName}"]`);
          if (field) {
            field.setAttribute('aria-invalid', 'true');
            field.focus();
          }
        }
      }

      function fieldValue(form, name) {
        const field = form.querySelector(`[name="${name}"]`);
        return field ? String(field.value || '').trim() : '';
      }

      function readHilos(form, errors) {
        const raw = fieldValue(form, 'hilos');
        if (!raw) return undefined;
        const hilos = parseInteger(raw);
        if (hilos === null || hilos < 1) {
          errors.push({ field: 'hilos', message: 'Los hilos deben ser un número entero mayor o igual a 1.' });
          return undefined;
        }
        return hilos;
      }

      function collectOperation(kind, form) {
        const errors = [];
        const params = {};
        const facts = [];
        const hilosText = (value) => (value !== undefined ? formatNumber(value) : 'Por defecto del servidor');

        if (kind === 'index' || kind === 'recuperar' || kind === 'pack') {
          const hilos = readHilos(form, errors);
          if (errors.length) return { error: errors[0] };
          if (hilos !== undefined) params.hilos = hilos;
          facts.push({ label: 'Hilos', value: hilosText(hilos) });
          return { params, facts };
        }

        if (kind === 'verificar') {
          const hilos = readHilos(form, errors);
          const pasoRaw = fieldValue(form, 'paso');
          let paso;
          if (pasoRaw) {
            paso = parseInteger(pasoRaw);
            if (paso === null || paso < 1) errors.push({ field: 'paso', message: 'El paso debe ser un número entero mayor o igual a 1.' });
          }
          if (errors.length) return { error: errors[0] };
          if (hilos !== undefined) params.hilos = hilos;
          if (paso !== undefined) params.paso = paso;
          facts.push({ label: 'Hilos', value: hilosText(hilos) });
          facts.push({ label: 'Paso', value: paso !== undefined ? formatNumber(paso) : 'Automático' });
          return { params, facts };
        }

        if (kind === 'purgar') {
          const criterio = fieldValue(form, 'criterio');
          if (!['parametro', 'estacion', 'nivel', 'antes'].includes(criterio)) {
            return { error: { field: 'criterio', message: 'Selecciona un criterio de purga válido.' } };
          }
          const valorRaw = fieldValue(form, 'valor');
          let valor;
          if (!valorRaw) {
            errors.push({ field: 'valor', message: criterio === 'antes' ? 'Selecciona la fecha límite.' : 'Selecciona o ingresa el valor del criterio.' });
          } else if (criterio === 'antes') {
            if (!isIsoDate(valorRaw)) errors.push({ field: 'valor', message: 'Selecciona una fecha válida (AAAA-MM-DD).' });
            else valor = valorRaw;
          } else {
            valor = parseInteger(valorRaw);
            if (valor === null) errors.push({ field: 'valor', message: 'El valor del criterio debe ser un número entero.' });
          }
          const hilos = readHilos(form, errors);
          if (errors.length) return { error: errors[0] };
          params.criterio = criterio;
          params.valor = valor;
          if (hilos !== undefined) params.hilos = hilos;
          facts.push({ label: PURGA_CRITERIA_LABELS[criterio] || 'Criterio', value: purgaValueLabel(criterio, valor, catalogs) });
          facts.push({ label: 'Hilos', value: hilosText(hilos) });
          return { params, facts };
        }

        if (kind === 'generar') {
          const archivos = parseInteger(fieldValue(form, 'archivos'));
          const mb = parseInteger(fieldValue(form, 'mb'));
          if (archivos === null || archivos < 1) errors.push({ field: 'archivos', message: 'Indica una cantidad de archivos mayor o igual a 1.' });
          if (mb === null || mb < 1) errors.push({ field: 'mb', message: 'Indica un tamaño en MB mayor o igual a 1.' });
          const semillaRaw = fieldValue(form, 'semilla');
          let semilla;
          if (semillaRaw) {
            semilla = parseInteger(semillaRaw);
            if (semilla === null) errors.push({ field: 'semilla', message: 'La semilla debe ser un número entero.' });
          }
          const hilos = readHilos(form, errors);
          if (errors.length) return { error: errors[0] };
          params.archivos = archivos;
          params.mb = mb;
          if (semilla !== undefined) params.semilla = semilla;
          if (hilos !== undefined) params.hilos = hilos;
          facts.push({ label: 'Archivos', value: `${formatNumber(archivos)} × ${formatNumber(mb)} MB` });
          facts.push({ label: 'Hilos', value: hilosText(hilos) });
          return { params, facts };
        }

        if (kind === 'benchmark') {
          const hilosRaw = fieldValue(form, 'hilos');
          const list = [];
          if (!hilosRaw) {
            errors.push({ field: 'hilos', message: 'Indica al menos un número de hilos (por ejemplo 1,2,4,8).' });
          } else {
            hilosRaw.split(',').forEach((part) => {
              const token = part.trim();
              if (!token) return;
              const value = parseInteger(token);
              if (value === null || value < 1) errors.push({ field: 'hilos', message: 'Cada cantidad de hilos debe ser un número entero mayor o igual a 1.' });
              else if (list.includes(value)) errors.push({ field: 'hilos', message: 'No repitas la misma cantidad de hilos en la lista.' });
              else list.push(value);
            });
            if (!list.length && !errors.length) errors.push({ field: 'hilos', message: 'Indica al menos un número de hilos (por ejemplo 1,2,4,8).' });
          }
          const repsRaw = fieldValue(form, 'repeticiones');
          let repeticiones;
          if (repsRaw) {
            repeticiones = parseInteger(repsRaw);
            if (repeticiones === null || repeticiones < 1) errors.push({ field: 'repeticiones', message: 'Las repeticiones deben ser un número entero mayor o igual a 1.' });
          }
          if (errors.length) return { error: errors[0] };
          params.hilos = list;
          if (repeticiones !== undefined) params.repeticiones = repeticiones;
          facts.push({ label: 'Hilos', value: list.join(', ') });
          facts.push({ label: 'Repeticiones', value: repeticiones !== undefined ? formatNumber(repeticiones) : 'Por defecto del servidor' });
          return { params, facts };
        }

        return { error: { field: '', message: 'Operación no reconocida.' } };
      }

      async function handleSubmit(kind, form) {
        if (tracker.snapshot().active) {
          toast('Ya hay una operación en ejecución. Espera a que termine.', 'info');
          return;
        }
        clearFormError(form);
        const collected = collectOperation(kind, form);
        if (collected.error) {
          showFormError(form, collected.error.message, collected.error.field);
          return;
        }
        const params = collected.params || {};
        if (DESTRUCTIVE_KINDS.includes(kind)) {
          let options = null;
          if (kind === 'pack') options = packConfirmOptions(store.estado && store.estado.repositorio, collected.facts);
          else if (kind === 'purgar') options = purgeConfirmOptions(params, collected.facts, catalogs);
          else if (kind === 'generar') options = generarConfirmOptions(params);
          else if (kind === 'benchmark') options = benchmarkConfirmOptions(params);
          const confirmed = await confirmAction(options);
          if (!confirmed) return;
        }
        if (tracker.snapshot().active) {
          toast('Ya hay una operación en ejecución. Espera a que termine.', 'info');
          return;
        }
        const submitBtn = form.querySelector('button[type="submit"]');
        if (submitBtn) {
          submitBtn.disabled = true;
          submitBtn.classList.add('is-busy');
        }
        try {
          await launchOperation(kind, params, { confirm: DESTRUCTIVE_KINDS.includes(kind) });
        } finally {
          if (submitBtn) {
            submitBtn.classList.remove('is-busy');
            submitBtn.disabled = false;
          }
          syncLock(tracker.snapshot());
        }
      }

      function updateGenerarTotal(form) {
        const totalEl = form.querySelector('[data-role="generar-total"]');
        if (!totalEl) return;
        const archivos = parseInteger(fieldValue(form, 'archivos'));
        const mb = parseInteger(fieldValue(form, 'mb'));
        if (archivos !== null && mb !== null && archivos > 0 && mb > 0) {
          totalEl.textContent = `Volumen solicitado: ${formatNumber(archivos * mb)} MB (${formatNumber(archivos)} archivos × ${formatNumber(mb)} MB)`;
        } else {
          totalEl.textContent = 'Volumen solicitado: ingresa archivos y MB válidos.';
        }
      }

      ctx.delegate('form[data-op-form]', (event, form) => {
        event.preventDefault();
        handleSubmit(form.getAttribute('data-op-form'), form);
      }, 'submit');

      ctx.delegate('#purga-criterio', (event, select) => {
        const form = select.closest('form');
        const host = form ? form.querySelector('#purga-value-host') : null;
        if (!host) return;
        host.innerHTML = purgaValueFieldHtml(select.value, catalogs);
        clearFormError(form);
        const nextField = host.querySelector('#purga-valor');
        if (nextField) nextField.focus();
      }, 'change');

      ctx.delegate('form[data-op-form] input', (event, input) => {
        const form = input.closest('form');
        if (form && form.getAttribute('data-op-form') === 'generar') updateGenerarTotal(form);
      }, 'input');

      ctx.onTracker(applyTracker);

      ctx.setReload(async () => {
        const [esqRes, estRes, cfgRes] = await Promise.allSettled([getEsquema(true), getEstaciones(true), getConfig(true)]);
        if (!ctx.isCurrent()) return;
        catalogs = {
          esquema: esqRes.status === 'fulfilled' && esqRes.value ? esqRes.value : catalogs.esquema,
          estaciones: estRes.status === 'fulfilled' && estRes.value && Array.isArray(estRes.value.estaciones) ? estRes.value.estaciones : catalogs.estaciones
        };
        if (cfgRes.status === 'fulfilled' && cfgRes.value) config = cfgRes.value;
        renderLauncher();
      });

      (async function setup() {
        live.update(tracker.snapshot());
        const [esqRes, estRes, cfgRes] = await Promise.allSettled([getEsquema(), getEstaciones(true), getConfig()]);
        if (!ctx.isCurrent()) return;
        catalogs = {
          esquema: esqRes.status === 'fulfilled' && esqRes.value ? esqRes.value : null,
          estaciones: estRes.status === 'fulfilled' && estRes.value && Array.isArray(estRes.value.estaciones) ? estRes.value.estaciones : []
        };
        config = cfgRes.status === 'fulfilled' && cfgRes.value ? cfgRes.value : null;
        renderLauncher();

        const requested = String(ctx.query.get('accion') || '').trim().toLowerCase();
        if (requested && PROCEDURE_ACTIONS.includes(requested)) {
          const target = root.querySelector(`#op-card-${requested}`);
          if (target) {
            target.classList.add('is-spotlight');
            try {
              target.scrollIntoView({ block: 'center', behavior: 'auto' });
            } catch (error) {
              target.scrollIntoView();
            }
            const focusable = target.querySelector('input, select, button');
            if (focusable) focusable.focus({ preventScroll: true });
          }
          try {
            window.history.replaceState(null, '', `${window.location.pathname}${window.location.search}#/procesamiento`);
          } catch (error) {
            // History replacement is optional.
          }
        }
      })();
    }
  };

  /* ------------------------------------------------------------------------
   * 7. Monitoreo
   * ---------------------------------------------------------------------- */
  function monMetricsSkeletonHtml() {
    return `<div class="metric-grid" aria-hidden="true">${Array.from({ length: 5 })
      .map(() => '<div class="skeleton" style="height: 122px; border-radius: var(--radius-lg);"></div>')
      .join('')}</div>`;
  }

  function metricCardHtml(options) {
    return `<article class="metric-card">
      <div class="metric-top">
        <span class="metric-icon" aria-hidden="true">${icon(options.iconName)}</span>
        <span class="metric-label">${escapeHtml(options.label)}</span>
      </div>
      <p class="metric-value${options.emptyValue ? ' is-empty-value' : ''}">${escapeHtml(options.value)}</p>
      ${options.sub ? `<p class="metric-sub">${escapeHtml(options.sub)}</p>` : ''}
      ${options.extraHtml || ''}
    </article>`;
  }

  views.monitoreo = {
    mount(root, ctx) {
      root.innerHTML = `<div class="view">
        ${ui.viewHeadHtml({
          eyebrow: 'Observabilidad',
          title: 'Monitoreo',
          sub: 'Métricas reales de la JVM y del entorno reportadas por el servidor, además del estado de las operaciones recientes.',
          actions: ui.btnHtml({ label: 'Actualizar métricas', variant: 'btn-ghost', iconName: 'refresh', attrs: 'data-action="reload-mon"' })
        })}
        <div id="mon-metrics">${monMetricsSkeletonHtml()}</div>
        <section class="panel live-panel" aria-label="Operación actual">
          <div id="mon-live"></div>
        </section>
        <section class="panel" aria-labelledby="mon-recent-title">
          ${ui.panelHeadHtml({
            eyebrow: 'Trazabilidad',
            title: 'Operaciones recientes',
            titleId: 'mon-recent-title',
            sub: 'Últimas operaciones registradas en el historial del repositorio.',
            actions: `<a class="btn btn-ghost btn-sm" href="#/reportes">Ver historial completo ${icon('arrow-right')}</a>`
          })}
          <div id="mon-recent">${ui.skeletonLines([96, 88, 92, 80])}</div>
        </section>
      </div>`;
      const metricsHost = root.querySelector('#mon-metrics');
      const recentHost = root.querySelector('#mon-recent');
      const live = ui.createLivePanel(root.querySelector('#mon-live'));
      live.update(tracker.snapshot());
      ctx.onTracker((stateObj) => live.update(stateObj));

      function renderMetrics(mon, estado) {
        const nucleos = toFiniteNumber(mon.nucleos);
        const hilosActivos = toFiniteNumber(mon.hilosJvmActivos);
        const pico = toFiniteNumber(mon.picoHilosJvm);
        const heapUsado = toFiniteNumber(mon.memoriaHeapUsadaMB);
        const heapMax = toFiniteNumber(mon.memoriaHeapMaxMB);
        const heapPct = heapUsado !== null && heapMax !== null && heapMax > 0 ? Math.min(100, Math.max(0, Math.round((heapUsado / heapMax) * 100))) : null;
        const carga = toFiniteNumber(mon.cargaSistema);
        const tiempoActivo = toFiniteNumber(mon.tiempoActivoMs);
        const entorno = estado && estado.entorno && typeof estado.entorno === 'object' ? estado.entorno : null;

        const cards = [
          metricCardHtml({
            iconName: 'cpu',
            label: 'Núcleos disponibles',
            value: nucleos !== null ? formatNumber(nucleos) : 'No disponible',
            emptyValue: nucleos === null,
            sub: nucleos !== null ? 'Procesadores lógicos reportados por el sistema' : 'El servidor no informó este valor'
          }),
          metricCardHtml({
            iconName: 'sliders',
            label: 'Hilos JVM activos',
            value: hilosActivos !== null ? formatNumber(hilosActivos) : 'No disponible',
            emptyValue: hilosActivos === null,
            sub: pico !== null ? `Pico observado: ${formatNumber(pico)} hilos` : 'Pico de hilos no informado'
          }),
          metricCardHtml({
            iconName: 'database',
            label: 'Memoria heap',
            value: heapUsado !== null ? `${formatNumber(heapUsado)} MB` : 'No disponible',
            emptyValue: heapUsado === null,
            sub: heapUsado !== null && heapMax !== null ? `de ${formatNumber(heapMax)} MB máximos${heapPct !== null ? ` · ${heapPct} % en uso` : ''}` : 'Uso de heap no informado',
            extraHtml:
              heapPct !== null
                ? `<div class="meter" role="img" aria-label="${escapeHtml(`Uso de memoria heap: ${heapPct} %`)}"><div class="meter-fill" style="width: ${heapPct}%"></div></div>`
                : ''
          }),
          metricCardHtml({
            iconName: 'clock',
            label: 'Tiempo activo del servidor',
            value: tiempoActivo !== null ? formatDuration(tiempoActivo) : 'No disponible',
            emptyValue: tiempoActivo === null,
            sub: 'Tiempo transcurrido desde el inicio del proceso'
          }),
          metricCardHtml({
            iconName: 'gauge',
            label: 'Carga del sistema',
            value: carga !== null ? formatDecimal(carga, 2) : 'No disponible',
            emptyValue: carga === null,
            sub: carga !== null ? 'Valor reportado por el sistema operativo' : 'El sistema operativo no expone este valor; no se estima.'
          })
        ];

        const envParts = [];
        if (entorno) {
          if (entorno.java) envParts.push(`<span>${icon('cpu')}Java ${escapeHtml(entorno.java)}</span>`);
          if (entorno.so) envParts.push(`<span>${icon('monitor')}${escapeHtml(entorno.so)}</span>`);
          if (entorno.memoriaMaxMB !== undefined && entorno.memoriaMaxMB !== null) envParts.push(`<span>${icon('database')}Memoria máxima JVM: ${escapeHtml(formatNumber(entorno.memoriaMaxMB))} MB</span>`);
        }
        if (estado && estado.version) envParts.push(`<span>${icon('layers')}AquaData LSDFMS v${escapeHtml(estado.version)}</span>`);

        metricsHost.innerHTML = `<div class="metric-grid">${cards.join('')}</div>
          ${envParts.length ? `<div class="env-line">${envParts.join('')}</div>` : ''}
          <p class="field-hint mt-12">Métricas obtenidas de <code>/api/monitoreo</code> y <code>/api/estado</code>. Los valores no disponibles se muestran como tales; no se estiman métricas de CPU, disco ni red.</p>`;
      }

      function renderRecent(operaciones) {
        const list = Array.isArray(operaciones) ? operaciones : [];
        recentHost.innerHTML = list.length
          ? ui.renderHistoryTable(list, { caption: 'Operaciones recientes', compact: true })
          : ui.emptyStateHtml({ iconName: 'history', title: 'Sin operaciones recientes', text: 'Cuando ejecutes operaciones en el repositorio aparecerán aquí.', compact: true });
      }

      async function load(showSkeleton) {
        if (showSkeleton) {
          metricsHost.innerHTML = monMetricsSkeletonHtml();
          recentHost.innerHTML = ui.skeletonLines([96, 88, 92, 80]);
        }
        try {
          const [monRes, estRes] = await Promise.allSettled([api('monitoreo'), api('estado')]);
          if (!ctx.isCurrent()) return;
          if (monRes.status === 'rejected') throw monRes.reason;
          const mon = monRes.value && typeof monRes.value === 'object' ? monRes.value : {};
          const estado = estRes.status === 'fulfilled' ? estRes.value : null;
          renderMetrics(mon, estado);
          renderRecent(mon.ultimasOperaciones);
        } catch (error) {
          if (!ctx.isCurrent()) return;
          metricsHost.innerHTML = `<div class="panel">${ui.errorStateHtml('No se pudieron cargar las métricas de monitoreo', errorMessage(error, 'Error al consultar /api/monitoreo.'), [
            ui.btnHtml({ label: 'Reintentar', variant: 'btn-ghost', iconName: 'refresh', attrs: 'data-action="reload-mon"' })
          ])}</div>`;
          recentHost.innerHTML = '<p class="field-hint">No disponible: no se pudo consultar <code>/api/monitoreo</code>.</p>';
        }
      }

      ctx.delegate('[data-action="reload-mon"]', () => load(false));
      ctx.setReload(() => load(false));
      load(true);
    }
  };

  /* ------------------------------------------------------------------------
   * 8. Reportes e historial
   * ---------------------------------------------------------------------- */
  function benchmarkChartHtml(rows) {
    const values = [];
    rows.forEach((row) => {
      const indexVal = toFiniteNumber(row.indexSpeedup);
      const packVal = toFiniteNumber(row.packSpeedup);
      if (indexVal !== null) values.push(indexVal);
      if (packVal !== null) values.push(packVal);
    });
    const maxVal = Math.max(1, ...values);
    const ariaParts = rows.map((row) => {
      const indexVal = toFiniteNumber(row.indexSpeedup);
      const packVal = toFiniteNumber(row.packSpeedup);
      return `${formatParamValue(row.hilos)} hilos: INDEX ${indexVal !== null ? `${formatDecimal(indexVal, 2)}×` : 'sin dato'}, PACK ${packVal !== null ? `${formatDecimal(packVal, 2)}×` : 'sin dato'}`;
    });
    const groups = rows
      .map((row) => {
        const indexVal = toFiniteNumber(row.indexSpeedup);
        const packVal = toFiniteNumber(row.packSpeedup);
        const bar = (name, cls, value) => {
          const known = value !== null;
          const width = known ? Math.min(100, Math.max(value > 0 ? 1.5 : 0, (value / maxVal) * 100)) : 0;
          return `<div class="speed-bar-row">
            <span class="speed-name">${name}</span>
            <div class="speed-track" aria-hidden="true">${known ? `<div class="speed-fill ${cls}" style="width: ${width.toFixed(2)}%"></div>` : ''}</div>
            <span class="speed-val">${known ? `${formatDecimal(value, 2)}×` : '—'}</span>
          </div>`;
        };
        const hilos = Number(row.hilos);
        return `<div class="speed-group">
          <p class="speed-group-title">${escapeHtml(formatParamValue(row.hilos))} ${hilos === 1 ? 'hilo' : 'hilos'}</p>
          ${bar('INDEX', 'speed-fill-index', indexVal)}
          ${bar('PACK', 'speed-fill-pack', packVal)}
        </div>`;
      })
      .join('');
    return `<div class="benchmark-chart-wrap">
      <div class="speed-chart" role="img" aria-label="${escapeHtml(`Gráfico de speedup respecto a 1 hilo. ${ariaParts.join('; ')}.`)}">
        <div class="speed-legend" aria-hidden="true">
          <span class="legend-item"><span class="legend-swatch is-index"></span>Speedup INDEX</span>
          <span class="legend-item"><span class="legend-swatch is-pack"></span>Speedup PACK</span>
        </div>
        ${groups}
      </div>
    </div>`;
  }

  function benchmarkTableHtml(rows) {
    const msText = (value) => (toFiniteNumber(value) !== null ? `${formatNumber(Math.round(Number(value)))} ms` : '—');
    const speedupText = (value) => (toFiniteNumber(value) !== null ? `${formatDecimal(value, 2)}×` : '—');
    const efficiencyText = (value) => (toFiniteNumber(value) !== null ? `${formatDecimal(Number(value) * 100, 1)} %` : '—');
    const body = rows
      .map(
        (row) => `<tr>
          <td class="num strong">${escapeHtml(formatNumber(row.hilos))}</td>
          <td class="num">${escapeHtml(msText(row.indexMs))}</td>
          <td class="num">${escapeHtml(msText(row.indexFase1Ms))}</td>
          <td class="num">${escapeHtml(msText(row.indexFase2Ms))}</td>
          <td class="num strong">${escapeHtml(speedupText(row.indexSpeedup))}</td>
          <td class="num">${escapeHtml(efficiencyText(row.indexEficiencia))}</td>
          <td class="num">${escapeHtml(msText(row.packMs))}</td>
          <td class="num strong">${escapeHtml(speedupText(row.packSpeedup))}</td>
          <td class="num">${escapeHtml(efficiencyText(row.packEficiencia))}</td>
        </tr>`
      )
      .join('');
    return `<div class="table-wrap" tabindex="0" role="region" aria-label="Resultados del benchmark">
      <table class="data-table compact benchmark-table">
        <caption class="sr-only">Resultados de benchmark por cantidad de hilos</caption>
        <thead>
          <tr>
            <th scope="col" class="num">Hilos</th>
            <th scope="col" class="num">INDEX (ms)</th>
            <th scope="col" class="num">Fase 1 (ms)</th>
            <th scope="col" class="num">Fase 2 (ms)</th>
            <th scope="col" class="num">Speedup INDEX</th>
            <th scope="col" class="num">Eficiencia INDEX</th>
            <th scope="col" class="num">PACK (ms)</th>
            <th scope="col" class="num">Speedup PACK</th>
            <th scope="col" class="num">Eficiencia PACK</th>
          </tr>
        </thead>
        <tbody>${body}</tbody>
      </table>
    </div>`;
  }

  views.reportes = {
    mount(root, ctx) {
      root.innerHTML = `<div class="view">
        ${ui.viewHeadHtml({
          eyebrow: 'Resultados y trazabilidad',
          title: 'Reportes e historial',
          sub: 'Historial completo de operaciones, resultados de benchmark, prueba E2E y artefactos generados en la carpeta de resultados.',
          actions: ui.btnHtml({ label: 'Actualizar reportes', variant: 'btn-ghost', iconName: 'refresh', attrs: 'data-action="reload-reportes"' })
        })}
        <div class="op-banner-slot" id="rep-banner"></div>
        <section class="panel" aria-labelledby="rep-hist-title">
          ${ui.panelHeadHtml({
            eyebrow: 'Trazabilidad',
            title: 'Historial de operaciones',
            titleId: 'rep-hist-title',
            sub: 'Operaciones registradas en resultados/historial.jsonl, más recientes primero.',
            actions: `<span class="badge badge-neutral" id="rep-hist-count" hidden></span>`
          })}
          <div id="rep-hist-body">${reportSkeletonLines()}</div>
        </section>
        <div class="report-grid">
          <section class="panel" aria-labelledby="rep-bench-title">
            ${ui.panelHeadHtml({
              eyebrow: 'Rendimiento paralelo',
              title: 'Benchmark INDEX / PACK',
              titleId: 'rep-bench-title',
              sub: 'Tiempos y speedup medidos frente a la ejecución con 1 hilo.',
              actions: `<span id="rep-bench-actions"></span>`
            })}
            <div id="rep-bench-body">${reportSkeletonLines()}</div>
          </section>
          <section class="panel" aria-labelledby="rep-e2e-title">
            ${ui.panelHeadHtml({
              eyebrow: 'Verificación',
              title: 'Prueba E2E',
              titleId: 'rep-e2e-title',
              sub: 'Resultado de la prueba de extremo a extremo del motor LSDFMS.'
            })}
            <div id="rep-e2e-body">${reportSkeletonLines()}</div>
          </section>
        </div>
        <section class="panel" aria-labelledby="rep-art-title">
          ${ui.panelHeadHtml({
            eyebrow: 'Evidencias',
            title: 'Artefactos generados',
            titleId: 'rep-art-title',
            sub: 'Archivos disponibles en la carpeta de resultados del servidor.'
          })}
          <div id="rep-art-body">${reportSkeletonLines()}</div>
        </section>
      </div>`;

      const banner = ui.createOpBanner(root.querySelector('#rep-banner'));

      function syncBenchControls() {
        const snap = tracker.snapshot();
        root.querySelectorAll('[data-action="run-benchmark"]').forEach((button) => {
          button.disabled = snap.active;
          button.title = snap.active ? 'Hay una operación en ejecución' : '';
        });
      }

      function refreshTracker(stateObj) {
        banner.update(stateObj);
        syncBenchControls();
      }

      function inlineReportError(title, message) {
        return ui.emptyStateHtml({
          iconName: 'x-circle',
          tone: 'error',
          compact: true,
          title,
          text: message || 'No se pudo consultar el recurso.',
          actions: [ui.btnHtml({ label: 'Reintentar', variant: 'btn-ghost', size: 'btn-sm', iconName: 'refresh', attrs: 'data-action="reload-reportes"' })]
        });
      }

      function paintHistorial(result) {
        const host = root.querySelector('#rep-hist-body');
        const countEl = root.querySelector('#rep-hist-count');
        if (result.status === 'rejected') {
          countEl.hidden = true;
          host.innerHTML = inlineReportError('No se pudo cargar el historial', errorMessage(result.reason, 'Error al consultar /api/historial.'));
          return;
        }
        const ops = safeArray(result.value && result.value.operaciones);
        countEl.hidden = false;
        countEl.textContent = `${formatNumber(ops.length)} ${ops.length === 1 ? 'operación' : 'operaciones'}`;
        host.innerHTML = ops.length
          ? ui.renderHistoryTable(ops, { caption: 'Historial completo de operaciones' })
          : ui.emptyStateHtml({
              iconName: 'history',
              title: 'Sin operaciones registradas',
              text: 'Todavía no hay operaciones en el historial. Lanza INDEX, PACK o cualquier otra operación desde Procesamiento.',
              compact: true,
              actions: [ui.btnHtml({ label: 'Ir a Procesamiento', variant: 'btn-soft', size: 'btn-sm', iconName: 'sliders', href: '#/procesamiento' })]
            });
      }

      function paintBenchmark(result) {
        const host = root.querySelector('#rep-bench-body');
        const actionsHost = root.querySelector('#rep-bench-actions');
        if (result.status === 'rejected') {
          actionsHost.innerHTML = '';
          host.innerHTML = inlineReportError('No se pudo consultar el benchmark', errorMessage(result.reason, 'Error al consultar /api/benchmark.'));
          return;
        }
        const data = result.value && typeof result.value === 'object' ? result.value : {};
        const rows = safeArray(data.filas);
        if (!data.disponible || rows.length === 0) {
          actionsHost.innerHTML = '';
          host.innerHTML = ui.emptyStateHtml({
            iconName: 'gauge',
            title: 'Sin resultados de benchmark',
            text: 'Aún no hay mediciones registradas en resultados/benchmark.csv. Ejecuta el benchmark para medir INDEX y PACK con distinto número de hilos; la operación consume CPU y E/S de forma intensiva.',
            actions: [ui.btnHtml({ label: 'Ejecutar benchmark…', variant: 'btn-primary', iconName: 'gauge', attrs: 'data-action="run-benchmark"' })]
          });
          syncBenchControls();
          return;
        }
        actionsHost.innerHTML = ui.btnHtml({ label: 'Ejecutar de nuevo…', variant: 'btn-ghost', size: 'btn-sm', iconName: 'gauge', attrs: 'data-action="run-benchmark"' });
        host.innerHTML = benchmarkChartHtml(rows) + benchmarkTableHtml(rows);
        syncBenchControls();
      }

      function paintE2e(result) {
        const host = root.querySelector('#rep-e2e-body');
        if (result.status === 'rejected') {
          host.innerHTML = inlineReportError('No se pudo consultar la prueba E2E', errorMessage(result.reason, 'Error al consultar /api/e2e.'));
          return;
        }
        const data = result.value && typeof result.value === 'object' ? result.value : {};
        if (!data.disponible) {
          host.innerHTML = ui.emptyStateHtml({
            iconName: 'shield',
            title: 'Sin prueba E2E registrada',
            text: 'Aún no existe resultados/e2e_aquadata.txt. Ejecuta la prueba E2E desde la línea de comandos del proyecto (por ejemplo, e2e.bat) y actualiza esta vista para ver el resultado completo.',
            compact: true
          });
          return;
        }
        const outcome = String(data.resultado || '').trim().toUpperCase();
        let badge;
        if (outcome === 'PASS') badge = `<span class="badge badge-success">${icon('check-circle')}PASS</span>`;
        else if (outcome === 'FAIL') badge = `<span class="badge badge-danger">${icon('x-circle')}FAIL</span>`;
        else badge = `<span class="badge badge-neutral">${escapeHtml(outcome || 'Sin resultado')}</span>`;
        const text = data.texto ? String(data.texto) : 'El archivo de resultado está vacío.';
        host.innerHTML = `<div class="e2e-status">
            ${badge}
            <span>${icon('clock')} ${escapeHtml(formatDateTime(data.fecha))}</span>
            <span class="mono">${escapeHtml(data.archivo || 'resultados/e2e_aquadata.txt')}</span>
          </div>
          <pre class="e2e-output" tabindex="0" aria-label="Salida completa de la prueba E2E">${escapeHtml(text)}</pre>`;
      }

      function paintArtefactos(result) {
        const host = root.querySelector('#rep-art-body');
        if (result.status === 'rejected') {
          host.innerHTML = inlineReportError('No se pudieron listar los artefactos', errorMessage(result.reason, 'Error al consultar /api/artefactos.'));
          return;
        }
        const items = safeArray(result.value && result.value.artefactos);
        if (!items.length) {
          host.innerHTML = ui.emptyStateHtml({ iconName: 'folder', title: 'Sin artefactos disponibles', text: 'No hay archivos en la carpeta de resultados del servidor.', compact: true });
          return;
        }
        const rows = items
          .map((item) => {
            const artefacto = item && typeof item === 'object' ? item : {};
            const nombre = String(artefacto.nombre || '');
            const href = `api/artefactos/${encodeURIComponent(nombre)}`;
            return `<tr>
              <td><span class="artifact-name">${icon('file')}<span>${escapeHtml(nombre || '—')}</span></span></td>
              <td class="num cell-nowrap">${escapeHtml(formatBytes(artefacto.tamano))}</td>
              <td class="cell-date">${escapeHtml(formatDateTime(artefacto.modificado))}</td>
              <td><a class="btn btn-soft btn-sm" href="${escapeHtml(href)}" target="_blank" rel="noopener" aria-label="Abrir artefacto ${escapeHtml(nombre)}">${icon('external')}<span>Abrir</span></a></td>
            </tr>`;
          })
          .join('');
        host.innerHTML = `<div class="table-wrap" tabindex="0" role="region" aria-label="Artefactos generados">
          <table class="data-table compact">
            <caption class="sr-only">Artefactos disponibles en la carpeta de resultados</caption>
            <thead><tr><th scope="col">Nombre</th><th scope="col" class="num">Tamaño</th><th scope="col">Modificado</th><th scope="col">Acción</th></tr></thead>
            <tbody>${rows}</tbody>
          </table>
        </div>`;
      }

      async function load(showSkeleton) {
        if (showSkeleton) {
          ['#rep-hist-body', '#rep-bench-body', '#rep-e2e-body', '#rep-art-body'].forEach((selector) => {
            const host = root.querySelector(selector);
            if (host) host.innerHTML = reportSkeletonLines();
          });
          const actionsHost = root.querySelector('#rep-bench-actions');
          if (actionsHost) actionsHost.innerHTML = '';
        }
        const [histRes, benchRes, e2eRes, artRes] = await Promise.allSettled([api('historial?limite=100'), api('benchmark'), api('e2e'), api('artefactos')]);
        if (!ctx.isCurrent()) return;
        paintHistorial(histRes);
        paintBenchmark(benchRes);
        paintE2e(e2eRes);
        paintArtefactos(artRes);
        syncBenchControls();
      }

      async function handleBenchmark() {
        if (tracker.snapshot().active) {
          toast('Ya hay una operación en ejecución. Espera a que termine.', 'info');
          return;
        }
        const hilos = [1, 2, 4, 8];
        const repeticiones = 1;
        const confirmed = await confirmAction({
          title: 'Confirmar benchmark paralelo',
          eyebrow: 'Operación destructiva',
          icon: 'gauge',
          tone: 'danger',
          message: 'Se medirán tiempos reales de INDEX y PACK con 1, 2, 4 y 8 hilos para calcular speedup y eficiencia.',
          facts: [
            { label: 'Hilos a comparar', value: hilos.join(', ') },
            { label: 'Repeticiones', value: formatNumber(repeticiones) }
          ],
          points: [
            'Se ejecutarán corridas reales de INDEX y PACK con cada cantidad de hilos.',
            'La operación consume CPU y E/S de forma intensiva y puede tardar varios minutos.',
            'Al finalizar se actualizan los resultados de benchmark y el historial.',
            'No lances otras operaciones hasta que el benchmark finalice.'
          ],
          confirmLabel: 'Ejecutar benchmark',
          confirmIcon: 'gauge'
        });
        if (!confirmed) return;
        await launchOperation('benchmark', { hilos, repeticiones }, { confirm: true });
      }

      ctx.delegate('[data-action="reload-reportes"]', () => load(false));
      ctx.delegate('[data-action="run-benchmark"]', () => handleBenchmark());
      ctx.onTracker(refreshTracker);
      ctx.setReload(() => load(false));

      refreshTracker(tracker.snapshot());
      load(false);
    }
  };

  /* ------------------------------------------------------------------------
   * 9. Configuración
   * ---------------------------------------------------------------------- */
  function configSkeletonHtml() {
    return `<div class="sk-panel" aria-hidden="true">${ui.skeletonLines([30, 92, 84, 60])}</div>
      <div class="sk-panel" aria-hidden="true">${ui.skeletonLines([26, 100, 96, 100, 90])}</div>`;
  }

  function defListHtml(items) {
    const list = safeArray(items).filter(Boolean);
    return `<dl class="def-grid">${list
      .map(
        (item) => `<div class="def-item${item.wide ? ' is-wide' : ''}">
          <dt class="def-label">${escapeHtml(item.label)}</dt>
          <dd class="def-value${item.path ? ' is-path' : ''}">${escapeHtml(item.value === null || item.value === undefined || item.value === '' ? '—' : String(item.value))}</dd>
        </div>`
      )
      .join('')}</dl>`;
  }

  function configHtml(config, esquema, esquemaError) {
    const showValue = (value, formatter) => (value === null || value === undefined || value === '' ? '—' : formatter ? formatter(value) : String(value));
    const parametros = safeArray(config.parametros).length ? safeArray(config.parametros) : safeArray(esquema && esquema.parametros);
    const cuencas = safeArray(config.cuencas).length ? safeArray(config.cuencas) : safeArray(esquema && esquema.cuencas);
    const niveles = safeArray(esquema && esquema.niveles);
    const indicesConfig = safeArray(esquema && esquema.indicesConfig);
    const schemaFields = safeArray(esquema && esquema.esquema);
    const formato = esquema && esquema.formato && typeof esquema.formato === 'object' ? esquema.formato : null;

    const serverPanel = `<section class="panel" aria-labelledby="cfg-server-title">
      ${ui.panelHeadHtml({ eyebrow: 'Servidor', title: 'Entorno y rutas', titleId: 'cfg-server-title', sub: 'Valores efectivos del proceso en ejecución.' })}
      ${defListHtml([
        { label: 'Directorio de datos', value: showValue(config.directorioDatos), wide: true, path: true },
        { label: 'Directorio de resultados', value: showValue(config.directorioResultados), wide: true, path: true },
        { label: 'Puerto HTTP', value: showValue(config.puerto) },
        { label: 'Versión de AquaData', value: showValue(config.version) },
        { label: 'Hilos disponibles', value: showValue(config.hilosDisponibles, formatNumber) },
        { label: 'Hilos por defecto', value: showValue(config.hilosPorDefecto, formatNumber) },
        { label: 'Java', value: showValue(config.java) },
        { label: 'Sistema operativo', value: showValue(config.so) },
        { label: 'Topología', value: showValue(config.topologia), wide: true }
      ])}
    </section>`;

    const restartPanel = `<section class="panel" aria-labelledby="cfg-restart-title">
      ${ui.panelHeadHtml({ eyebrow: 'Operación', title: 'Reinicio y línea de comandos', titleId: 'cfg-restart-title' })}
      <p class="prose">Los directorios, el puerto y los hilos por defecto se definen al iniciar el servidor. Para cambiarlos, detén el proceso, ajusta los parámetros de inicio y vuelve a iniciarlo; después recarga esta página o pulsa <strong>Actualizar</strong>.</p>
      <div class="divider"></div>
      <p class="prose">Las operaciones de mantenimiento (generar, indexar, compactar, verificar o la prueba E2E) también pueden ejecutarse por línea de comandos con <code>lsdfms.Main</code> o los scripts <code>.bat</code> del proyecto. Consulta el README para los comandos disponibles.</p>
    </section>`;

    const procedenciaPanel = `<section class="panel" aria-labelledby="cfg-origin-title">
      ${ui.panelHeadHtml({ eyebrow: 'Datos', title: 'Procedencia de los datos', titleId: 'cfg-origin-title', sub: 'Origen declarado por el servidor para el conjunto de datos del repositorio.' })}
      <p class="prose">${escapeHtml(showValue(config.procedenciaDatos || (esquema && esquema.procedenciaDatos), '') || 'Sin descripción disponible.')}</p>
    </section>`;

    const paramsPanel = `<section class="panel" aria-labelledby="cfg-params-title">
      ${ui.panelHeadHtml({ eyebrow: 'Catálogo', title: 'Parámetros de calidad de agua', titleId: 'cfg-params-title', sub: 'Códigos, unidades y umbrales operativos usados por el generador y por las consultas.' })}
      ${
        parametros.length
          ? `<div class="table-wrap" tabindex="0" role="region" aria-label="Catálogo de parámetros">
              <table class="data-table compact">
                <caption class="sr-only">Catálogo de parámetros, unidades y umbrales</caption>
                <thead><tr><th scope="col" class="num">Código</th><th scope="col">Nombre</th><th scope="col">Unidad</th><th scope="col">Umbral</th><th scope="col">Descripción</th></tr></thead>
                <tbody>${parametros
                  .map(
                    (p) => `<tr>
                      <td class="num mono">${escapeHtml(formatParamValue(p.codigo))}</td>
                      <td><span class="strong">${escapeHtml(p.nombre || '—')}</span></td>
                      <td>${escapeHtml(p.unidad || '—')}</td>
                      <td class="cell-nowrap">${escapeHtml(p.umbral || '—')}</td>
                      <td><span class="cell-summary">${escapeHtml(p.descripcion || '—')}</span></td>
                    </tr>`
                  )
                  .join('')}</tbody>
              </table>
            </div>`
          : ui.emptyStateHtml({ iconName: 'droplet', title: 'Catálogo no disponible', text: 'El servidor no devolvió parámetros en /api/config ni en /api/esquema.', compact: true })
      }
    </section>`;

    const cuencasPanel = `<section class="panel" aria-labelledby="cfg-cuencas-title">
      ${ui.panelHeadHtml({ eyebrow: 'Territorio', title: 'Cuencas', titleId: 'cfg-cuencas-title', sub: 'Ámbitos territoriales del valle del Rímac.' })}
      ${
        cuencas.length
          ? `<div class="table-wrap" tabindex="0" role="region" aria-label="Cuencas del ámbito de monitoreo">
              <table class="data-table compact">
                <caption class="sr-only">Cuencas del ámbito de monitoreo</caption>
                <thead><tr><th scope="col" class="num">Código</th><th scope="col">Cuenca</th><th scope="col">Descripción</th></tr></thead>
                <tbody>${cuencas
                  .map(
                    (c) => `<tr><td class="num mono">${escapeHtml(formatParamValue(c.codigo))}</td><td><span class="strong">${escapeHtml(c.nombre || '—')}</span></td><td><span class="cell-summary">${escapeHtml(c.descripcion || '—')}</span></td></tr>`
                  )
                  .join('')}</tbody>
              </table>
            </div>`
          : ui.emptyStateHtml({ iconName: 'layers', title: 'Cuencas no disponibles', text: 'El servidor no devolvió el catálogo de cuencas.', compact: true })
      }
    </section>`;

    const nivelesPanel = `<section class="panel" aria-labelledby="cfg-niveles-title">
      ${ui.panelHeadHtml({ eyebrow: 'Alertas', title: 'Niveles de alerta', titleId: 'cfg-niveles-title', sub: 'Escala de clasificación de la calidad del agua.' })}
      ${
        niveles.length
          ? `<div class="level-list">${niveles
              .map((n) => `<span class="level-chip"><span class="level-chip-code">${escapeHtml(formatParamValue(n.codigo))}</span>${escapeHtml(n.nombre || '—')}</span>`)
              .join('')}</div>`
          : esquemaError
            ? `<p class="field-hint">No se pudo consultar <code>/api/esquema</code>: ${escapeHtml(esquemaError)}</p>`
            : ui.emptyStateHtml({ iconName: 'bell', title: 'Niveles no disponibles', text: 'El servidor no devolvió los niveles de alerta.', compact: true })
      }
    </section>`;

    const indicesPanel = `<section class="panel" aria-labelledby="cfg-indices-title">
      ${ui.panelHeadHtml({ eyebrow: 'Índices', title: 'Índices configurados', titleId: 'cfg-indices-title', sub: 'Campos indexables y propósito de cada índice en disco.' })}
      ${
        indicesConfig.length
          ? `<div class="table-wrap" tabindex="0" role="region" aria-label="Índices configurados">
              <table class="data-table compact">
                <caption class="sr-only">Índices configurados en el repositorio</caption>
                <thead><tr><th scope="col">Campo</th><th scope="col">Tipo</th><th scope="col">Propósito</th></tr></thead>
                <tbody>${indicesConfig
                  .map(
                    (item) => `<tr><td><span class="index-field">${escapeHtml(item.campo || '—')}</span></td><td class="cell-nowrap">${escapeHtml(item.tipo || '—')}</td><td><span class="cell-summary">${escapeHtml(item.proposito || '—')}</span></td></tr>`
                  )
                  .join('')}</tbody>
              </table>
            </div>`
          : `<p class="field-hint">${esquemaError ? `No se pudo consultar <code>/api/esquema</code>: ${escapeHtml(esquemaError)}` : 'El servidor no devolvió la configuración de índices.'}</p>`
      }
    </section>`;

    const formatoChips = formato
      ? [
          formato.magic ? `Magic ${formato.magic}` : '',
          formato.version !== null && formato.version !== undefined ? `Versión ${formato.version}` : '',
          formato.cabeceraBytes !== null && formato.cabeceraBytes !== undefined ? `Cabecera ${formatNumber(formato.cabeceraBytes)} bytes` : '',
          formato.maxRegistro !== null && formato.maxRegistro !== undefined ? `Máx. registro ${formatNumber(formato.maxRegistro)} bytes` : ''
        ]
          .filter(Boolean)
          .map((text) => `<span class="level-chip">${escapeHtml(text)}</span>`)
          .join('')
      : '';

    const schemaPanel = `<section class="panel" aria-labelledby="cfg-schema-title">
      ${ui.panelHeadHtml({
        eyebrow: 'Formato binario',
        title: 'Esquema de registro',
        titleId: 'cfg-schema-title',
        sub: 'Campos de la cabecera común y de la carga útil según el tipo de registro.',
        actions: formatoChips ? `<div class="level-list">${formatoChips}</div>` : ''
      })}
      ${
        schemaFields.length
          ? `<div class="table-wrap" tabindex="0" role="region" aria-label="Esquema de registro binario">
              <table class="data-table compact">
                <caption class="sr-only">Esquema de registro binario</caption>
                <thead><tr><th scope="col">Registro</th><th scope="col">Campo</th><th scope="col">Tipo</th><th scope="col">Descripción</th></tr></thead>
                <tbody>${schemaFields
                  .map(
                    (field) => `<tr><td class="cell-nowrap">${escapeHtml(field.registro || '—')}</td><td class="mono">${escapeHtml(field.campo || '—')}</td><td class="cell-nowrap mono">${escapeHtml(field.tipo || '—')}</td><td><span class="cell-summary">${escapeHtml(field.descripcion || '—')}</span></td></tr>`
                  )
                  .join('')}</tbody>
              </table>
            </div>`
          : `<p class="field-hint">${esquemaError ? `No se pudo consultar <code>/api/esquema</code>: ${escapeHtml(esquemaError)}` : 'El servidor no devolvió el esquema de registro.'}</p>`
      }
    </section>`;

    return `<div class="readonly-banner">${icon('info')}<div><strong>Vista de solo lectura.</strong> Los valores provienen del servidor en ejecución; esta interfaz no guarda ni modifica la configuración.</div></div>
      <div class="config-grid mt-16">${serverPanel}${restartPanel}</div>
      ${procedenciaPanel}
      ${paramsPanel}
      <div class="grid-2">${cuencasPanel}${nivelesPanel}</div>
      ${indicesPanel}
      ${schemaPanel}`;
  }

  views.configuracion = {
    mount(root, ctx) {
      root.innerHTML = `<div class="view">
        ${ui.viewHeadHtml({
          eyebrow: 'Parámetros del servidor',
          title: 'Configuración',
          sub: 'Valores efectivos con los que se está ejecutando el servidor AquaData LSDFMS. Vista de solo lectura.'
        })}
        <div id="cfg-content" class="stack">${configSkeletonHtml()}</div>
      </div>`;
      const content = root.querySelector('#cfg-content');

      async function load(showSkeleton) {
        if (showSkeleton) content.innerHTML = configSkeletonHtml();
        const [cfgRes, esqRes] = await Promise.allSettled([getConfig(true), getEsquema(true)]);
        if (!ctx.isCurrent()) return;
        if (cfgRes.status === 'rejected') {
          content.innerHTML = `<div class="panel">${ui.errorStateHtml('No se pudo cargar la configuración', errorMessage(cfgRes.reason, 'Error al consultar /api/config.'), [
            ui.btnHtml({ label: 'Reintentar', variant: 'btn-ghost', iconName: 'refresh', attrs: 'data-action="retry-config"' })
          ])}</div>`;
          return;
        }
        const config = cfgRes.value && typeof cfgRes.value === 'object' ? cfgRes.value : {};
        const esquema = esqRes.status === 'fulfilled' && esqRes.value ? esqRes.value : null;
        const esquemaError = esqRes.status === 'rejected' ? errorMessage(esqRes.reason, 'Error al consultar /api/esquema.') : null;
        content.innerHTML = configHtml(config, esquema, esquemaError);
      }

      ctx.delegate('[data-action="retry-config"]', () => load(true));
      ctx.setReload(() => load(false));
      load(true);
    }
  };
})();
