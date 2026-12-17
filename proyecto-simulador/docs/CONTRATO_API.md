# Contrato de la API HTTP de AquaData LSDFMS

El backend (`lsdfms.ServidorWeb`, JDK `com.sun.net.httpserver`) sirve la interfaz estática de `proyecto-simulador/web/` y expone `/api/...`. Las respuestas de la API son JSON UTF-8. Errores: `{ "error": "<mensaje>" }` con 400 (entrada inválida), 401 (falta el token), 403 (Origin no permitido), 404 (no existe), 405 (método no permitido en esa ruta de la API), 409 (índice ausente u obsoleto, repositorio vacío u operación en curso), 415 (POST sin JSON), 421 (Host no permitido), 500 (fallo interno).

La verificación automática de este contrato está en `PruebaWeb.java` (`java -cp out lsdfms.Main e2e-web`, artefacto `resultados/e2e_web.txt`).

## 1. Seguridad y concurrencia

- La cabecera `Host` se valida siempre, con o sin token (defensa contra DNS rebinding): solo se aceptan `127.0.0.1`, `localhost`, `[::1]` y los nombres o IP de `AQUADATA_HOSTS` (separados por comas). Se compara el nombre, no el puerto. Cualquier otro `Host` recibe 421.
- Sin `AQUADATA_TOKEN` el servidor solo acepta escuchar en loopback. Con `AQUADATA_HOST=0.0.0.0` el token es obligatorio y debe tener al menos 16 caracteres `[A-Za-z0-9_-]`; si falta o no cumple, el servidor no arranca. El token se lee solo de la variable de entorno.
- `POST /api/operaciones` exige `Content-Type: application/json`, rechaza un `Origin` cuyo host no esté permitido o no coincida con `Host` (403) y, si hay token, la cabecera `X-AquaData-Token` (comparación en tiempo constante; 401 si falta o no coincide). Las lecturas `GET` son públicas.
- Las operaciones que modifican archivos toman el candado de escritura; las consultas que leen datos o el índice esperan hasta 2 s el de lectura y si no lo obtienen responden 409 con el estado de la operación.
- Entre procesos, el servidor toma al arrancar un bloqueo exclusivo del repositorio (`.lsdfms.lock`, `FileLock` del sistema operativo) y lo mantiene mientras vive. Las operaciones de escritura por consola (`generar`, `index`, `pack`, `purgar`, `eliminar`, `recuperar`, `benchmark`, `demo`) piden el mismo bloqueo y fallan con un mensaje claro si el servidor u otro proceso lo tiene.
- `hilos` se acepta entre 1 y `maxHilos` (max(16, 4 × procesadores lógicos), publicado en `entorno.maxHilos`); el cuerpo JSON admite hasta 32 niveles de anidamiento.

## 2. Dominio

- `tipo`: `MEDICION` (1), `ESTACION` (2), `ALERTA` (3). `marca`: `ACTIVO` (0), `ELIMINADO` (1).
- `nivel`: 0 `OPTIMO`, 1 `VIGILANCIA`, 2 `ALERTA`, 3 `EMERGENCIA`. `cuenca`: 1 Alta, 2 Media, 3 Baja.
- `parametro`: 0 Catálogo (fichas), 1 pH … 11 Nitratos (ver `GET /api/esquema`).
- Campos indexados: `id`, `estacion`, `parametro`, `fecha`, `cuenca`.

## 3. Objeto `Registro`

```json
{
  "ubicacion": { "archivo": 1, "archivoNombre": "F001.dat", "offset": 5040, "posicion": 21 },
  "id": 10000000021, "tipo": "MEDICION", "tipoCodigo": 1,
  "marca": "ELIMINADO", "marcaCodigo": 1,
  "estacion": 101, "estacionNombre": "RJ-01 Chicla",
  "parametro": 9, "parametroNombre": "Arsenico (As)",
  "cuenca": 1, "cuencaNombre": "Cuenca Alta",
  "timestamp": 1735707600000, "fecha": "2025-01-01 00:00:00",
  "longitud": 116, "relleno": 132,
  "resumen": "RJ-01 Chicla Arsenico (As) = 0.0032 mg/L [OPTIMO]",
  "nivel": 0, "nivelNombre": "OPTIMO",
  "detalle": { "valor": 0.0032, "unidad": "mg/L", "metodo": "Laboratorio, muestra puntual", "observacion": "..." }
}
```

`relleno` = W − longitud (bytes vacíos de la ranura). `nivel` es `null` en fichas. `detalle` según tipo: MEDICION (`valor`, `unidad`, `metodo`, `observacion`), ESTACION (`altitud`, `latitud`, `longitud`, `nombre`, `distrito`, `descripcion`), ALERTA (`nivel`, `nivelNombre`, `mensaje`, `accion`).

## 4. Endpoints de lectura

| Ruta | Descripción |
|---|---|
| `GET /health` | `{ ok, aplicacion, hora }` |
| `GET /api/estado` | `repositorio` (existe, archivos, registrosTotales, registrosActivos, eliminadosLogicos, tamanoDatos, bytesRelleno, bytesEliminados, anchoRanura, tamanoIndice, generacionDatos, indiceVigente, problemaIndice, ultimaOperacion, actualizado, ruta), `entorno` (host, nucleos, maxHilos, nucleosFisicos y cpu leídos de `/proc/cpuinfo` en Linux o `null`, java, so, arquitectura, memoria, despliegue) y `operacion` |
| `GET /api/archivos` | por archivo: num, nombre, tamano, total, eliminados, activos, anchoRanura, bytesUtiles, bytesRelleno, bytesEliminados, generacion, idMin, idMax; y totales |
| `GET /api/archivos/{n}/registros?desde=0&limite=20` | ranuras `[desde, desde+limite)` del archivo, incluidas las de registros eliminados; `siguiente` para paginar (`limite` 1..200) |
| `GET /api/registro?archivo=K&pos=I` | acceso directo por posición: `formula` (`offset = 80 + (I - 1) x W = ...`) y `registro` |
| `GET /api/esquema` | formato (magic, versión, cabecera, anchoRanura, máximos por tipo), esquema, parámetros, cuencas, niveles, columnas del índice y procedencia |
| `GET /api/indices` | las 5 columnas de `indice.idx` con hilo que la construye, construido, actualizado, entradas, tamaño, generación; `completos` y `problema` |
| `GET /api/consultas` | ver 4.1 |
| `GET /api/estaciones` | fichas reales de las estaciones (columna `parametro=0`) y su total de registros (columna `estacion`); sin índice, las 12 primeras ranuras de F001 por acceso directo |
| `GET /api/operacion` | `{ activa, detalle }` de la operación en curso o la última |
| `GET /api/historial?limite=50` | líneas de `resultados/historial.jsonl`, más recientes primero |
| `GET /api/benchmark` | filas de `resultados/benchmark.csv` (incluye `indiceSha256`, `igualASerial` y `almacenamiento`, el sistema de archivos donde corrió) |
| `GET /api/e2e` | resultado y texto de `resultados/e2e_aquadata.txt` |
| `GET /api/config` | directorios, host, puerto, hilos, topología, operacionesProtegidas, entorno, W, ranurasPorTarea, catálogos |
| `GET /api/monitoreo` | CPU del sistema y del proceso, heap, memoria del sistema, disco, carga (o `null` si el SO no la publica), hilos de AquaData vivos con su estado, últimas operaciones y `historialCpu` (muestras cada 2 s de los últimos 6 minutos, tomadas por el servidor) |
| `GET /api/artefactos` | archivos de `resultados/`; cada uno se descarga en `GET /resultados/{nombre}` |

### 4.1 `GET /api/consultas`

Parámetros: `campo` (obligatorio); `clave` (salvo `fecha`); `desde`/`hasta` para `fecha` (`YYYY-MM-DD`, `YYYY-MM-DDTHH:mm` o epoch ms, hora de Lima; si faltan se usan los extremos de la columna); `limite` 1..200 (50); `saltar` para paginar.

```json
{
  "consulta": { "campo": "estacion", "clave": 110, "desde": null, "hasta": null, "limite": 10, "saltar": 0 },
  "total": 12459, "mostrados": 10, "truncado": true, "siguiente": 10,
  "lecturasIndice": 71, "sondeosBusqueda": 36, "log2Entradas": 17.1, "ms": 3, "omitidosEliminados": 0,
  "indice": { "entradas": 143199, "columna": "estacion" },
  "resultados": [ ]
}
```

`total` se obtiene con dos búsquedas binarias. El índice solo contiene registros activos (purgar y eliminar lo reconstruyen), así que `total` no incluye eliminados y `omitidosEliminados` es 0 salvo que los datos se hayan modificado fuera de AquaData. 409 si el índice no existe o no está vigente.

### 4.2 Vigencia del índice

`indiceVigente` y `completos` se calculan abriendo `indice.idx`, no desde el catálogo. El índice no está vigente (y `problemaIndice` / `problema` dice por qué) si el archivo no existe, está truncado o tiene magic/versión inválidos, si su generación no coincide con la de los datos (hubo un PACK) o si su número de entradas no coincide con los registros activos (hubo eliminaciones después del último INDEX, por ejemplo una purga cortada antes de reindexar). En esos casos las consultas responden 409 y `tamanoIndice` es 0 si el archivo no existe.

## 5. `POST /api/operaciones`

| `tipo` | Campos | Confirmación |
|---|---|---|
| `index` | `hilos` | no |
| `verificar` | `hilos`, `paso` | no |
| `pack` | `hilos` | `confirmar: true` |
| `purgar` | `criterio` (`parametro`, `estacion`, `nivel`, `antes`), `valor`, `hilos`; marca y después reconstruye el índice (`metricas.msReindexacion`) | `confirmar: true` |
| `eliminar` | `id`, `hilos`; marca el registro y reconstruye el índice | `confirmar: true` |
| `recuperar` | — (recuenta las marcas reales, corrige cabeceras de una purga cortada y retira un índice no utilizable) | no |
| `generar` | `archivos`, `mb`, `semilla`, `hilos` (se valida el espacio libre) | `confirmar: true` |
| `benchmark` | `hilos` (`"1,2,4,8"` o arreglo), `repeticiones`; con `AQUADATA_BENCH_DIR` definido mide sobre una copia en la subcarpeta `copia-benchmark` (con un archivo marcador) y no bloquea las consultas. El servidor no arranca si esa carpeta coincide con los datos, los resultados o la interfaz, los contiene o está dentro de ellos; si `copia-benchmark` existe sin marcador y no está vacía, el benchmark falla; al terminar solo se borran los archivos que creó la copia | `confirmar: true` |
| `e2e` | `archivos`, `mb`, `hilos` (usa una carpeta aparte `<datos>_e2e`) | no |

Respuesta 202 `{ id, tipo, estado: "EJECUTANDO" }`; 409 si ya hay una operación en curso. La operación corre en un hilo propio; `GET /api/operacion` devuelve etapa, tareas hechas/total de la etapa (avisadas por `PoolHilos`), duración, resumen, métricas, error y las últimas 300 líneas reales del log (cada una con el nombre del hilo que la emitió).
