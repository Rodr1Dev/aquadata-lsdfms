/*
 * AquaData LSDFMS — Reusable render helpers and stateful view components
 * (badges, empty/error states, records table, history table, live operation
 * panel and compact operation banner). Every backend string is escaped.
 */
(function () {
  'use strict';

  const A = window.AquaData;
  const {
    escapeHtml,
    icon,
    opMeta,
    opStateMeta,
    indexStateMeta,
    recordTypeMeta,
    levelMeta,
    formatNumber,
    formatDateTime,
    formatDuration,
    formatDetailValue,
    formatParamValue,
    formatParams,
    computeProgress,
    clamp
  } = A;

  /* ------------------------------------------------------------------------
   * Small HTML building blocks
   * ---------------------------------------------------------------------- */
  function btnHtml(options) {
    const opts = options || {};
    const cls = `btn ${opts.variant || 'btn-soft'}${opts.size ? ` ${opts.size}` : ''}`;
    const content = `${opts.iconName ? icon(opts.iconName) : ''}<span>${escapeHtml(opts.label || '')}</span>`;
    if (opts.href) {
      return `<a class="${cls}" href="${escapeHtml(opts.href)}"${opts.attrs ? ` ${opts.attrs}` : ''}>${content}</a>`;
    }
    return `<button type="button" class="${cls}"${opts.attrs ? ` ${opts.attrs}` : ''}>${content}</button>`;
  }

  function viewHeadHtml(options) {
    const opts = options || {};
    return `<header class="view-head">
      <div class="view-head-main">
        ${opts.eyebrow ? `<p class="eyebrow">${escapeHtml(opts.eyebrow)}</p>` : ''}
        <h1 class="view-title">${escapeHtml(opts.title || '')}</h1>
        ${opts.sub ? `<p class="view-sub">${escapeHtml(opts.sub)}</p>` : ''}
      </div>
      ${opts.actions ? `<div class="view-head-actions">${opts.actions}</div>` : ''}
    </header>`;
  }

  function panelHeadHtml(options) {
    const opts = options || {};
    return `<div class="panel-head">
      <div class="panel-head-main">
        ${opts.eyebrow ? `<p class="eyebrow">${escapeHtml(opts.eyebrow)}</p>` : ''}
        <h2 class="panel-title"${opts.titleId ? ` id="${escapeHtml(opts.titleId)}"` : ''}>${escapeHtml(opts.title || '')}</h2>
        ${opts.sub ? `<p class="panel-sub">${escapeHtml(opts.sub)}</p>` : ''}
      </div>
      ${opts.actions ? `<div class="panel-actions">${opts.actions}</div>` : ''}
    </div>`;
  }

  function alertHtml(options) {
    const opts = options || {};
    const tone = opts.tone || 'info';
    const iconName = opts.iconName || (tone === 'danger' ? 'x-circle' : tone === 'warning' ? 'alert-triangle' : tone === 'success' ? 'check-circle' : 'info');
    return `<div class="alert alert-${tone}"${opts.role ? ` role="${opts.role}"` : ''}>
      ${icon(iconName)}
      <div class="alert-content">
        ${opts.title ? `<p class="alert-title">${escapeHtml(opts.title)}</p>` : ''}
        ${opts.text ? `<p class="alert-text">${opts.textHtml ? opts.text : escapeHtml(opts.text)}</p>` : ''}
        ${opts.actions ? `<div class="alert-actions">${opts.actions}</div>` : ''}
      </div>
    </div>`;
  }

  function emptyStateHtml(options) {
    const opts = options || {};
    const actions = Array.isArray(opts.actions) ? opts.actions.filter(Boolean) : [];
    return `<div class="state-box${opts.compact ? ' compact' : ''}${opts.tone ? ` is-${opts.tone}` : ''}">
      <span class="state-icon" aria-hidden="true">${icon(opts.iconName || 'wave')}</span>
      <p class="state-title">${escapeHtml(opts.title || '')}</p>
      ${opts.text ? `<p class="state-text">${opts.textHtml ? opts.text : escapeHtml(opts.text)}</p>` : ''}
      ${actions.length ? `<div class="state-actions">${actions.join('')}</div>` : ''}
    </div>`;
  }

  function errorStateHtml(title, message, actions) {
    return emptyStateHtml({
      iconName: 'x-circle',
      tone: 'error',
      title: title || 'No se pudo cargar la información',
      text: message || 'Ocurrió un error inesperado.',
      actions: actions || []
    });
  }

  function skeletonLines(widths) {
    const list = Array.isArray(widths) && widths.length ? widths : [90, 70, 45];
    return `<div class="skeleton-group" aria-hidden="true">${list
      .map((width) => `<span class="skeleton sk-line" style="width: ${clamp(width, 5, 100)}%"></span>`)
      .join('')}</div>`;
  }

  function skeletonBlock(heightPx, extraClass) {
    return `<div class="skeleton${extraClass ? ` ${extraClass}` : ''}" style="height: ${clamp(heightPx || 120, 16, 420)}px;" aria-hidden="true"></div>`;
  }

  function loadingRegionHtml(label, innerHtml) {
    return `<div class="skeleton-region" role="status" aria-live="polite">
      <span class="sr-only">${escapeHtml(label || 'Cargando…')}</span>
      ${innerHtml}
    </div>`;
  }

  function modalLoadingHtml(text) {
    return `<div class="modal-loading" role="status">
      <span class="spinner" aria-hidden="true"></span>
      <span>${escapeHtml(text || 'Cargando…')}</span>
    </div>`;
  }

  /* ------------------------------------------------------------------------
   * Badges
   * ---------------------------------------------------------------------- */
  const STATE_ICONS = { success: 'check-circle', failed: 'x-circle', cancelled: 'clock', running: 'clock', neutral: 'info' };

  function stateBadgeHtml(estado) {
    const meta = opStateMeta(estado);
    const prefix = meta.running
      ? '<span class="mini-spinner" aria-hidden="true"></span>'
      : icon(STATE_ICONS[meta.tone] || 'info');
    return `<span class="badge ${meta.cls}">${prefix}${escapeHtml(meta.label)}</span>`;
  }

  function typeBadgeHtml(tipo) {
    const meta = recordTypeMeta(tipo);
    return `<span class="badge ${meta.cls}">${icon(meta.icon)}${escapeHtml(meta.label)}</span>`;
  }

  function levelBadgeHtml(nivel, nivelNombre) {
    const meta = levelMeta(nivel, nivelNombre);
    if (!meta) return '<span class="muted">—</span>';
    return `<span class="badge ${meta.cls}">${escapeHtml(meta.label)}</span>`;
  }

  function indexBadgeHtml(index) {
    const meta = indexStateMeta(index);
    const iconName = meta.key === 'ready' ? 'check-circle' : meta.key === 'stale' ? 'alert-triangle' : 'layers';
    return `<span class="badge ${meta.cls}">${icon(iconName)}${escapeHtml(meta.label)}</span>`;
  }

  function marcaBadgeHtml(marca, marcaCodigo) {
    const key = String(marca || '').trim().toUpperCase();
    if (key === 'ELIMINADO' || marcaCodigo === 1) return '<span class="badge badge-neutral">Eliminado</span>';
    if (key === 'ACTIVO' || marcaCodigo === 0) return '<span class="badge badge-success">Activo</span>';
    return `<span class="badge badge-neutral">${escapeHtml(marca || '—')}</span>`;
  }

  function indexLabel(campo) {
    const info = A.FIELD_INFO[String(campo || '').toLowerCase()];
    return info ? info.label : String(campo || '—');
  }

  /* ------------------------------------------------------------------------
   * Record table with expandable detail rows
   * ---------------------------------------------------------------------- */
  function textOrDash(value) {
    return value === null || value === undefined || value === '' ? '—' : String(value);
  }

  function recordRowsHtml(record, index, prefix) {
    const safeId = textOrDash(record.id === null || record.id === undefined ? `#${index + 1}` : record.id);
    const detailId = `det-${prefix}-${index}`;
    const ubicacion = record.ubicacion && typeof record.ubicacion === 'object' ? record.ubicacion : null;
    let archivoNombre = '—';
    let offsetText = null;
    if (ubicacion) {
      if (ubicacion.archivoNombre) archivoNombre = String(ubicacion.archivoNombre);
      else if (ubicacion.archivo !== null && ubicacion.archivo !== undefined) archivoNombre = `F${String(ubicacion.archivo).padStart(3, '0')}.dat`;
      if (ubicacion.offset !== null && ubicacion.offset !== undefined) offsetText = formatNumber(ubicacion.offset);
    }
    const ubicacionHtml = ubicacion
      ? `<span class="mono">${escapeHtml(archivoNombre)}</span>${offsetText !== null ? `<span class="cell-sub">offset ${escapeHtml(offsetText)}</span>` : ''}`
      : '<span class="muted">—</span>';

    const detalle = record.detalle && typeof record.detalle === 'object' && !Array.isArray(record.detalle) ? record.detalle : null;
    const detailKeys = detalle ? Object.keys(detalle) : [];
    const detailHtml = detailKeys.length
      ? `<dl class="detail-grid">${detailKeys
          .map((key) => {
            const label = A.DETAIL_LABELS[key] || key;
            return `<div><dt>${escapeHtml(label)}</dt><dd>${escapeHtml(formatDetailValue(detalle[key]))}</dd></div>`;
          })
          .join('')}</dl>`
      : '<p class="detail-empty">Sin detalle disponible para este registro.</p>';

    const tipoText = `${textOrDash(record.tipo)}${record.tipoCodigo !== null && record.tipoCodigo !== undefined ? ` (código ${record.tipoCodigo})` : ''}`;
    const marcaText = `${textOrDash(record.marca)}${record.marcaCodigo !== null && record.marcaCodigo !== undefined ? ` (código ${record.marcaCodigo})` : ''}`;
    const lengthText = record.longitud !== null && record.longitud !== undefined ? `${formatNumber(record.longitud)} bytes` : '—';
    const codesText = `Estación ${formatParamValue(record.estacion)} · Parámetro ${formatParamValue(record.parametro)} · Cuenca ${formatParamValue(record.cuenca)}`;
    const metaPairs = [
      ['ID', formatParamValue(record.id)],
      ['Tipo', tipoText],
      ['Marca', marcaText],
      ['Timestamp', formatDateTime(record.timestamp)],
      ['Longitud', lengthText],
      ['Ubicación', ubicacion ? `${archivoNombre}${offsetText !== null ? ` · offset ${offsetText}` : ''}` : '—'],
      ['Códigos', codesText]
    ];

    return `<tr class="rec-row">
      <td class="col-toggle">
        <button type="button" class="icon-btn toggle-btn" data-record-toggle data-record-id="${escapeHtml(safeId)}" aria-expanded="false" aria-controls="${escapeHtml(detailId)}" aria-label="Ver detalle del registro ${escapeHtml(safeId)}">${icon('chevron-right')}</button>
      </td>
      <td><span class="cell-id"><span class="mono strong">${escapeHtml(safeId)}</span>${marcaBadgeHtml(record.marca, record.marcaCodigo)}</span></td>
      <td>${typeBadgeHtml(record.tipo)}</td>
      <td class="cell-date">${escapeHtml(formatDateTime(record.fecha))}</td>
      <td><span class="cell-wrap">${escapeHtml(textOrDash(record.estacionNombre !== undefined && record.estacionNombre !== null ? record.estacionNombre : record.estacion))}</span></td>
      <td>${escapeHtml(textOrDash(record.parametroNombre !== undefined && record.parametroNombre !== null ? record.parametroNombre : record.parametro))}</td>
      <td>${escapeHtml(textOrDash(record.cuencaNombre !== undefined && record.cuencaNombre !== null ? record.cuencaNombre : record.cuenca))}</td>
      <td>${levelBadgeHtml(record.nivel, record.nivelNombre)}</td>
      <td><span class="cell-summary">${escapeHtml(textOrDash(record.resumen))}</span></td>
      <td>${ubicacionHtml}</td>
    </tr>
    <tr class="rec-detail" id="${escapeHtml(detailId)}" hidden>
      <td colspan="10">
        <div class="detail-wrap">
          <div class="detail-section">
            <p class="detail-title">Detalle del registro</p>
            ${detailHtml}
          </div>
          <div class="detail-section">
            <p class="detail-title">Ubicación y metadatos</p>
            <dl class="detail-grid">${metaPairs
              .map((pair) => `<div><dt>${escapeHtml(pair[0])}</dt><dd>${escapeHtml(pair[1])}</dd></div>`)
              .join('')}</dl>
          </div>
        </div>
      </td>
    </tr>`;
  }

  function renderRecordsTable(registros, options) {
    const opts = options || {};
    const records = Array.isArray(registros) ? registros : [];
    const prefix = String(opts.prefix || 'rec').replace(/[^a-zA-Z0-9_-]/g, '') || 'rec';
    const caption = opts.caption || 'Registros activos';
    if (!records.length) return '';
    const body = records.map((record, index) => recordRowsHtml(record && typeof record === 'object' ? record : {}, index, prefix)).join('');
    return `<div class="table-wrap table-records" tabindex="0" role="region" aria-label="${escapeHtml(caption)}">
      <table class="data-table rec-table">
        <caption class="sr-only">${escapeHtml(caption)}</caption>
        <thead>
          <tr>
            <th scope="col" class="col-toggle"><span class="sr-only">Detalle</span></th>
            <th scope="col">ID / estado</th>
            <th scope="col">Tipo</th>
            <th scope="col">Fecha</th>
            <th scope="col">Estación</th>
            <th scope="col">Parámetro</th>
            <th scope="col">Cuenca</th>
            <th scope="col">Nivel</th>
            <th scope="col">Resumen</th>
            <th scope="col">Ubicación</th>
          </tr>
        </thead>
        <tbody>${body}</tbody>
      </table>
    </div>`;
  }

  /* ------------------------------------------------------------------------
   * Operation history table
   * ---------------------------------------------------------------------- */
  function renderHistoryTable(operaciones, options) {
    const opts = options || {};
    const rows = Array.isArray(operaciones) ? operaciones : [];
    if (!rows.length) return '';
    const caption = opts.caption || 'Historial de operaciones';
    const body = rows
      .map((operation) => {
        const op = operation && typeof operation === 'object' ? operation : {};
        const meta = opMeta(op.tipo);
        const summary = op.resumen ? `<span class="cell-summary">${escapeHtml(op.resumen)}</span>` : '<span class="muted">—</span>';
        const metrics =
          op.metricas && typeof op.metricas === 'object' && Object.keys(op.metricas).length
            ? `<span class="cell-sub mono">${escapeHtml(formatParams(op.metricas))}</span>`
            : '';
        const error = op.error ? `<span class="text-danger break">${escapeHtml(op.error)}</span>` : '<span class="muted">—</span>';
        return `<tr data-op-id="${escapeHtml(op.id || '')}">
          <td class="cell-date">${escapeHtml(formatDateTime(op.fecha))}</td>
          <td><span class="strong nowrap">${escapeHtml(meta.label)}</span>${meta.title ? `<span class="cell-sub">${escapeHtml(meta.title)}</span>` : ''}</td>
          <td>${stateBadgeHtml(op.estado)}</td>
          <td class="num cell-nowrap">${escapeHtml(formatDuration(op.duracionMs))}</td>
          <td class="cell-params mono">${escapeHtml(formatParams(op.parametros))}</td>
          <td>${summary}${metrics}</td>
          <td class="cell-wrap">${error}</td>
        </tr>`;
      })
      .join('');
    return `<div class="table-wrap" tabindex="0" role="region" aria-label="${escapeHtml(caption)}">
      <table class="data-table history-table${opts.compact ? ' compact' : ''}">
        <caption class="sr-only">${escapeHtml(caption)}</caption>
        <thead>
          <tr>
            <th scope="col">Fecha</th>
            <th scope="col">Tipo</th>
            <th scope="col">Estado</th>
            <th scope="col" class="num">Duración</th>
            <th scope="col">Parámetros</th>
            <th scope="col">Resumen</th>
            <th scope="col">Error</th>
          </tr>
        </thead>
        <tbody>${body}</tbody>
      </table>
    </div>`;
  }

  /* ------------------------------------------------------------------------
   * Live operation panel (progress, stage, duration, logs)
   * ---------------------------------------------------------------------- */
  const LIVE_PANEL_TONES = ['is-running', 'is-success', 'is-failed', 'is-cancelled'];

  function livePanelTemplate() {
    return `<div class="live-inner">
      <div class="live-head">
        <div class="live-head-main">
          <p class="eyebrow live-kicker" data-ref="kicker"></p>
          <h2 class="live-title"><span data-ref="opLabel"></span> <span class="live-title-sub" data-ref="opTitle"></span></h2>
          <p class="live-sub"><span class="mono" data-ref="opId"></span><span data-ref="opExtra"></span></p>
        </div>
        <div class="live-head-side">
          <span class="badge" data-ref="stateBadge"></span>
          <span class="live-duration" data-ref="duration"></span>
        </div>
      </div>
      <div class="live-progress">
        <div class="live-progress-top">
          <span class="live-stage" data-ref="stage"></span>
          <span class="live-count mono" data-ref="count"></span>
        </div>
        <div class="progress" role="progressbar" aria-label="Progreso de la operación" aria-valuemin="0" aria-valuemax="100" data-ref="progress">
          <div class="progress-bar" data-ref="progressBar"></div>
        </div>
      </div>
      <div class="live-times">
        <span><span class="live-meta-label">Inicio</span><span data-ref="inicio"></span></span>
        <span><span class="live-meta-label">Fin</span><span data-ref="fin"></span></span>
        <span><span class="live-meta-label">Duración</span><span data-ref="duracionMeta"></span></span>
      </div>
      <div class="live-result" data-ref="result" hidden></div>
      <div class="live-logs-head"><span>Registro de actividad</span><span class="mono" data-ref="logCount"></span></div>
      <pre class="log-view" data-ref="logs" tabindex="0" aria-label="Registro de actividad de la operación" data-placeholder="Sin líneas de registro todavía."></pre>
    </div>`;
  }

  function createLivePanel(root) {
    let currentKey = null;
    let refs = null;
    const panel = root.closest ? root.closest('.live-panel') || root : root;

    function resetPanelTone(tone) {
      if (!panel || !panel.classList) return;
      LIVE_PANEL_TONES.forEach((cls) => panel.classList.remove(cls));
      if (tone) panel.classList.add(`is-${tone}`);
    }

    function showEmpty() {
      currentKey = null;
      refs = null;
      resetPanelTone(null);
      root.innerHTML = `<div class="live-empty">
        <span class="live-empty-icon" aria-hidden="true">${icon('wave')}</span>
        <div>
          <p class="live-empty-title">Sin operaciones registradas</p>
          <p>Aún no hay ninguna operación. Cuando lances una, verás aquí su progreso real, su etapa y los registros emitidos por el backend.</p>
        </div>
      </div>`;
    }

    function update(state) {
      const detalle = state && state.detalle && typeof state.detalle === 'object' ? state.detalle : null;
      const active = Boolean(state && state.active);
      if (!detalle) {
        if (currentKey !== '__empty__' || !root.querySelector('.live-empty')) showEmpty();
        currentKey = '__empty__';
        return;
      }

      const key = String(detalle.id || `${detalle.tipo || 'op'}|${detalle.inicio || ''}`);
      if (!refs || currentKey !== key) {
        currentKey = key;
        root.innerHTML = livePanelTemplate();
        refs = {};
        root.querySelectorAll('[data-ref]').forEach((el) => {
          refs[el.getAttribute('data-ref')] = el;
        });
      }

      const meta = opMeta(detalle.tipo);
      const stateMeta = opStateMeta(detalle.estado || (active ? 'EJECUTANDO' : ''));
      resetPanelTone(stateMeta.tone === 'neutral' ? null : stateMeta.tone);

      refs.kicker.textContent = active ? 'Operación en ejecución' : 'Última operación';
      refs.opLabel.textContent = meta.label;
      refs.opTitle.textContent = meta.title ? `· ${meta.title}` : '';
      refs.opId.textContent = detalle.id ? String(detalle.id) : 'Sin identificador';
      const paramsText = formatParams(detalle.parametros);
      refs.opExtra.textContent = ` · ${paramsText === '—' ? 'Sin parámetros' : `Parámetros: ${paramsText}`}`;

      refs.stateBadge.className = `badge ${stateMeta.cls}`;
      refs.stateBadge.innerHTML = `${stateMeta.running ? '<span class="mini-spinner" aria-hidden="true"></span>' : ''}${escapeHtml(stateMeta.label)}`;
      refs.stateBadge.setAttribute('data-state', stateMeta.key);

      const progress = computeProgress(detalle);
      const track = refs.progress;
      track.classList.remove('is-indeterminate', 'is-success', 'is-danger', 'is-warning');
      if (stateMeta.tone === 'success') track.classList.add('is-success');
      else if (stateMeta.tone === 'failed') track.classList.add('is-danger');
      else if (stateMeta.tone === 'cancelled') track.classList.add('is-warning');

      if (progress.known) {
        refs.progressBar.style.width = `${progress.pct}%`;
        track.setAttribute('aria-valuenow', String(progress.pct));
        track.setAttribute('aria-valuetext', `${progress.pct} %`);
      } else {
        refs.progressBar.style.width = '';
        track.classList.add('is-indeterminate');
        track.removeAttribute('aria-valuenow');
        track.setAttribute('aria-valuetext', active ? 'Procesando' : 'Sin progreso informado');
      }

      if (progress.done !== null && progress.total !== null) {
        refs.count.textContent = `${formatNumber(progress.done)} / ${formatNumber(progress.total)} tareas · ${progress.pct} %`;
      } else if (progress.known) {
        refs.count.textContent = `${progress.pct} %`;
      } else {
        refs.count.textContent = active ? 'Procesando' : stateMeta.label;
      }

      if (detalle.etapa) refs.stage.textContent = String(detalle.etapa);
      else if (active) refs.stage.textContent = 'Procesando';
      else refs.stage.textContent = stateMeta.label === 'Completado' ? 'Operación finalizada' : 'Sin etapa informada';

      refs.inicio.textContent = formatDateTime(detalle.inicio);
      refs.fin.textContent = detalle.fin ? formatDateTime(detalle.fin) : active ? 'En curso' : '—';
      const durationText = formatDuration(detalle.duracionMs);
      refs.duracionMeta.textContent = durationText;
      refs.duration.textContent = detalle.duracionMs === null || detalle.duracionMs === undefined ? '' : `Duración: ${durationText}`;

      let resultHtml = '';
      if (detalle.error) {
        resultHtml = `<div class="alert alert-danger">${icon('x-circle')}<div class="alert-content"><p class="alert-title">La operación falló</p><p class="alert-text">${escapeHtml(detalle.error)}</p></div></div>`;
      } else if (stateMeta.tone === 'cancelled') {
        resultHtml = `<div class="alert alert-warning">${icon('alert-triangle')}<div class="alert-content"><p class="alert-title">Operación cancelada</p><p class="alert-text">${escapeHtml(detalle.resumen || 'La operación fue cancelada antes de completarse.')}</p></div></div>`;
      } else if (detalle.resumen) {
        const success = stateMeta.tone === 'success';
        resultHtml = `<div class="alert ${success ? 'alert-success' : 'alert-neutral'}">${icon(success ? 'check-circle' : 'info')}<div class="alert-content"><p class="alert-title">${escapeHtml(success ? 'Operación completada' : 'Resumen')}</p><p class="alert-text">${escapeHtml(detalle.resumen)}</p></div></div>`;
      }
      if (resultHtml) {
        refs.result.innerHTML = resultHtml;
        refs.result.hidden = false;
      } else {
        refs.result.hidden = true;
        refs.result.innerHTML = '';
      }

      const lines = (Array.isArray(detalle.logs) ? detalle.logs : []).map((line) => String(line));
      const logsText = lines.join('\n');
      const logsEl = refs.logs;
      const sameOperation = logsEl.getAttribute('data-op-key') === key;
      const nearBottom = !sameOperation || logsEl.scrollHeight - logsEl.scrollTop - logsEl.clientHeight < 48;
      if (!sameOperation || logsEl.textContent !== logsText) {
        logsEl.textContent = logsText;
        logsEl.setAttribute('data-op-key', key);
        if (nearBottom) logsEl.scrollTop = logsEl.scrollHeight;
      }
      refs.logCount.textContent = `${formatNumber(lines.length)} ${lines.length === 1 ? 'línea' : 'líneas'}`;
    }

    return { update };
  }

  /* ------------------------------------------------------------------------
   * Compact live banner for secondary views
   * ---------------------------------------------------------------------- */
  function createOpBanner(host) {
    if (!host) return { update() {} };
    function update(state) {
      const detalle = state && state.detalle && typeof state.detalle === 'object' ? state.detalle : null;
      const active = Boolean(state && state.active);
      if (!active || !detalle) {
        if (host.innerHTML !== '') host.innerHTML = '';
        return;
      }
      const meta = opMeta(detalle.tipo);
      const progress = computeProgress(detalle);
      const stage = detalle.etapa ? String(detalle.etapa) : 'Procesando';
      const countText =
        progress.done !== null && progress.total !== null
          ? `${formatNumber(progress.done)} / ${formatNumber(progress.total)} tareas`
          : progress.known
            ? `${progress.pct} %`
            : 'Procesando';
      const html = `<div class="op-banner">
        <span class="op-banner-icon" aria-hidden="true"><span class="mini-spinner"></span></span>
        <div class="op-banner-main">
          <span class="op-banner-text"><strong>${escapeHtml(meta.label)}</strong> en ejecución</span>
          <span class="op-banner-sub">${escapeHtml(stage)}</span>
        </div>
        <div class="op-banner-progress">
          <div class="progress${progress.known ? '' : ' is-indeterminate'}" role="progressbar" aria-label="Progreso de ${escapeHtml(meta.label)}" aria-valuemin="0" aria-valuemax="100" ${
            progress.known ? `aria-valuenow="${progress.pct}" aria-valuetext="${progress.pct} %"` : 'aria-valuetext="Procesando"'
          }>
            <div class="progress-bar"${progress.known ? ` style="width: ${progress.pct}%"` : ''}></div>
          </div>
          <span class="op-banner-count mono">${escapeHtml(countText)}</span>
        </div>
      </div>`;
      if (host.innerHTML !== html) host.innerHTML = html;
    }
    return { update };
  }

  Object.assign(A, {
    ui: {
      btnHtml,
      viewHeadHtml,
      panelHeadHtml,
      alertHtml,
      emptyStateHtml,
      errorStateHtml,
      skeletonLines,
      skeletonBlock,
      loadingRegionHtml,
      modalLoadingHtml,
      stateBadgeHtml,
      typeBadgeHtml,
      levelBadgeHtml,
      indexBadgeHtml,
      marcaBadgeHtml,
      indexLabel,
      renderRecordsTable,
      renderHistoryTable,
      createLivePanel,
      createOpBanner
    }
  });
})();
