/*
 * AquaData LSDFMS — Application shell
 * Hash router, sidebar navigation, status pill, manual refresh, mobile
 * drawer, global record-detail toggles and operation completion handling.
 */
(function () {
  'use strict';

  const A = window.AquaData;
  const { api, tracker, views, store, toast, opMeta, formatDateTime, formatClock, formatDuration, ui } = A;

  const ROUTES = [
    { key: 'inicio', label: 'Inicio', view: views.inicio },
    { key: 'mediciones', label: 'Mediciones', view: views.mediciones },
    { key: 'puntos', label: 'Puntos de muestreo', view: views.puntos },
    { key: 'archivos', label: 'Archivos', view: views.archivos },
    { key: 'indices', label: 'Índices', view: views.indices },
    { key: 'procesamiento', label: 'Procesamiento', view: views.procesamiento },
    { key: 'monitoreo', label: 'Monitoreo', view: views.monitoreo },
    { key: 'reportes', label: 'Reportes e historial', view: views.reportes },
    { key: 'configuracion', label: 'Configuración', view: views.configuracion }
  ];
  const DEFAULT_ROUTE = 'inicio';

  const dom = {};
  let current = null;
  let routeToken = 0;
  let refreshing = false;

  function cacheDom() {
    dom.sidebar = document.getElementById('sidebar');
    dom.overlay = document.getElementById('sidebar-overlay');
    dom.menuToggle = document.getElementById('menu-toggle');
    dom.sidebarClose = document.getElementById('sidebar-close');
    dom.crumb = document.getElementById('crumb-current');
    dom.statusPill = document.getElementById('status-pill');
    dom.statusText = document.getElementById('status-text');
    dom.statusDetail = document.getElementById('status-detail');
    dom.refreshBtn = document.getElementById('refresh-btn');
    dom.viewRoot = document.getElementById('view-root');
    dom.mainContent = document.getElementById('contenido');
    dom.navLinks = Array.from(document.querySelectorAll('.nav-link[data-route]'));
  }

  /* ------------------------------------------------------------------------
   * Header status pill (/api/estado + /api/operacion)
   * ---------------------------------------------------------------------- */
  function computePill() {
    const snap = tracker.snapshot();
    const repo = store.estado && store.estado.repositorio ? store.estado.repositorio : null;

    if (snap.active) {
      const meta = opMeta(snap.detalle && snap.detalle.tipo);
      if (snap.error && !snap.isPolling) {
        return { cls: 'is-error', text: 'Error', detail: '· operación en curso', title: snap.error };
      }
      return {
        cls: 'is-running',
        text: 'Operación en ejecución',
        detail: `· ${meta.label}`,
        title: snap.error ? `Último error de consulta: ${snap.error}` : `Operación ${meta.label} en curso`
      };
    }
    if (store.estadoError) {
      return { cls: 'is-error', text: 'Error', detail: '', title: store.estadoError };
    }
    if (!store.estadoLoaded) {
      return { cls: 'is-loading', text: 'Verificando…', detail: '', title: 'Consultando el estado del servidor' };
    }
    if (repo && repo.existe) {
      const time = formatClock(repo.actualizado);
      return {
        cls: 'is-ok',
        text: 'Actualizado',
        detail: time ? `· ${time}` : '',
        title: `Repositorio actualizado${repo.actualizado ? `: ${formatDateTime(repo.actualizado)}` : ''}`
      };
    }
    return { cls: 'is-empty', text: 'Sin datos', detail: '', title: 'El repositorio de datos aún no existe' };
  }

  function updateStatusPill() {
    if (!dom.statusPill) return;
    const pill = computePill();
    dom.statusPill.className = `status-pill ${pill.cls}`;
    dom.statusText.textContent = pill.text;
    dom.statusDetail.textContent = pill.detail || '';
    dom.statusDetail.hidden = !pill.detail;
    dom.statusPill.title = pill.title || '';
  }

  async function loadEstado() {
    try {
      const estado = await api('estado');
      store.estado = estado && typeof estado === 'object' ? estado : null;
      store.estadoError = null;
      store.estadoLoaded = true;
      updateStatusPill();
      return Boolean(store.estado);
    } catch (error) {
      store.estadoError = error && error.message ? error.message : 'No se pudo consultar /api/estado.';
      store.estadoLoaded = true;
      updateStatusPill();
      return false;
    }
  }

  /* ------------------------------------------------------------------------
   * Operation tracking events (toast + refresh after completion)
   * ---------------------------------------------------------------------- */
  function onTrackerEvent(event) {
    updateStatusPill();
    if (!event || !event.finished) return;
    const detalle = event.finished;
    const meta = opMeta(detalle.tipo);
    const stateKey = String(detalle.estado || '').trim().toUpperCase();
    const durationSuffix = detalle.duracionMs !== null && detalle.duracionMs !== undefined ? ` en ${formatDuration(detalle.duracionMs)}` : '';

    if (stateKey === 'COMPLETADO') {
      toast(`${meta.label} completado${durationSuffix}.`, 'success');
    } else if (stateKey === 'FALLIDO') {
      toast(`${meta.label} falló: ${detalle.error || 'revisa el detalle de la operación.'}`, 'error', { title: 'Operación fallida' });
    } else if (stateKey === 'CANCELADO' || stateKey === 'CANCELADA') {
      toast(`${meta.label} fue cancelado.`, 'warning');
    } else {
      toast(`${meta.label} finalizó.`, 'info');
    }

    loadEstado();
    if (current) {
      Promise.resolve()
        .then(() => current.reload())
        .catch(() => {});
    }
  }

  /* ------------------------------------------------------------------------
   * Hash router
   * ---------------------------------------------------------------------- */
  function parseHash() {
    const raw = window.location.hash.replace(/^#\/?/, '');
    const queryIndex = raw.indexOf('?');
    const pathPart = queryIndex >= 0 ? raw.slice(0, queryIndex) : raw;
    const queryPart = queryIndex >= 0 ? raw.slice(queryIndex + 1) : '';
    const key = pathPart.split('/')[0].trim().toLowerCase();
    const route = ROUTES.find((item) => item.key === key) || null;
    return { route, query: new URLSearchParams(queryPart) };
  }

  function setActiveRoute(route) {
    dom.navLinks.forEach((link) => {
      const active = link.getAttribute('data-route') === route.key;
      link.classList.toggle('is-active', active);
      if (active) link.setAttribute('aria-current', 'page');
      else link.removeAttribute('aria-current');
    });
    document.title = `${route.label} · AquaData LSDFMS`;
    if (dom.crumb) dom.crumb.textContent = route.label;
  }

  function createContext(route, query, token) {
    const cleanups = [];
    let reloadFn = null;
    const ctx = {
      route: route.key,
      query,
      isCurrent: () => Boolean(current) && current.token === token && current.route.key === route.key,
      onCleanup(fn) {
        if (typeof fn === 'function') cleanups.push(fn);
      },
      listen(target, type, handler, options) {
        if (!target) return;
        target.addEventListener(type, handler, options);
        cleanups.push(() => target.removeEventListener(type, handler, options));
      },
      delegate(selector, handler, type) {
        const eventType = type || 'click';
        const listener = (event) => {
          const target = event.target instanceof Element ? event.target.closest(selector) : null;
          if (target && dom.viewRoot.contains(target)) handler(event, target);
        };
        dom.viewRoot.addEventListener(eventType, listener);
        cleanups.push(() => dom.viewRoot.removeEventListener(eventType, listener));
      },
      onTracker(fn) {
        const unsubscribe = tracker.subscribe(fn);
        cleanups.push(unsubscribe);
      },
      setReload(fn) {
        reloadFn = typeof fn === 'function' ? fn : null;
      }
    };
    return {
      ctx,
      cleanup() {
        cleanups
          .splice(0)
          .reverse()
          .forEach((fn) => {
            try {
              fn();
            } catch (error) {
              console.error('View cleanup failed', error);
            }
          });
      },
      reload() {
        if (!reloadFn) return Promise.resolve();
        return Promise.resolve().then(() => reloadFn());
      }
    };
  }

  function mountRoute(route, query) {
    if (current) current.cleanup();
    closeSidebar();
    const token = ++routeToken;
    dom.viewRoot.innerHTML = '';
    const handle = createContext(route, query, token);
    current = {
      token,
      route,
      cleanup: handle.cleanup,
      reload: () => {
        if (!current || current.token !== token) return Promise.resolve();
        return handle.reload();
      }
    };
    setActiveRoute(route);
    window.scrollTo({ top: 0, left: 0, behavior: 'auto' });
    if (dom.mainContent) {
      try {
        dom.mainContent.focus({ preventScroll: true });
      } catch (error) {
        dom.mainContent.focus();
      }
    }
    Promise.resolve()
      .then(() => route.view.mount(dom.viewRoot, handle.ctx))
      .catch((error) => {
        if (!current || current.token !== token) return;
        console.error('View mount failed', error);
        const message = error && error.message ? error.message : 'Error inesperado al renderizar la vista.';
        dom.viewRoot.innerHTML = `<div class="view"><div class="panel">${ui.errorStateHtml('No se pudo mostrar esta sección', `${message} Pulsa Actualizar para reintentar.`)}</div></div>`;
      });
  }

  function onRouteChange() {
    const parsed = parseHash();
    if (!parsed.route) {
      const target = `#/${DEFAULT_ROUTE}`;
      if (window.location.hash !== target) {
        try {
          window.history.replaceState(null, '', `${window.location.pathname}${window.location.search}${target}`);
        } catch (error) {
          window.location.hash = target;
          return;
        }
      }
      mountRoute(ROUTES[0], new URLSearchParams());
      return;
    }
    mountRoute(parsed.route, parsed.query);
  }

  /* ------------------------------------------------------------------------
   * Manual refresh
   * ---------------------------------------------------------------------- */
  async function refreshAll() {
    if (refreshing) return;
    refreshing = true;
    if (dom.refreshBtn) {
      dom.refreshBtn.disabled = true;
      dom.refreshBtn.classList.add('is-spinning');
      dom.refreshBtn.setAttribute('aria-busy', 'true');
    }
    const viewPromise = current
      ? Promise.resolve()
          .then(() => current.reload())
          .catch(() => {})
      : Promise.resolve();
    const [estadoOk, trackerOk] = await Promise.all([loadEstado(), tracker.refresh(), viewPromise]);
    refreshing = false;
    if (dom.refreshBtn) {
      dom.refreshBtn.disabled = false;
      dom.refreshBtn.classList.remove('is-spinning');
      dom.refreshBtn.removeAttribute('aria-busy');
    }
    if (estadoOk && trackerOk) {
      toast('Datos actualizados.', 'success', { duration: 2600 });
    } else {
      toast('No se pudo actualizar todo el panel. Verifica que el backend esté en ejecución.', 'error', { title: 'Error de conexión' });
    }
  }

  /* ------------------------------------------------------------------------
   * Mobile navigation drawer
   * ---------------------------------------------------------------------- */
  function isDrawerMode() {
    return window.matchMedia('(max-width: 1024px)').matches;
  }

  function openSidebar() {
    if (!dom.sidebar) return;
    dom.sidebar.classList.add('is-open');
    if (dom.overlay) dom.overlay.classList.add('is-visible');
    if (dom.menuToggle) dom.menuToggle.setAttribute('aria-expanded', 'true');
    document.body.classList.add('drawer-open');
    const firstLink = dom.sidebar.querySelector('.nav-link');
    if (firstLink) {
      try {
        firstLink.focus({ preventScroll: true });
      } catch (error) {
        firstLink.focus();
      }
    }
  }

  function closeSidebar(options) {
    const opts = options || {};
    if (!dom.sidebar) return;
    const wasOpen = dom.sidebar.classList.contains('is-open');
    dom.sidebar.classList.remove('is-open');
    if (dom.overlay) dom.overlay.classList.remove('is-visible');
    if (dom.menuToggle) dom.menuToggle.setAttribute('aria-expanded', 'false');
    document.body.classList.remove('drawer-open');
    if (wasOpen && opts.restoreFocus && dom.menuToggle) {
      try {
        dom.menuToggle.focus({ preventScroll: true });
      } catch (error) {
        dom.menuToggle.focus();
      }
    }
  }

  /* ------------------------------------------------------------------------
   * Global bindings
   * ---------------------------------------------------------------------- */
  function bindShell() {
    // The skip link must move focus without changing location.hash, which is owned by the router.
    const skipLink = document.querySelector('.skip-link');
    if (skipLink && dom.mainContent) {
      skipLink.addEventListener('click', (event) => {
        event.preventDefault();
        try {
          dom.mainContent.focus({ preventScroll: true });
        } catch (error) {
          dom.mainContent.focus();
        }
      });
    }
    if (dom.menuToggle) {
      dom.menuToggle.addEventListener('click', () => {
        if (dom.sidebar && dom.sidebar.classList.contains('is-open')) closeSidebar({ restoreFocus: true });
        else openSidebar();
      });
    }
    if (dom.sidebarClose) dom.sidebarClose.addEventListener('click', () => closeSidebar({ restoreFocus: true }));
    if (dom.overlay) dom.overlay.addEventListener('click', () => closeSidebar({ restoreFocus: true }));
    if (dom.refreshBtn) dom.refreshBtn.addEventListener('click', refreshAll);

    dom.navLinks.forEach((link) => {
      link.addEventListener('click', () => {
        if (isDrawerMode()) closeSidebar();
      });
    });

    document.addEventListener('keydown', (event) => {
      if (event.key !== 'Escape') return;
      if (A.modalManager.current) return; // Modal handles its own Escape and focus trap.
      if (dom.sidebar && dom.sidebar.classList.contains('is-open')) {
        event.preventDefault();
        closeSidebar({ restoreFocus: true });
      }
    });

    // Expandable record detail rows (shared by Mediciones, Archivos modal, etc.)
    document.addEventListener('click', (event) => {
      const toggle = event.target instanceof Element ? event.target.closest('[data-record-toggle]') : null;
      if (!toggle) return;
      const controlsId = toggle.getAttribute('aria-controls');
      const detailRow = controlsId ? document.getElementById(controlsId) : null;
      if (!detailRow) return;
      const expanded = toggle.getAttribute('aria-expanded') === 'true';
      toggle.setAttribute('aria-expanded', String(!expanded));
      detailRow.hidden = expanded;
      const recordId = toggle.getAttribute('data-record-id') || '';
      toggle.setAttribute('aria-label', `${expanded ? 'Ver' : 'Ocultar'} detalle del registro ${recordId}`.trim());
      const recordRow = toggle.closest('tr');
      if (recordRow) recordRow.classList.toggle('is-open', !expanded);
    });

    window.addEventListener('hashchange', onRouteChange);

    const mediaQuery = window.matchMedia('(max-width: 1024px)');
    const onMediaChange = (event) => {
      if (!event.matches) closeSidebar();
    };
    if (typeof mediaQuery.addEventListener === 'function') mediaQuery.addEventListener('change', onMediaChange);
    else if (typeof mediaQuery.addListener === 'function') mediaQuery.addListener(onMediaChange);
  }

  function init() {
    cacheDom();
    bindShell();
    tracker.subscribe(onTrackerEvent);
    updateStatusPill();
    loadEstado();
    tracker.refresh();
    onRouteChange();
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();
