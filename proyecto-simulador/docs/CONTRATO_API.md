# Contrato de la API HTTP de AquaData LSDFMS

El backend (`lsdfms.ServidorWeb`, JDK `com.sun.net.httpserver`) sirve la interfaz estática desde `proyecto-simulador/web/` y expone las rutas `/api/...` descritas aquí. Todas las respuestas son JSON UTF-8 (`Content-Type: application/json; charset=utf-8`) salvo los archivos estáticos. Errores: `{ "error": "<mensaje legible>" }` con código HTTP 400 (entrada inválida), 404 (no existe), 409 (índice ausente/obsoleto u operación en curso), 500 (fallo interno).

## 1. Dominio

- `tipo` de registro: `MEDICION` (1), `ESTACION` (2), `ALERTA` (3).
- `marca`: `ACTIVO` (0), `ELIMINADO` (1).
- `nivel`: 0 `ÓPTIMO`, 1 `VIGILANCIA`, 2 `ALERTA`, 3 `EMERGENCIA`.
- `cuenca`: 1 `Cuenca Alta`, 2 `Cuenca Media`, 3 `Cuenca Baja`.
- `parametro`: 0 Catálogo, 1 pH, 2 Turbidez, 3 Oxígeno disuelto, 4 Conductividad eléctrica, 5 Temperatura, 6 DBO5, 7 Plomo (Pb), 8 Cadmio (Cd), 9 Arsénico (As), 10 Coliformes termotolerantes, 11 Nitratos.
- Campos indexables (`campo`): `id`, `estacion`, `parametro`, `fecha`, `cuenca`.

## 2. Objeto `Registro` (forma común en todas las respuestas)

```json
{
  "ubicacion": { "archivo": 1, "archivoNombre": "F001.dat", "offset": 64 },
  "id": 10000000001,
  "tipo": "MEDICION",
  "tipoCodigo": 1,
  "marca": "ACTIVO",
  "marcaCodigo": 0,
  "estacion": 101,
  "estacionNombre": "RJ-01 Chicla",
  "parametro": 1,
  "parametroNombre": "pH",
  "cuenca": 1,
  "cuencaNombre": "Cuenca Alta",
  "timestamp": 1740834000000,
  "fecha": "2025-03-01 08:00:00",
  "longitud": 118,
  "resumen": "MEDICION id=... RJ-01 Chicla pH=7.2 pH [ÓPTIMO]",
  "nivel": 0,
  "nivelNombre": "ÓPTIMO",
  "detalle": {
    "valor": 7.2, "unidad": "pH", "metodo": "Sonda multiparamétrica", "observacion": "..."
  }
}
```

- `nivel`/`nivelNombre` son `null` en registros `ESTACION`.
- `detalle` según tipo:
  - `MEDICION`: `valor` (number), `unidad`, `metodo`, `observacion`.
  - `ESTACION`: `altitud` (int), `latitud` (number), `longitud` (number), `nombre`, `distrito`, `descripcion`.
  - `ALERTA`: `nivel` (int), `nivelNombre`, `mensaje`, `accion`.

## 3. Endpoints

### `GET /api/estado`

```json
{
  "aplicacion": "AquaData LSDFMS",
  "version": "2.0",
  "formato": 2,
  "repositorio": {
    "ruta": "C:\\...\\datos",
    "existe": true,
    "ultimaOperacion": "INDEX (8 hilos)",
    "actualizado": "2026-12-15 10:00:00",
    "archivos": 5,
    "registrosTotales": 800000,
    "registrosActivos": 700000,
    "eliminadosLogicos": 100000,
    "tamanoDatos": 80000000,
    "tamanoIndices": 56000000,
    "generacionDatos": 15,
    "indices": [
      { "campo": "id", "archivo": "indice_id_pNN.idx", "particiones": 8, "entradas": 700000,
        "tamano": 11200000, "generacion": 15, "actualizado": true }
    ]
  },
  "entorno": {
    "nucleos": 16, "java": "17.0.16", "so": "Windows 11",
    "memoriaMaxMB": 4096, "memoriaUsadaMB": 128
  },
  "operacion": { "activa": false, "detalle": null }
}
```

Si el repositorio no existe: `"existe": false` y el resto de campos del repositorio en `0`/vacíos. `operacion` tiene la misma forma que `GET /api/operacion` (`activa` + `detalle`).

### `GET /api/archivos`

```json
{
  "archivos": [
    { "num": 1, "nombre": "F001.dat", "tamano": 16000064, "total": 150000,
      "eliminados": 0, "activos": 150000, "bytesEliminados": 0,
      "generacion": 0, "idMin": 10000000001, "idMax": 10000150000 }
  ],
  "totalTamano": 80000000,
  "totalRegistros": 800000,
  "totalActivos": 700000
}
```

Si no existe repositorio: `archivos: []`, totales en 0.

### `GET /api/archivos/{num}/registros?limite=20`

`limite` entre 1 y 200 (por defecto 20). Devuelve los primeros registros activos del archivo (escaneo secuencial real con `LectorSecuencial`):

```json
{ "archivo": { "num": 1, "nombre": "F001.dat", "...": "..." },
  "registros": [ /* objetos Registro */ ],
  "leidos": 20 }
```

### `GET /api/esquema`

```json
{
  "formato": { "magic": "AQDF", "version": 2, "cabeceraBytes": 64, "maxRegistro": 65536 },
  "esquema": [ { "registro": "(comun)", "campo": "longitud", "tipo": "int32", "descripcion": "..." } ],
  "parametros": [ { "codigo": 1, "nombre": "pH", "unidad": "pH", "descripcion": "...", "umbral": "6.5–8.5" } ],
  "cuencas": [ { "codigo": 1, "nombre": "Cuenca Alta", "descripcion": "..." } ],
  "niveles": [ { "codigo": 0, "nombre": "ÓPTIMO" } ],
  "indicesConfig": [ { "campo": "id", "tipo": "primaria única", "proposito": "..." } ],
  "procedenciaDatos": "texto..."
}
```

### `GET /api/indices`

```json
{
  "generacionDatos": 15,
  "indices": [
    { "campo": "id", "archivo": "indice_id_pNN.idx", "tipo": "primaria única",
      "proposito": "Búsqueda exacta de un registro por id",
      "construido": true, "actualizado": true, "particiones": 8,
      "entradas": 700000, "tamano": 11200000, "generacion": 15 }
  ],
  "completos": true
}
```

Siempre se listan los 5 índices configurados (`id`, `estacion`, `parametro`, `fecha`, `cuenca`); `construido=false` si no existen particiones; `actualizado=false` si la generación no coincide con la de datos.

### `GET /api/consultas`

Parámetros de consulta:

- `campo`: `id` | `estacion` | `parametro` | `fecha` | `cuenca` (obligatorio).
- `clave`: entero (obligatorio salvo `fecha`).
- `desde`, `hasta`: para `campo=fecha`, fecha ISO `YYYY-MM-DD` o epoch en milisegundos (fecha/hora local `America/Lima`, UTC-5). Si se omite uno, se usa el mínimo/máximo del rango disponible.
- `limite`: 1..200 (por defecto 50).

Respuesta:

```json
{
  "consulta": { "campo": "estacion", "clave": 106, "desde": null, "hasta": null, "limite": 50 },
  "total": 1234,
  "mostrados": 50,
  "truncado": true,
  "lecturasIndice": 21,
  "ms": 3,
  "omitidosEliminados": 0,
  "indice": { "entradas": 700000, "particiones": 8 },
  "resultados": [ /* objetos Registro, solo activos */ ]
}
```

- `id`: `total` es 1 si existe el registro activo, 0 si no.
- `estacion`, `parametro`, `cuenca`: `total` es el total de coincidencias del índice (si hay eliminados lógicos pendientes puede incluirlos; los resultados siempre excluyen eliminados y `omitidosEliminados` informa cuántos se omitieron entre los examinados). Si `truncado=true`, `mostrados = limite`.
- `fecha`: recorre el índice ordenado desde `desde` hasta `hasta`; `total` = número de resultados devueltos; `truncado=true` si se alcanzó el límite.
- Error 409 si el índice no existe o está obsoleto: `{ "error": "..." }`.

### `GET /api/estaciones`

```json
{
  "estaciones": [
    { "codigo": 101, "nombre": "RJ-01 Chicla", "distrito": "Chicla",
      "cuenca": 1, "cuencaNombre": "Cuenca Alta", "altitud": 3750,
      "latitud": -11.744, "longitud": -76.265, "descripcion": "...",
      "registros": 65000 }
  ],
  "total": 12
}
```

Se obtiene de los registros ESTACION reales del repositorio (vía índice `parametro=0` si existe; si no hay índice, escaneo secuencial). `registros` = total de registros de esa estación según índice `estacion` (o `null` si no hay índice). Si no existe repositorio: `estaciones: []`.

### `GET /api/operacion`

```json
{
  "activa": true,
  "detalle": {
    "id": "op-1740834000000-1",
    "tipo": "INDEX",
    "estado": "EJECUTANDO",
    "inicio": "2026-12-15T10:00:00-05:00",
    "fin": null,
    "duracionMs": 1234,
    "parametros": { "hilos": "8" },
    "etapa": "INDEX fase 2",
    "tareasHechas": 12,
    "tareasTotal": 40,
    "progreso": 0.3,
    "resumen": null,
    "error": null,
    "logs": [ "[index-1] INDEX fase 1  F001.dat: ..." ]
  }
}
```

`activa=false` y `detalle` = última operación ejecutada (o `null` si aún no hay ninguna). Estados: `EJECUTANDO`, `COMPLETADO`, `FALLIDO`. `logs` se limita a las últimas 300 líneas reales emitidas por la operación.

### `POST /api/operaciones`

Cuerpo JSON (cabecera `Content-Type: application/json`):

| `tipo` | Campos | Destructivo |
|---|---|---|
| `index` | `hilos` (int, opcional) | no |
| `verificar` | `hilos`, `paso` (opcional) | no |
| `recuperar` | `hilos` (opcional) | no |
| `pack` | `hilos` (opcional), `confirmar` | sí (`confirmar: true`) |
| `purgar` | `criterio` (`parametro`\|`estacion`\|`nivel`\|`antes`), `valor`, `hilos` (opcional), `confirmar` | sí |
| `generar` | `archivos`, `mb`, `hilos` (opcional), `semilla` (opcional), `confirmar` | sí |
| `benchmark` | `hilos` (array de int o string "1,2,4,8"), `repeticiones` (opcional) | sí (`confirmar: true`) |

- Si faltan datos o `confirmar` no es `true` en operaciones destructivas → 400.
- Si ya hay una operación `EJECUTANDO` → 409 `{ "error": "Ya hay una operación en ejecución", "operacion": { ... } }`.
- Éxito → 202 `{ "id": "op-...", "tipo": "INDEX", "estado": "EJECUTANDO" }`.
- La operación se ejecuta en un hilo explícito en segundo plano; el progreso se consulta con `GET /api/operacion`.

### `GET /api/historial?limite=50`

```json
{
  "operaciones": [
    { "fecha": "2026-12-15T10:05:00-05:00", "id": "op-...", "tipo": "PACK",
      "parametros": { "hilos": "8" }, "estado": "COMPLETADO",
      "duracionMs": 2900, "resumen": "PACK terminado: ...",
      "metricas": { "eliminados": 24500, "bytesAntes": 80000000, "bytesDespues": 70000000 },
      "error": null }
  ]
}
```

Más recientes primero. Fuente: `resultados/historial.jsonl` (una línea JSON por operación).

### `GET /api/benchmark`

```json
{
  "disponible": true,
  "filas": [
    { "hilos": 1, "indexMs": 6358, "indexFase1Ms": 4341, "indexFase2Ms": 2016,
      "indexSpeedup": 1.0, "indexEficiencia": 1.0, "packMs": 2285,
      "packSpeedup": 1.0, "packEficiencia": 1.0 }
  ]
}
```

`disponible=false`, `filas=[]` si no existe `resultados/benchmark.csv`. La UI debe mostrar estado vacío con la acción de ejecutar benchmark.

### `GET /api/e2e`

```json
{ "disponible": true, "resultado": "PASS", "fecha": "2026-12-15 10:00:00",
  "archivo": "resultados/e2e_aquadata.txt", "texto": "contenido completo..." }
```

Lee `resultados/e2e_aquadata.txt`. `disponible=false` si no existe.

### `GET /api/config`

```json
{
  "directorioDatos": "C:\\...\\datos",
  "directorioResultados": "C:\\...\\resultados",
  "puerto": 8080,
  "hilosDisponibles": 16,
  "hilosPorDefecto": 8,
  "version": "2.0",
  "java": "17.0.16",
  "so": "Windows 11",
  "topologia": "Un servidor con paralelismo multihilo (topología cloud pendiente de confirmación)",
  "parametros": [ /* catálogo igual que /api/esquema */ ],
  "cuencas": [ /* ... */ ],
  "procedenciaDatos": "..."
}
```

### `GET /api/monitoreo`

```json
{
  "nucleos": 16,
  "hilosJvmActivos": 14,
  "picoHilosJvm": 20,
  "memoriaHeapUsadaMB": 120,
  "memoriaHeapMaxMB": 4096,
  "tiempoActivoMs": 50000,
  "cargaSistema": 0.42,
  "operacion": { "activa": false, "detalle": null },
  "ultimasOperaciones": [ /* hasta 10 objetos del historial */ ]
}
```

`cargaSistema` puede ser `null` si el sistema operativo no la expone; no se inventan valores.

### `GET /api/artefactos`

```json
{ "artefactos": [ { "nombre": "e2e_aquadata.txt", "tamano": 5123, "modificado": "2026-12-15 10:00:00" } ] }
```

Lista archivos de `resultados/` (sin subcarpetas). `GET /api/artefactos/{nombre}` devuelve el archivo como `text/plain; charset=utf-8` (nombre validado sin rutas).

### `GET /health`

`{ "ok": true, "aplicacion": "AquaData LSDFMS", "hora": "2026-12-15T10:00:00-05:00" }`

## 4. Archivos estáticos

- `GET /` → `web/index.html`
- `GET /css/estilos.css`, `GET /js/app.js` (y otros recursos bajo `web/` con ruta relativa segura; sin `..`).
- Sin recursos externos/CDN: la interfaz debe funcionar offline.
