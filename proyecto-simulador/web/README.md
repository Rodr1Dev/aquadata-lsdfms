# AquaData LSDFMS — Interfaz web estática

Interfaz local para el repositorio LSDFMS de monitoreo de calidad del agua del río Rímac.
Es HTML, CSS y JavaScript estándar (sin librerías, sin CDN, sin fuentes externas y sin paso de compilación).

## Archivos

| Archivo | Rol |
|---|---|
| `index.html` | Estructura de la aplicación: barra lateral, cabecera, contenedores de vistas y plantillas de modal/toasts. |
| `css/estilos.css` | Sistema visual "Ambiental / Sostenible" con tokens CSS, componentes, tablas, gráficos y adaptación móvil. |
| `js/core.js` | Constantes de dominio, formateadores (bytes, duración, fechas en `America/Lima`), cliente HTTP, toasts, modales accesibles, tracker de operaciones y caché de catálogos. |
| `js/components.js` | Renderizadores reutilizables: badges, estados vacíos/error, tabla de registros con detalle expandible, historial, panel de operación en vivo y banner compacto. |
| `js/views.js` | Las nueve vistas: Inicio, Mediciones, Puntos de muestreo, Archivos, Índices, Procesamiento, Monitoreo, Reportes e historial, Configuración. |
| `js/app.js` | Arranque, router por hash, estado de la píldora del repositorio, actualización manual, menú móvil y atajos globales. |

## Ejecución

El backend (`lsdfms.ServidorWeb`) sirve esta carpeta en `http://localhost:<puerto>/` y expone la API bajo `/api/...`
según `proyecto-simulador/docs/CONTRATO_API.md`. La interfaz usa rutas relativas (`api/...`, `css/...`, `js/...`),
así que también funciona si se sirve la carpeta con cualquier servidor estático mientras la API esté disponible en el mismo origen.

No hay datos de ejemplo ni métricas simuladas en el frontend: todo valor mostrado proviene de la API real.
Si el backend no responde, cada vista muestra su estado de error con reintento y la cabecera indica `Error`.

## Rutas

- `#/inicio`
- `#/mediciones` (acepta `?campo=estacion&clave=101` para prellenar y consultar automáticamente)
- `#/puntos`
- `#/archivos`
- `#/indices`
- `#/procesamiento` (acepta `?accion=generar|index|pack|purgar|recuperar|verificar|benchmark` para resaltar una tarjeta)
- `#/monitoreo`
- `#/reportes`
- `#/configuracion`

## Comportamiento operativo

- Las operaciones se lanzan con `POST /api/operaciones`. Las destructivas (`pack`, `purgar`, `generar`, `benchmark`)
  piden confirmación explícita en un diálogo modal y envían `confirmar: true`.
- Mientras `/api/operacion` informa `activa: true`, se consulta cada ~700 ms y se actualizan progreso real
  (`tareasHechas/tareasTotal`, `progreso`, `etapa`), duración y logs. La barra indeterminada solo se usa cuando
  el backend no informa avance.
- Al finalizar una operación se refrescan el estado del repositorio y los datos de la vista activa.
- Las consultas que responden `409` (índice ausente u obsoleto) muestran un aviso accionable con acceso directo a `INDEX`.
- El acceso a datos, el polling y la lógica de negocio viven en el backend; esta interfaz solo presenta y solicita operaciones.
