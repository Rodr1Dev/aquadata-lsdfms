/*
 * AquaData LSDFMS — Core module
 * Shared constants, formatting helpers, API client, toasts, modal dialogs,
 * operation polling tracker and read-through data cache.
 */
(function () {
  'use strict';

  const AquaData = (window.AquaData = window.AquaData || {});

  const API_BASE = 'api';
  const POLL_INTERVAL_MS = 700;
  const DEFAULT_TIMEOUT_MS = 20000;

  /* ------------------------------------------------------------------------
   * Domain constants
   * ---------------------------------------------------------------------- */
  const FIELDS = ['id', 'estacion', 'parametro', 'fecha', 'cuenca'];

  const FIELD_INFO = {
    id: { label: 'ID', title: 'Índice por ID', description: 'Búsqueda exacta de un registro por su identificador único.' },
    estacion: { label: 'Estación', title: 'Índice por estación', description: 'Historial de registros asociados a un punto de muestreo.' },
    parametro: { label: 'Parámetro', title: 'Índice por parámetro', description: 'Registros asociados a un parámetro o al catálogo de estaciones.' },
    fecha: { label: 'Fecha', title: 'Índice por fecha', description: 'Recorrido ordenado por rango de fechas.' },
    cuenca: { label: 'Cuenca', title: 'Índice por cuenca', description: 'Ámbito territorial: Cuenca Alta, Media o Baja.' }
  };

  const DETAIL_LABELS = {
    valor: 'Valor',
    unidad: 'Unidad',
    metodo: 'Método',
    observacion: 'Observación',
    altitud: 'Altitud (msnm)',
    latitud: 'Latitud',
    longitud: 'Longitud',
    nombre: 'Nombre',
    distrito: 'Distrito',
    descripcion: 'Descripción',
    nivel: 'Nivel',
    nivelNombre: 'Nivel',
    mensaje: 'Mensaje',
    accion: 'Acción'
  };

  const RECORD_TYPES = {
    MEDICION: { label: 'Medición', cls: 'badge-info', icon: 'droplet' },
    ESTACION: { label: 'Estación', cls: 'badge-forest', icon: 'pin' },
    ALERTA: { label: 'Alerta', cls: 'badge-orange', icon: 'bell' }
  };

  const LEVELS = {
    0: { label: 'ÓPTIMO', cls: 'badge-success' },
    1: { label: 'VIGILANCIA', cls: 'badge-warning' },
    2: { label: 'ALERTA', cls: 'badge-orange' },
    3: { label: 'EMERGENCIA', cls: 'badge-danger' }
  };

  const OP_TYPES = {
    INDEX: { key: 'INDEX', label: 'INDEX', title: 'Indexación paralela', destructive: false },
    VERIFICAR: { key: 'VERIFICAR', label: 'Verificar', title: 'Verificación de consistencia', destructive: false },
    PACK: { key: 'PACK', label: 'PACK', title: 'Compactación de archivos', destructive: true },
    PURGAR: { key: 'PURGAR', label: 'Purgar', title: 'Eliminación lógica', destructive: true },
    RECUPERAR: { key: 'RECUPERAR', label: 'Recuperar', title: 'Recuperación del repositorio', destructive: false },
    GENERAR: { key: 'GENERAR', label: 'Generar', title: 'Generación de datos', destructive: true },
    BENCHMARK: { key: 'BENCHMARK', label: 'Benchmark', title: 'Benchmark paralelo', destructive: true }
  };

  const OP_ALIASES = {
    INDEXAR: 'INDEX',
    VERIFICACION: 'VERIFICAR',
    'VERIFICACIÓN': 'VERIFICAR',
    PURGA: 'PURGAR',
    GENERAR_DATOS: 'GENERAR',
    RECOVERY: 'RECUPERAR'
  };

  /* ------------------------------------------------------------------------
   * Formatting and escaping helpers
   * ---------------------------------------------------------------------- */
  const HTML_ESCAPES = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
  const numberFormatter = new Intl.NumberFormat('es-PE');
  const LIMA_TIME_ZONE = 'America/Lima';

  let limaPartsFormatter = null;
  try {
    limaPartsFormatter = new Intl.DateTimeFormat('es-PE', {
      timeZone: LIMA_TIME_ZONE,
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hourCycle: 'h23'
    });
  } catch (error) {
    limaPartsFormatter = null;
  }

  function escapeHtml(value) {
    return String(value === null || value === undefined ? '' : value).replace(/[&<>"']/g, (character) => HTML_ESCAPES[character]);
  }

  function isBlank(value) {
    return value === null || value === undefined || value === '';
  }

  function formatNumber(value, options) {
    if (isBlank(value)) return '—';
    const numeric = Number(value);
    if (!Number.isFinite(numeric)) return '—';
    return numberFormatter.format(numeric, options);
  }

  function formatDecimal(value, digits) {
    if (isBlank(value)) return '—';
    const numeric = Number(value);
    if (!Number.isFinite(numeric)) return '—';
    const places = Number.isInteger(digits) ? digits : 2;
    return numeric.toLocaleString('es-PE', { minimumFractionDigits: places, maximumFractionDigits: places });
  }

  function formatBytes(value) {
    if (isBlank(value)) return '—';
    const bytes = Number(value);
    if (!Number.isFinite(bytes) || bytes < 0) return '—';
    if (bytes < 1024) return `${numberFormatter.format(Math.round(bytes))} B`;
    const units = ['KB', 'MB', 'GB', 'TB', 'PB'];
    let size = bytes;
    let unitIndex = -1;
    do {
      size /= 1024;
      unitIndex += 1;
    } while (size >= 1024 && unitIndex < units.length - 1);
    const digits = size >= 100 ? 0 : size >= 10 ? 1 : 2;
    return `${size.toLocaleString('es-PE', { minimumFractionDigits: digits, maximumFractionDigits: digits })} ${units[unitIndex]}`;
  }

  function formatDuration(value) {
    if (isBlank(value)) return '—';
    const ms = Number(value);
    if (!Number.isFinite(ms) || ms < 0) return '—';
    if (ms < 1000) return `${numberFormatter.format(Math.round(ms))} ms`;
    const totalSeconds = ms / 1000;
    if (totalSeconds < 60) {
      const digits = totalSeconds < 10 ? 2 : 1;
      return `${totalSeconds.toLocaleString('es-PE', { minimumFractionDigits: digits, maximumFractionDigits: digits })} s`;
    }
    const totalMinutes = Math.floor(totalSeconds / 60);
    const seconds = Math.floor(totalSeconds % 60);
    if (totalMinutes < 60) return seconds > 0 ? `${totalMinutes} min ${seconds} s` : `${totalMinutes} min`;
    const hours = Math.floor(totalMinutes / 60);
    const minutes = totalMinutes % 60;
    return minutes > 0 ? `${hours} h ${minutes} min` : `${hours} h`;
  }

  function pad2(value) {
    return String(value).padStart(2, '0');
  }

  function formatDateObject(date, seconds) {
    if (limaPartsFormatter) {
      try {
        const parts = {};
        for (const part of limaPartsFormatter.formatToParts(date)) parts[part.type] = part.value;
        if (parts.year && parts.month && parts.day && parts.hour) {
          const sec = seconds && parts.second ? `:${parts.second}` : '';
          return `${parts.year}-${parts.month}-${parts.day} ${parts.hour}:${parts.minute}${sec}`;
        }
      } catch (error) {
        // Fall back to browser-local formatting below.
      }
    }
    const sec = seconds ? `:${pad2(date.getSeconds())}` : '';
    return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${pad2(date.getHours())}:${pad2(date.getMinutes())}${sec}`;
  }

  // Displays timestamps in the server's reference timezone (America/Lima, UTC-5).
  function formatDateTime(value, options) {
    const seconds = !options || options.seconds !== false;
    if (isBlank(value)) return '—';
    if (typeof value === 'number') {
      if (!Number.isFinite(value)) return '—';
      const fromEpoch = new Date(value);
      return Number.isNaN(fromEpoch.getTime()) ? '—' : formatDateObject(fromEpoch, seconds);
    }
    const text = String(value).trim();
    if (!text) return '—';
    const plain = /^(\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2})(?::(\d{2}))?$/.exec(text);
    if (plain) {
      return seconds && plain[3] ? `${plain[1]} ${plain[2]}:${plain[3]}` : `${plain[1]} ${plain[2]}`;
    }
    if (/^\d{10,16}$/.test(text)) {
      const fromEpoch = new Date(Number(text));
      if (!Number.isNaN(fromEpoch.getTime())) return formatDateObject(fromEpoch, seconds);
    }
    const parsed = new Date(text);
    if (Number.isNaN(parsed.getTime())) return text;
    return formatDateObject(parsed, seconds);
  }

  function formatClock(value) {
    const formatted = formatDateTime(value, { seconds: false });
    if (!formatted || formatted === '—') return '';
    const match = /(\d{2}:\d{2})$/.exec(formatted);
    return match ? match[1] : '';
  }

  function formatDetailValue(value) {
    if (value === null || value === undefined || value === '') return '—';
    if (typeof value === 'boolean') return value ? 'Sí' : 'No';
    if (typeof value === 'number') return Number.isFinite(value) ? numberFormatter.format(value) : String(value);
    if (typeof value === 'object') {
      try {
        return JSON.stringify(value);
      } catch (error) {
        return String(value);
      }
    }
    return String(value);
  }

  function formatParamValue(value) {
    if (value === null || value === undefined || value === '') return '—';
    if (Array.isArray(value)) return value.map((item) => formatParamValue(item)).join(', ');
    if (typeof value === 'number') return Number.isFinite(value) ? numberFormatter.format(value) : String(value);
    if (typeof value === 'boolean') return value ? 'sí' : 'no';
    if (typeof value === 'object') {
      try {
        return JSON.stringify(value);
      } catch (error) {
        return String(value);
      }
    }
    return String(value);
  }

  function formatParams(params) {
    if (!params || typeof params !== 'object' || Array.isArray(params)) return '—';
    const keys = Object.keys(params);
    if (!keys.length) return '—';
    return keys.map((key) => `${key}=${formatParamValue(params[key])}`).join(' · ');
  }

  function parseInteger(value) {
    if (value === null || value === undefined) return null;
    const text = String(value).trim();
    if (!/^-?\d+$/.test(text)) return null;
    const numeric = Number(text);
    return Number.isSafeInteger(numeric) ? numeric : null;
  }

  function clamp(value, min, max) {
    const numeric = Number(value);
    if (!Number.isFinite(numeric)) return min;
    return Math.min(max, Math.max(min, numeric));
  }

  function toFiniteNumber(value) {
    if (isBlank(value)) return null;
    const numeric = Number(value);
    return Number.isFinite(numeric) ? numeric : null;
  }

  function safeArray(value) {
    return Array.isArray(value) ? value : [];
  }

  function buildQuery(params) {
    const search = new URLSearchParams();
    Object.keys(params || {}).forEach((key) => {
      const value = params[key];
      if (value === null || value === undefined || value === '') return;
      search.set(key, String(value));
    });
    const query = search.toString();
    return query ? `?${query}` : '';
  }

  /* ------------------------------------------------------------------------
   * Domain helpers
   * ---------------------------------------------------------------------- */
  function opKey(tipo) {
    const raw = String(tipo === null || tipo === undefined ? '' : tipo).trim().toUpperCase();
    return OP_ALIASES[raw] || raw;
  }

  function opMeta(tipo) {
    const key = opKey(tipo);
    if (OP_TYPES[key]) return OP_TYPES[key];
    return { key, label: key || 'Operación', title: '', destructive: false };
  }

  function opStateMeta(estado) {
    const key = String(estado === null || estado === undefined ? '' : estado).trim().toUpperCase();
    if (key === 'EJECUTANDO') return { key, label: 'En ejecución', cls: 'badge-info', tone: 'running', running: true };
    if (key === 'COMPLETADO') return { key, label: 'Completado', cls: 'badge-success', tone: 'success', running: false };
    if (key === 'FALLIDO') return { key, label: 'Fallido', cls: 'badge-danger', tone: 'failed', running: false };
    if (key === 'CANCELADO' || key === 'CANCELADA') return { key, label: 'Cancelado', cls: 'badge-neutral', tone: 'cancelled', running: false };
    return {
      key,
      label: key ? key.charAt(0) + key.slice(1).toLowerCase() : 'Desconocido',
      cls: 'badge-neutral',
      tone: 'neutral',
      running: false
    };
  }

  function indexStateMeta(index) {
    if (!index || typeof index !== 'object') return { key: 'missing', label: 'No construido', cls: 'badge-neutral' };
    if (index.construido === false) return { key: 'missing', label: 'No construido', cls: 'badge-neutral' };
    if (index.actualizado === true) return { key: 'ready', label: 'Actualizado', cls: 'badge-success' };
    if (index.construido === undefined) return { key: 'stale', label: 'Obsoleto', cls: 'badge-warning' };
    return { key: 'stale', label: 'Obsoleto', cls: 'badge-warning' };
  }

  function recordTypeMeta(tipo) {
    const key = String(tipo || '').trim().toUpperCase();
    return RECORD_TYPES[key] || { label: key || 'Registro', cls: 'badge-neutral', icon: 'file' };
  }

  function levelMeta(nivel, nivelNombre) {
    const numeric = Number(nivel);
    if (!isBlank(nivel) && LEVELS[numeric]) {
      const meta = LEVELS[numeric];
      return { label: nivelNombre ? String(nivelNombre) : meta.label, cls: meta.cls };
    }
    if (nivelNombre) return { label: String(nivelNombre), cls: 'badge-neutral' };
    return null;
  }

  function computeProgress(detalle) {
    if (!detalle || typeof detalle !== 'object') return { known: false, pct: null, done: null, total: null };
    const total = toFiniteNumber(detalle.tareasTotal);
    const done = toFiniteNumber(detalle.tareasHechas);
    if (total !== null && total > 0 && done !== null) {
      return { known: true, pct: clamp(Math.round((done / total) * 100), 0, 100), done, total };
    }
    const rawProgress = toFiniteNumber(detalle.progreso);
    if (rawProgress !== null) {
      const fraction = rawProgress > 1 ? rawProgress / 100 : rawProgress;
      return { known: true, pct: clamp(Math.round(fraction * 100), 0, 100), done: null, total: null };
    }
    if (String(detalle.estado || '').toUpperCase() === 'COMPLETADO') {
      return { known: true, pct: 100, done: null, total: null };
    }
    return { known: false, pct: null, done: null, total: null };
  }

  /* ------------------------------------------------------------------------
   * Inline SVG icon set (no external assets)
   * ---------------------------------------------------------------------- */
  const ICONS = {
    home: '<path d="M3 10.5 12 3l9 7.5"/><path d="M5 9.5V21h14V9.5"/><path d="M9.5 21v-6h5v6"/>',
    pulse: '<path d="M3 12h4l2.5-7 5 14 2.5-7h4"/>',
    pin: '<path d="M12 21s7-5.6 7-11a7 7 0 1 0-14 0c0 5.4 7 11 7 11z"/><circle cx="12" cy="10" r="2.6"/>',
    folder: '<path d="M3.5 7.5A1.5 1.5 0 0 1 5 6h4l2 2.2h8A1.5 1.5 0 0 1 20.5 9.7v8.3A1.5 1.5 0 0 1 19 19.5H5a1.5 1.5 0 0 1-1.5-1.5z"/>',
    layers: '<path d="m12 3 9 5-9 5-9-5 9-5z"/><path d="m3 12 9 5 9-5"/><path d="m3 16 9 5 9-5"/>',
    sliders: '<path d="M4 7h8"/><path d="M17 7h3"/><circle cx="14.5" cy="7" r="2.3"/><path d="M4 17h3"/><path d="M12 17h8"/><circle cx="9.5" cy="17" r="2.3"/>',
    monitor: '<rect x="3" y="4" width="18" height="12" rx="2"/><path d="M8 20h8"/><path d="M12 16v4"/><path d="M6.5 11.5 9 9l2.5 2.5L14.5 8l3 3.5"/>',
    chart: '<path d="M4 20v-8"/><path d="M10 20V5"/><path d="M16 20v-6"/><path d="M2.5 20h19"/>',
    settings: '<circle cx="12" cy="12" r="3.2"/><path d="M19.4 15a1.7 1.7 0 0 0 .34 1.87l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.7 1.7 0 0 0-1.87-.34 1.7 1.7 0 0 0-1 1.55V21a2 2 0 1 1-4 0v-.09a1.7 1.7 0 0 0-1.1-1.55 1.7 1.7 0 0 0-1.87.34l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06A1.7 1.7 0 0 0 4.6 15a1.7 1.7 0 0 0-1.55-1H3a2 2 0 1 1 0-4h.09A1.7 1.7 0 0 0 4.64 8.9a1.7 1.7 0 0 0-.34-1.87l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06A1.7 1.7 0 0 0 9 4.54h.08A1.7 1.7 0 0 0 10.1 3V2.9a2 2 0 1 1 4 0V3a1.7 1.7 0 0 0 1 1.55 1.7 1.7 0 0 0 1.87-.34l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06A1.7 1.7 0 0 0 19.4 9v.08a1.7 1.7 0 0 0 1.55 1.02H21a2 2 0 1 1 0 4h-.09a1.7 1.7 0 0 0-1.51 1z"/>',
    refresh: '<path d="M20 11a8 8 0 0 0-14.3-4.9L4 8"/><path d="M4 4v4h4"/><path d="M4 13a8 8 0 0 0 14.3 4.9L20 16"/><path d="M20 20v-4h-4"/>',
    menu: '<path d="M4 7h16"/><path d="M4 12h16"/><path d="M4 17h16"/>',
    close: '<path d="M6 6l12 12"/><path d="M18 6 6 18"/>',
    'chevron-down': '<path d="m6 9 6 6 6-6"/>',
    'chevron-right': '<path d="m9 6 6 6-6 6"/>',
    'arrow-right': '<path d="M5 12h14"/><path d="m13 6 6 6-6 6"/>',
    search: '<circle cx="11" cy="11" r="7"/><path d="m20 20-3.2-3.2"/>',
    play: '<path d="M7 5.5v13l11-6.5-11-6.5z" fill="currentColor" stroke="none"/>',
    check: '<path d="m5 12.5 4.2 4.2L19 7"/>',
    'check-circle': '<circle cx="12" cy="12" r="9"/><path d="m8.5 12.3 2.5 2.5 4.7-5"/>',
    'alert-triangle': '<path d="M12 3.5 22 20H2L12 3.5z"/><path d="M12 9.5v4.5"/><path d="M12 17h.01"/>',
    info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v5"/><path d="M12 8h.01"/>',
    'x-circle': '<circle cx="12" cy="12" r="9"/><path d="m9 9 6 6"/><path d="m15 9-6 6"/>',
    database: '<ellipse cx="12" cy="5.5" rx="7.5" ry="3"/><path d="M4.5 5.5v6c0 1.66 3.36 3 7.5 3s7.5-1.34 7.5-3v-6"/><path d="M4.5 11.5v6c0 1.66 3.36 3 7.5 3s7.5-1.34 7.5-3v-6"/>',
    shield: '<path d="M12 3 5 6v5c0 4.4 2.9 8 7 10 4.1-2 7-5.6 7-10V6l-7-3z"/><path d="m9 12 2.2 2.2L15.3 10"/>',
    package: '<path d="M3.5 7.5h17v3h-17z"/><path d="M5.5 10.5V20h13v-9.5"/><path d="M10 14h4"/>',
    trash: '<path d="M4 7h16"/><path d="M9 7V4.5h6V7"/><path d="m6.5 7 .8 12.5h9.4L17.5 7"/><path d="M10 11v5"/><path d="M14 11v5"/>',
    sparkles: '<path d="M12 3.5 13.8 9l5.5 1.8-5.5 1.8L12 18l-1.8-5.4L4.7 10.8 10.2 9 12 3.5z"/><path d="M19 16.5v3"/><path d="M17.5 18h3"/>',
    gauge: '<path d="M4 16a8 8 0 1 1 16 0"/><path d="m12 14 4-5"/><circle cx="12" cy="15" r="1.6"/>',
    eye: '<path d="M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z"/><circle cx="12" cy="12" r="2.8"/>',
    external: '<path d="M14 4h6v6"/><path d="M20 4 11 13"/><path d="M18 14v5a1.5 1.5 0 0 1-1.5 1.5H5A1.5 1.5 0 0 1 3.5 19V7.5A1.5 1.5 0 0 1 5 6h5"/>',
    clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3.2 2"/>',
    droplet: '<path d="M12 3.2c3.4 4.2 6.4 7.3 6.4 11a6.4 6.4 0 0 1-12.8 0c0-3.7 3-6.8 6.4-11z"/>',
    bell: '<path d="M6 16V11a6 6 0 1 1 12 0v5l1.8 2H4.2L6 16z"/><path d="M10 20.5a2.2 2.2 0 0 0 4 0"/>',
    cpu: '<rect x="7" y="7" width="10" height="10" rx="2"/><path d="M10 3v4"/><path d="M14 3v4"/><path d="M10 17v4"/><path d="M14 17v4"/><path d="M3 10h4"/><path d="M3 14h4"/><path d="M17 10h4"/><path d="M17 14h4"/>',
    file: '<path d="M6.5 3.5h7l4.5 4.5v12.5h-11.5z"/><path d="M13.5 3.5V8H18"/><path d="M9 12.5h6"/><path d="M9 16h6"/>',
    download: '<path d="M12 4v11"/><path d="m7.5 10.5 4.5 4.5 4.5-4.5"/><path d="M5 19.5h14"/>',
    filter: '<path d="M4 5.5h16l-6 7.5v5.5l-4 1.5V13L4 5.5z"/>',
    wave: '<path d="M2 8c2.5 0 2.5 2 5 2s2.5-2 5-2 2.5 2 5 2 2.5-2 5-2"/><path d="M2 14c2.5 0 2.5 2 5 2s2.5-2 5-2 2.5 2 5 2 2.5-2 5-2"/>',
    history: '<path d="M3.5 12a8.5 8.5 0 1 0 2.6-6.1L3.5 8.5"/><path d="M3.5 4.5v4h4"/><path d="M12 8v4.3l3 1.8"/>',
    compass: '<circle cx="12" cy="12" r="9"/><path d="m15.5 8.5-2 5-5 2 2-5 5-2z"/>'
  };

  function icon(name, className) {
    const markup = ICONS[name] || ICONS.info;
    const cls = className ? `icon ${className}` : 'icon';
    return `<svg class="${cls}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">${markup}</svg>`;
  }

  /* ------------------------------------------------------------------------
   * HTTP client
   * ---------------------------------------------------------------------- */
  class ApiError extends Error {
    constructor(message, options) {
      super(message);
      const opts = options || {};
      this.name = 'ApiError';
      this.status = opts.status || 0;
      this.payload = opts.payload === undefined ? null : opts.payload;
      this.url = opts.url || '';
      this.cause = opts.cause || null;
    }
  }

  function normalizeErrorMessage(payload, status) {
    if (payload && typeof payload === 'object' && payload.error !== undefined && payload.error !== null && String(payload.error).trim() !== '') {
      return String(payload.error);
    }
    return `El servidor respondió con error ${status}.`;
  }

  async function request(path, options) {
    const opts = options || {};
    const method = opts.method || 'GET';
    const raw = opts.raw === true;
    const timeoutMs = Number.isFinite(opts.timeoutMs) ? opts.timeoutMs : DEFAULT_TIMEOUT_MS;
    const url = `${API_BASE}/${String(path).replace(/^\/+/, '')}`;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      const headers = { Accept: raw ? 'text/plain, */*' : 'application/json' };
      const init = { method, headers, cache: 'no-store', signal: controller.signal };
      if (opts.body !== undefined) {
        headers['Content-Type'] = 'application/json';
        init.body = JSON.stringify(opts.body);
      }
      let response;
      try {
        response = await fetch(url, init);
      } catch (networkError) {
        if (networkError && networkError.name === 'AbortError') {
          throw new ApiError('El servidor tardó demasiado en responder. Inténtalo de nuevo.', { status: 0, url });
        }
        throw new ApiError('No se pudo conectar con el servidor de AquaData. Verifica que el backend esté en ejecución.', {
          status: 0,
          url,
          cause: networkError
        });
      }
      const contentType = (response.headers.get('content-type') || '').toLowerCase();
      if (raw) {
        const text = await response.text();
        if (!response.ok) {
          let message = '';
          try {
            const parsed = JSON.parse(text);
            if (parsed && parsed.error) message = String(parsed.error);
          } catch (parseError) {
            message = '';
          }
          throw new ApiError(message || `No se pudo obtener el recurso (error ${response.status}).`, { status: response.status, url });
        }
        return text;
      }
      let payload = null;
      if (contentType.includes('application/json')) {
        try {
          payload = await response.json();
        } catch (parseError) {
          payload = null;
        }
      } else {
        const text = await response.text().catch(() => '');
        if (text && !contentType.includes('html')) {
          try {
            payload = JSON.parse(text);
          } catch (parseError) {
            payload = { error: text.slice(0, 300) };
          }
        }
      }
      if (!response.ok) {
        throw new ApiError(normalizeErrorMessage(payload, response.status), { status: response.status, payload, url });
      }
      if (payload === null) {
        throw new ApiError('El servidor devolvió una respuesta no válida.', { status: response.status, url });
      }
      return payload;
    } finally {
      clearTimeout(timer);
    }
  }

  function api(path, options) {
    return request(path, options);
  }

  function apiText(path) {
    return request(path, { raw: true });
  }

  /* ------------------------------------------------------------------------
   * Toast notifications
   * ---------------------------------------------------------------------- */
  const TOAST_ICONS = { success: 'check-circle', error: 'x-circle', warning: 'alert-triangle', info: 'info' };

  function toast(message, variant, options) {
    const region = document.getElementById('toast-region');
    if (!region) return;
    const type = ['success', 'error', 'warning', 'info'].indexOf(variant) >= 0 ? variant : 'info';
    const opts = options || {};
    while (region.children.length >= 4) region.firstElementChild.remove();

    const el = document.createElement('div');
    el.className = `toast toast-${type}`;
    el.setAttribute('role', type === 'error' ? 'alert' : 'status');

    const iconWrap = document.createElement('span');
    iconWrap.className = 'toast-icon';
    iconWrap.innerHTML = icon(TOAST_ICONS[type]);

    const content = document.createElement('div');
    content.className = 'toast-content';
    if (opts.title) {
      const title = document.createElement('p');
      title.className = 'toast-title';
      title.textContent = String(opts.title);
      content.appendChild(title);
    }
    const text = document.createElement('p');
    text.className = 'toast-message';
    text.textContent = String(message === null || message === undefined ? '' : message);
    content.appendChild(text);

    const closeBtn = document.createElement('button');
    closeBtn.type = 'button';
    closeBtn.className = 'toast-close';
    closeBtn.setAttribute('aria-label', 'Cerrar notificación');
    closeBtn.innerHTML = icon('close');

    el.append(iconWrap, content, closeBtn);
    region.appendChild(el);

    const lifetime = Number.isFinite(opts.duration) ? opts.duration : type === 'error' ? 8500 : type === 'warning' ? 6500 : 4200;
    let timer = null;
    let dismissed = false;

    const dismiss = () => {
      if (dismissed) return;
      dismissed = true;
      clearTimeout(timer);
      el.classList.add('is-leaving');
      setTimeout(() => el.remove(), 200);
    };
    const arm = () => {
      clearTimeout(timer);
      timer = setTimeout(dismiss, lifetime);
    };

    closeBtn.addEventListener('click', dismiss);
    el.addEventListener('mouseenter', () => clearTimeout(timer));
    el.addEventListener('mouseleave', arm);
    el.addEventListener('focusin', () => clearTimeout(timer));
    el.addEventListener('focusout', arm);
    arm();
  }

  /* ------------------------------------------------------------------------
   * Accessible modal manager and confirmation dialog
   * ---------------------------------------------------------------------- */
  const FOCUSABLE_SELECTOR = [
    'a[href]',
    'button:not([disabled])',
    'input:not([disabled]):not([type="hidden"])',
    'select:not([disabled])',
    'textarea:not([disabled])',
    '[tabindex]:not([tabindex="-1"])'
  ].join(', ');

  let modalSequence = 0;

  const modalManager = {
    current: null,

    open(options) {
      if (this.current) this.current.close(null, { keepFocus: true });
      const opts = options || {};
      const root = document.getElementById('modal-root');
      if (!root) throw new Error('Modal root element is missing');

      const id = `modal-${++modalSequence}`;
      const previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      const dismissible = opts.dismissible !== false;

      const backdrop = document.createElement('div');
      backdrop.className = 'modal-backdrop';

      const dialog = document.createElement('div');
      dialog.className = `modal modal-${opts.size || 'md'}`;
      dialog.setAttribute('role', opts.role === 'alertdialog' ? 'alertdialog' : 'dialog');
      dialog.setAttribute('aria-modal', 'true');
      dialog.setAttribute('tabindex', '-1');
      dialog.setAttribute('aria-labelledby', `${id}-title`);

      const header = document.createElement('div');
      header.className = 'modal-header';
      if (opts.icon) {
        const iconWrap = document.createElement('span');
        iconWrap.className = `modal-icon${opts.tone === 'danger' ? ' is-danger' : opts.tone === 'info' ? ' is-info' : ''}`;
        iconWrap.innerHTML = icon(opts.icon);
        header.appendChild(iconWrap);
      }
      const heading = document.createElement('div');
      heading.className = 'modal-heading';
      if (opts.eyebrow) {
        const eyebrow = document.createElement('p');
        eyebrow.className = `modal-eyebrow${opts.tone === 'danger' ? ' is-danger' : ''}`;
        eyebrow.textContent = opts.eyebrow;
        heading.appendChild(eyebrow);
      }
      const title = document.createElement('h2');
      title.className = 'modal-title';
      title.id = `${id}-title`;
      title.textContent = opts.title || '';
      heading.appendChild(title);
      if (opts.subtitle) {
        const subtitle = document.createElement('p');
        subtitle.className = 'modal-sub';
        subtitle.id = `${id}-sub`;
        subtitle.textContent = opts.subtitle;
        heading.appendChild(subtitle);
        dialog.setAttribute('aria-describedby', `${id}-sub`);
      }
      header.appendChild(heading);

      if (dismissible) {
        const closeBtn = document.createElement('button');
        closeBtn.type = 'button';
        closeBtn.className = 'icon-btn modal-close';
        closeBtn.setAttribute('aria-label', 'Cerrar diálogo');
        closeBtn.innerHTML = icon('close');
        closeBtn.addEventListener('click', () => instance.close(null));
        header.appendChild(closeBtn);
      }
      dialog.appendChild(header);

      const body = document.createElement('div');
      body.className = 'modal-body';
      dialog.appendChild(body);

      const footer = document.createElement('div');
      footer.className = 'modal-footer';
      const actions = Array.isArray(opts.actions) ? opts.actions : [];

      let instance = null;

      const setBodyContent = (content) => {
        if (content instanceof Node) {
          body.replaceChildren(content);
        } else {
          body.innerHTML = content === null || content === undefined ? '' : String(content);
        }
      };
      setBodyContent(opts.content);

      actions.forEach((action) => {
        const button = document.createElement('button');
        button.type = 'button';
        button.className = `btn btn-${action.variant || 'ghost'}`;
        if (action.icon) {
          button.innerHTML = icon(action.icon);
          const label = document.createElement('span');
          label.textContent = action.label;
          button.appendChild(label);
        } else {
          button.textContent = action.label;
        }
        if (action.autofocus) button.setAttribute('data-autofocus', '');
        button.addEventListener('click', () => {
          const value = Object.prototype.hasOwnProperty.call(action, 'value') ? action.value : true;
          instance.close(value);
        });
        footer.appendChild(button);
      });
      if (actions.length) dialog.appendChild(footer);

      const onKeyDown = (event) => {
        if (event.key === 'Escape') {
          if (!dismissible) return;
          event.preventDefault();
          event.stopPropagation();
          instance.close(null);
          return;
        }
        if (event.key !== 'Tab') return;
        const focusables = Array.from(dialog.querySelectorAll(FOCUSABLE_SELECTOR)).filter((el) => {
          if (el.hasAttribute('hidden')) return false;
          return el.getClientRects().length > 0;
        });
        if (!focusables.length) {
          event.preventDefault();
          dialog.focus();
          return;
        }
        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        const active = document.activeElement;
        if (event.shiftKey) {
          if (active === first || active === dialog || !dialog.contains(active)) {
            event.preventDefault();
            last.focus();
          }
        } else if (active === last || !dialog.contains(active)) {
          event.preventDefault();
          first.focus();
        }
      };

      backdrop.addEventListener('keydown', onKeyDown);
      backdrop.addEventListener('mousedown', (event) => {
        if (event.target === backdrop && dismissible) instance.close(null);
      });

      instance = {
        id,
        dialog,
        body,
        footer,
        backdrop,
        _open: true,
        isOpen() {
          return instance._open;
        },
        setContent(content) {
          const focusWasInBody = body.contains(document.activeElement);
          setBodyContent(content);
          if (instance._open && (focusWasInBody || !dialog.contains(document.activeElement))) {
            try {
              dialog.focus({ preventScroll: true });
            } catch (error) {
              dialog.focus();
            }
          }
        },
        setTitle(text) {
          title.textContent = String(text === null || text === undefined ? '' : text);
        },
        close(result, meta) {
          if (!instance._open) return;
          instance._open = false;
          backdrop.removeEventListener('keydown', onKeyDown);
          backdrop.remove();
          if (modalManager.current === instance) modalManager.current = null;
          if (!document.querySelector('.modal-backdrop')) document.documentElement.classList.remove('modal-open');
          const keepFocus = Boolean(meta && meta.keepFocus);
          if (!keepFocus && previousFocus && document.contains(previousFocus) && typeof previousFocus.focus === 'function') {
            try {
              previousFocus.focus({ preventScroll: true });
            } catch (error) {
              previousFocus.focus();
            }
          }
          if (!(meta && meta.silent) && typeof opts.onClose === 'function') {
            try {
              opts.onClose(result);
            } catch (error) {
              console.error('Modal close handler failed', error);
            }
          }
        }
      };

      root.appendChild(backdrop);
      backdrop.appendChild(dialog);
      modalManager.current = instance;
      document.documentElement.classList.add('modal-open');

      const focusTarget = dialog.querySelector('[data-autofocus]') || dialog.querySelector(FOCUSABLE_SELECTOR) || dialog;
      try {
        focusTarget.focus({ preventScroll: true });
      } catch (error) {
        focusTarget.focus();
      }

      return instance;
    }
  };

  function confirmAction(options) {
    const opts = Object.assign(
      {
        title: 'Confirmar operación',
        eyebrow: 'Confirmación requerida',
        icon: 'alert-triangle',
        tone: 'danger',
        message: '',
        facts: [],
        points: [],
        warning: '',
        confirmLabel: 'Confirmar',
        confirmIcon: '',
        cancelLabel: 'Cancelar'
      },
      options || {}
    );
    return new Promise((resolve) => {
      let settled = false;
      const danger = opts.tone === 'danger';

      const content = document.createElement('div');
      content.className = 'confirm';

      if (opts.message) {
        const message = document.createElement('p');
        message.className = 'confirm-message';
        message.textContent = opts.message;
        content.appendChild(message);
      }

      const facts = (Array.isArray(opts.facts) ? opts.facts : []).filter((fact) => fact && fact.label);
      if (facts.length) {
        const list = document.createElement('dl');
        list.className = 'confirm-facts';
        facts.forEach((fact) => {
          const row = document.createElement('div');
          row.className = 'confirm-fact';
          const label = document.createElement('dt');
          label.textContent = fact.label;
          const value = document.createElement('dd');
          value.textContent = fact.value === null || fact.value === undefined ? '—' : String(fact.value);
          row.append(label, value);
          list.appendChild(row);
        });
        content.appendChild(list);
      }

      const points = (Array.isArray(opts.points) ? opts.points : []).filter(Boolean);
      if (points.length) {
        const list = document.createElement('ul');
        list.className = 'confirm-points';
        points.forEach((point) => {
          const item = document.createElement('li');
          item.textContent = point;
          list.appendChild(item);
        });
        content.appendChild(list);
      }

      if (opts.warning) {
        const warning = document.createElement('p');
        warning.className = `confirm-warning${danger ? ' is-danger' : ''}`;
        warning.innerHTML = icon(danger ? 'alert-triangle' : 'info');
        const text = document.createElement('span');
        text.textContent = opts.warning;
        warning.appendChild(text);
        content.appendChild(warning);
      }

      modalManager.open({
        title: opts.title,
        eyebrow: opts.eyebrow,
        icon: opts.icon,
        tone: danger ? 'danger' : 'info',
        size: 'sm',
        role: danger ? 'alertdialog' : 'dialog',
        content,
        actions: [
          { label: opts.cancelLabel, variant: 'ghost', value: false, autofocus: danger },
          {
            label: opts.confirmLabel,
            variant: danger ? 'danger' : 'primary',
            icon: opts.confirmIcon || (danger ? 'alert-triangle' : 'play'),
            value: true,
            autofocus: !danger
          }
        ],
        onClose: (result) => {
          if (settled) return;
          settled = true;
          resolve(result === true);
        }
      });
    });
  }

  /* ------------------------------------------------------------------------
   * Operation tracker (polls /api/operacion while an operation is active)
   * ---------------------------------------------------------------------- */
  const tracker = {
    active: false,
    detalle: null,
    loaded: false,
    error: null,
    timer: null,
    inFlight: false,
    failCount: 0,
    lastPromise: null,
    listeners: new Set(),

    subscribe(listener) {
      if (typeof listener !== 'function') return () => {};
      this.listeners.add(listener);
      return () => this.listeners.delete(listener);
    },

    snapshot() {
      return {
        active: this.active,
        detalle: this.detalle,
        loaded: this.loaded,
        error: this.error,
        isPolling: this.timer !== null
      };
    },

    _emit(event) {
      Array.from(this.listeners).forEach((listener) => {
        try {
          listener(event);
        } catch (error) {
          console.error('Operation listener failed', error);
        }
      });
    },

    _startTimer() {
      if (this.timer !== null) return;
      this.timer = setInterval(() => {
        if (!this.inFlight) this.refresh();
      }, POLL_INTERVAL_MS);
    },

    _stopTimer() {
      if (this.timer === null) return;
      clearInterval(this.timer);
      this.timer = null;
    },

    _apply(payload) {
      const previousActive = this.active;
      const previousId = this.detalle && this.detalle.id;
      const active = Boolean(payload && payload.activa === true);
      const detalle = payload && payload.detalle && typeof payload.detalle === 'object' ? payload.detalle : null;
      const newId = detalle && detalle.id;
      const started = active && (!previousActive || Boolean(previousId && newId && previousId !== newId));
      const finished = previousActive && !active ? detalle || this.detalle : null;

      this.active = active;
      this.detalle = detalle;
      this.loaded = true;
      this.error = null;
      this.failCount = 0;
      if (active) this._startTimer();
      else this._stopTimer();

      this._emit({ type: 'update', active, detalle, loaded: true, error: null, started, finished });
    },

    refresh() {
      if (this.inFlight && this.lastPromise) return this.lastPromise;
      this.inFlight = true;
      this.lastPromise = (async () => {
        try {
          const payload = await api('operacion');
          this._apply(payload);
          return true;
        } catch (error) {
          this.failCount += 1;
          this.error = error && error.message ? error.message : 'No se pudo consultar el estado de la operación.';
          if (this.failCount >= 20) this._stopTimer();
          this._emit({
            type: 'update',
            active: this.active,
            detalle: this.detalle,
            loaded: this.loaded,
            error: this.error,
            started: false,
            finished: null
          });
          return false;
        } finally {
          this.inFlight = false;
          this.lastPromise = null;
        }
      })();
      return this.lastPromise;
    },

    // Reflects the 202 response immediately, then the next poll fills the real progress fields.
    ingestSubmitted(result) {
      const detalle = {
        id: result && result.id ? result.id : null,
        tipo: result && result.tipo ? result.tipo : 'OPERACION',
        estado: (result && result.estado) || 'EJECUTANDO',
        inicio: null,
        fin: null,
        duracionMs: null,
        parametros: {},
        etapa: null,
        tareasHechas: null,
        tareasTotal: null,
        progreso: null,
        resumen: null,
        error: null,
        logs: []
      };
      this._apply({ activa: true, detalle });
    },

    accept(payload) {
      if (payload && typeof payload === 'object') this._apply(payload);
    }
  };

  /* ------------------------------------------------------------------------
   * Launching operations
   * ---------------------------------------------------------------------- */
  async function launchOperation(kind, params, options) {
    const opts = options || {};
    const body = Object.assign({ tipo: kind }, params || {});
    if (opts.confirm) body.confirmar = true;
    try {
      const result = await api('operaciones', { method: 'POST', body });
      tracker.ingestSubmitted(result || {});
      toast(`Operación ${opMeta(kind).label} iniciada. El progreso se actualiza automáticamente.`, 'info');
      tracker.refresh();
      return { ok: true, result };
    } catch (error) {
      if (error instanceof ApiError && error.status === 409 && error.payload && error.payload.operacion) {
        const rawOperation = error.payload.operacion;
        const payload = typeof rawOperation.activa === 'boolean' ? rawOperation : { activa: true, detalle: rawOperation };
        tracker.accept(payload);
        toast(error.message || 'Ya hay una operación en ejecución.', 'warning');
        tracker.refresh();
      } else {
        toast(error && error.message ? error.message : 'No se pudo iniciar la operación.', 'error', {
          title: 'No se pudo iniciar la operación'
        });
      }
      return { ok: false, error };
    }
  }

  /* ------------------------------------------------------------------------
   * Read-through cache for slow-changing catalogs
   * ---------------------------------------------------------------------- */
  const cache = {
    entries: new Map(),
    pending: new Map(),
    get(key, loader, options) {
      const force = Boolean(options && options.force);
      if (!force && this.entries.has(key)) return Promise.resolve(this.entries.get(key));
      if (!force && this.pending.has(key)) return this.pending.get(key);
      const promise = Promise.resolve()
        .then(loader)
        .then(
          (value) => {
            this.entries.set(key, value);
            this.pending.delete(key);
            return value;
          },
          (error) => {
            this.pending.delete(key);
            throw error;
          }
        );
      this.pending.set(key, promise);
      return promise;
    }
  };

  function getEsquema(force) {
    return cache.get('esquema', () => api('esquema'), { force: Boolean(force) });
  }

  function getEstaciones(force) {
    return cache.get('estaciones', () => api('estaciones'), { force: Boolean(force) });
  }

  function getConfig(force) {
    return cache.get('config', () => api('config'), { force: Boolean(force) });
  }

  /* ------------------------------------------------------------------------
   * Shared client state
   * ---------------------------------------------------------------------- */
  const store = {
    estado: null,
    estadoError: null,
    estadoLoaded: false
  };

  Object.assign(AquaData, {
    API_BASE,
    POLL_INTERVAL_MS,
    FIELDS,
    FIELD_INFO,
    DETAIL_LABELS,
    RECORD_TYPES,
    LEVELS,
    OP_TYPES,
    escapeHtml,
    isBlank,
    formatNumber,
    formatDecimal,
    formatBytes,
    formatDuration,
    formatDateTime,
    formatClock,
    formatDetailValue,
    formatParamValue,
    formatParams,
    parseInteger,
    clamp,
    toFiniteNumber,
    safeArray,
    buildQuery,
    opKey,
    opMeta,
    opStateMeta,
    indexStateMeta,
    recordTypeMeta,
    levelMeta,
    computeProgress,
    icon,
    ApiError,
    api,
    apiText,
    toast,
    modalManager,
    confirmAction,
    tracker,
    launchOperation,
    getEsquema,
    getEstaciones,
    getConfig,
    store,
    views: {}
  });
})();
