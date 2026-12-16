package lsdfms;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Servicio de consultas y vistas JSON del repositorio AquaData para la API web.
 * Todo lo que devuelve proviene de la lectura real del repositorio (catalogo,
 * cabeceras, indices en disco y registros); no hay metricas simuladas.
 */
final class ServicioConsultas {
    private ServicioConsultas() {}

    static final String PROCEDENCIA =
            "Fuente hibrida: catalogo referencial curado de 12 puntos del valle del Rimac (coordenadas aproximadas, "
            + "no es un registro oficial de ANA/OEFA) + mediciones y alertas sinteticas calibradas generadas por "
            + "semilla con gradiente aguas abajo y estacionalidad. Los umbrales son operativos referenciales "
            + "inspirados en los ECA para agua (D.S. 004-2017-MINAM) y no sustituyen la norma oficial. "
            + "Ver docs/MODELO_DATOS.md.";

    // ------------------------------------------------------------------ catalogos JSON

    static String esquemaArrayJson() {
        List<String> items = new ArrayList<>();
        for (String[] e : Metadata.ESQUEMA) {
            items.add(Json.objeto("registro", Json.quote(e[0]), "campo", Json.quote(e[1]),
                    "tipo", Json.quote(e[2]), "descripcion", Json.quote(e[3])));
        }
        return Json.arreglo(items);
    }

    static String parametrosJson() {
        List<String> items = new ArrayList<>();
        for (Dominio.Parametro p : Dominio.PARAMETROS) {
            items.add(Json.objeto("codigo", Json.entero(p.codigo), "nombre", Json.quote(p.nombre),
                    "unidad", Json.quote(p.unidad), "descripcion", Json.quote(p.descripcion),
                    "umbral", Json.quote(p.umbral)));
        }
        return Json.arreglo(items);
    }

    static String cuencasJson() {
        List<String> items = new ArrayList<>();
        for (int c = 1; c < Dominio.CUENCAS.length; c++) {
            items.add(Json.objeto("codigo", Json.entero(c), "nombre", Json.quote(Dominio.CUENCAS[c]),
                    "descripcion", Json.quote(Dominio.CUENCAS_DESC[c])));
        }
        return Json.arreglo(items);
    }

    static String nivelesJson() {
        List<String> items = new ArrayList<>();
        for (int n = 0; n < Dominio.NIVELES.length; n++) {
            items.add(Json.objeto("codigo", Json.entero(n), "nombre", Json.quote(Dominio.NIVELES_DISPLAY[n])));
        }
        return Json.arreglo(items);
    }

    static String indicesConfigJson() {
        List<String> items = new ArrayList<>();
        for (int c = 0; c < Formato.CAMPOS.length; c++) {
            items.add(Json.objeto("campo", Json.quote(Formato.CAMPOS[c]), "tipo", Json.quote(Formato.TIPOS_INDICE[c]),
                    "proposito", Json.quote(Formato.PROPOSITOS_INDICE[c])));
        }
        return Json.arreglo(items);
    }

    static String esquemaJson() {
        return Json.objeto(
                "formato", Json.objeto("magic", Json.quote("AQDF"), "version", Json.entero(Formato.VERSION),
                        "cabeceraBytes", Json.entero(Formato.TAM_CABECERA), "maxRegistro", Json.entero(Formato.MAX_REGISTRO)),
                "esquema", esquemaArrayJson(),
                "parametros", parametrosJson(),
                "cuencas", cuencasJson(),
                "niveles", nivelesJson(),
                "indicesConfig", indicesConfigJson(),
                "procedenciaDatos", Json.quote(PROCEDENCIA));
    }

    // ------------------------------------------------------------------ estado / archivos

    static Metadata.Catalogo catalogoOrNull(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return null;
        try {
            return Metadata.leerORecuperar(dir);
        } catch (IOException e) {
            return null;
        }
    }

    private static String entornoJson() {
        Runtime rt = Runtime.getRuntime();
        long max = rt.maxMemory() / (1024 * 1024);
        long usado = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        return Json.objeto("nucleos", Json.entero(rt.availableProcessors()), "java", Json.quote(System.getProperty("java.version")),
                "so", Json.quote(System.getProperty("os.name") + " " + System.getProperty("os.version")),
                "memoriaMaxMB", Json.entero(max), "memoriaUsadaMB", Json.entero(usado));
    }

    static String estadoJson(Path dir) {
        Metadata.Catalogo cat = catalogoOrNull(dir);
        String ruta = dir.toAbsolutePath().normalize().toString();
        if (cat == null) {
            String repo = Json.objeto(
                    "ruta", Json.quote(ruta), "existe", "false", "ultimaOperacion", Json.quote(""),
                    "actualizado", Json.quote(""), "archivos", "0", "registrosTotales", "0", "registrosActivos", "0",
                    "eliminadosLogicos", "0", "tamanoDatos", "0", "tamanoIndices", "0", "generacionDatos", "0",
                    "indices", "[]");
            return Json.objeto("aplicacion", Json.quote("AquaData LSDFMS"), "version", Json.quote("2.0"),
                    "formato", Json.entero(Formato.VERSION), "repositorio", repo, "entorno", entornoJson(),
                    "operacion", OperacionManager.actualJson());
        }
        long gen;
        try {
            gen = Metadata.generacionActual(dir, cat);
        } catch (IOException e) {
            gen = 0;
        }
        List<String> indices = new ArrayList<>();
        for (int c = 0; c < Formato.CAMPOS.length; c++) {
            Metadata.InfoIndice ii = cat.indice(Formato.CAMPOS[c]);
            boolean construido = ii != null;
            boolean actualizado = construido && ii.generacion == gen && Metadata.particionesIndice(dir, c) == ii.particiones;
            indices.add(Json.objeto("campo", Json.quote(Formato.CAMPOS[c]),
                    "archivo", Json.quote("indice_" + Formato.CAMPOS[c] + "_pNN.idx"),
                    "particiones", Json.entero(construido ? ii.particiones : 0),
                    "entradas", Json.entero(construido ? ii.entradas : 0),
                    "tamano", Json.entero(construido ? ii.tamano : 0),
                    "generacion", Json.entero(construido ? ii.generacion : 0),
                    "actualizado", Json.booleano(actualizado)));
        }
        String repo = Json.objeto(
                "ruta", Json.quote(ruta), "existe", "true",
                "ultimaOperacion", Json.quote(cat.operacion == null ? "" : cat.operacion),
                "actualizado", Json.quote(Fechas.formatear(cat.fecha)),
                "archivos", Json.entero(cat.archivos.size()),
                "registrosTotales", Json.entero(cat.totalRegistros()),
                "registrosActivos", Json.entero(cat.totalActivos()),
                "eliminadosLogicos", Json.entero(cat.totalEliminados()),
                "tamanoDatos", Json.entero(cat.tamanoDatos()),
                "tamanoIndices", Json.entero(cat.tamanoIndices()),
                "generacionDatos", Json.entero(gen),
                "indices", Json.arreglo(indices));
        return Json.objeto("aplicacion", Json.quote("AquaData LSDFMS"), "version", Json.quote("2.0"),
                "formato", Json.entero(Formato.VERSION), "repositorio", repo, "entorno", entornoJson(),
                "operacion", OperacionManager.actualJson());
    }

    static String archivoObjetoJson(Metadata.InfoArchivo a) {
        return Json.objeto("num", Json.entero(a.num), "nombre", Json.quote(a.nombre), "tamano", Json.entero(a.tamano),
                "total", Json.entero(a.total), "eliminados", Json.entero(a.eliminados), "activos", Json.entero(a.activos()),
                "bytesEliminados", Json.entero(a.bytesEliminados), "generacion", Json.entero(a.generacion),
                "idMin", Json.entero(a.idMin), "idMax", Json.entero(a.idMax));
    }

    static String archivosJson(Path dir) {
        Metadata.Catalogo cat = catalogoOrNull(dir);
        if (cat == null) {
            return Json.objeto("archivos", "[]", "totalTamano", "0", "totalRegistros", "0", "totalActivos", "0");
        }
        List<String> items = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) items.add(archivoObjetoJson(a));
        return Json.objeto("archivos", Json.arreglo(items), "totalTamano", Json.entero(cat.tamanoDatos()),
                "totalRegistros", Json.entero(cat.totalRegistros()), "totalActivos", Json.entero(cat.totalActivos()));
    }

    static String archivoRegistrosJson(Path dir, int num, int limite) throws IOException {
        Metadata.Catalogo cat = Metadata.leer(dir);
        Metadata.InfoArchivo info = cat.archivo(num);
        if (info == null) throw new IllegalArgumentException("No existe el archivo F" + String.format("%03d", num) + ".dat");
        Path ruta = Metadata.rutaDatos(dir, num);
        CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
        List<String> regs = new ArrayList<>();
        try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
            byte[] b = in.buf;
            while (regs.size() < limite && in.siguiente()) {
                if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                byte[] reg = new byte[in.len];
                System.arraycopy(b, in.pos, reg, 0, in.len);
                regs.add(registroJson(reg, Formato.ubicacion(num, in.offset)));
            }
        }
        return Json.objeto("archivo", archivoObjetoJson(info), "registros", Json.arreglo(regs), "leidos", Json.entero(regs.size()));
    }

    // ------------------------------------------------------------------ indices / estaciones

    static String indicesJson(Path dir) {
        Metadata.Catalogo cat = catalogoOrNull(dir);
        long gen = 0;
        if (cat != null) {
            try {
                gen = Metadata.generacionActual(dir, cat);
            } catch (IOException e) {
                gen = 0;
            }
        }
        List<String> items = new ArrayList<>();
        boolean completos = cat != null;
        for (int c = 0; c < Formato.CAMPOS.length; c++) {
            Metadata.InfoIndice ii = cat == null ? null : cat.indice(Formato.CAMPOS[c]);
            boolean construido = ii != null;
            boolean actualizado = construido && ii.generacion == gen
                    && Metadata.particionesIndice(dir, c) == ii.particiones;
            completos &= construido && actualizado;
            items.add(Json.objeto("campo", Json.quote(Formato.CAMPOS[c]),
                    "archivo", Json.quote("indice_" + Formato.CAMPOS[c] + "_pNN.idx"),
                    "tipo", Json.quote(Formato.TIPOS_INDICE[c]),
                    "proposito", Json.quote(Formato.PROPOSITOS_INDICE[c]),
                    "construido", Json.booleano(construido), "actualizado", Json.booleano(actualizado),
                    "particiones", Json.entero(construido ? ii.particiones : 0),
                    "entradas", Json.entero(construido ? ii.entradas : 0),
                    "tamano", Json.entero(construido ? ii.tamano : 0),
                    "generacion", Json.entero(construido ? ii.generacion : 0)));
        }
        return Json.objeto("generacionDatos", Json.entero(gen), "indices", Json.arreglo(items),
                "completos", Json.booleano(completos));
    }

    static String estacionesJson(Path dir) throws IOException {
        Metadata.Catalogo cat = catalogoOrNull(dir);
        if (cat == null) return Json.objeto("estaciones", "[]", "total", "0");
        List<byte[]> registrosEstacion = new ArrayList<>();
        long[] offsetsEstacion = new long[0];
        boolean porIndice = false;
        try (Indice idxParam = Indice.abrir(dir, Formato.CAMPO_PARAMETRO)) {
            Indice.ResultadoClave rc = idxParam.buscarConLimite(0, 500);
            for (int i = 0; i < rc.ubicaciones.n; i++) {
                try {
                    byte[] reg = Metadata.leerRegistro(dir, rc.ubicaciones.datos[i]);
                    if (reg[Formato.OFF_MARCA] == Formato.ACTIVO && reg[Formato.OFF_TIPO] == Formato.TIPO_ESTACION) {
                        registrosEstacion.add(reg);
                    }
                } catch (IOException e) {
                    // referencia invalida: se ignora el registro y el verificador reporta el indice
                }
            }
            porIndice = true;
        } catch (IOException e) {
            porIndice = false;
        }
        if (!porIndice) {
            for (Metadata.InfoArchivo a : cat.archivos) {
                Path ruta = Metadata.rutaDatos(dir, a.num);
                CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
                try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
                    byte[] b = in.buf;
                    while (in.siguiente()) {
                        if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                        if (b[in.pos + Formato.OFF_TIPO] != Formato.TIPO_ESTACION) continue;
                        byte[] reg = new byte[in.len];
                        System.arraycopy(b, in.pos, reg, 0, in.len);
                        registrosEstacion.add(reg);
                    }
                }
            }
        }
        Indice porEstacion = null;
        try {
            porEstacion = Indice.abrir(dir, Formato.CAMPO_ESTACION);
        } catch (IOException e) {
            porEstacion = null;
        }
        List<String> items = new ArrayList<>();
        Map<Long, Boolean> vistos = new LinkedHashMap<>();
        try {
            for (byte[] reg : registrosEstacion) {
                Registro r = Registro.decodificar(reg, 0);
                if (vistos.containsKey(r.id)) continue;
                // deduplicar por codigo de estacion (si existiera mas de un registro de catalogo)
                boolean dup = false;
                for (String existente : items) if (existente.contains("\"codigo\":" + r.estacion + ",")) dup = true;
                if (dup) continue;
                vistos.put(r.id, true);
                String registros = "null";
                if (porEstacion != null) {
                    try {
                        registros = Json.entero(porEstacion.contar(r.estacion));
                    } catch (IOException e) {
                        registros = "null";
                    }
                }
                items.add(Json.objeto("codigo", Json.entero(r.estacion), "nombre", Json.quote(r.nombre),
                        "distrito", Json.quote(r.distrito), "cuenca", Json.entero(r.cuenca),
                        "cuencaNombre", Json.quote(Dominio.nombreCuenca(r.cuenca)),
                        "altitud", Json.entero(r.altitud), "latitud", Json.numero(r.latitudE6 / 1e6),
                        "longitud", Json.numero(r.longitudE6 / 1e6), "descripcion", Json.quote(r.descripcion),
                        "registros", registros));
            }
        } finally {
            if (porEstacion != null) porEstacion.close();
        }
        return Json.objeto("estaciones", Json.arreglo(items), "total", Json.entero(items.size()));
    }

    // ------------------------------------------------------------------ registros / consultas

    static String registroJson(byte[] reg, long ubicacion) {
        Registro r = Registro.decodificar(reg, 0);
        int num = Formato.archivoDe(ubicacion);
        long off = Formato.offsetDe(ubicacion);
        String ubic = Json.objeto("archivo", Json.entero(num), "archivoNombre", Json.quote(Metadata.nombreDatos(num)),
                "offset", Json.entero(off));
        String nivelJson = "null";
        String nivelNombreJson = "null";
        String detalle;
        if (r.tipo == Formato.TIPO_MEDICION) {
            nivelJson = Json.entero(r.nivel);
            nivelNombreJson = Json.quote(Dominio.nombreNivelDisplay(r.nivel));
            detalle = Json.objeto("valor", numeroJson(r.valor), "unidad", Json.quote(r.unidad),
                    "metodo", Json.quote(r.metodo), "observacion", Json.quote(r.observacion));
        } else if (r.tipo == Formato.TIPO_ESTACION) {
            detalle = Json.objeto("altitud", Json.entero(r.altitud), "latitud", Json.numero(r.latitudE6 / 1e6),
                    "longitud", Json.numero(r.longitudE6 / 1e6), "nombre", Json.quote(r.nombre),
                    "distrito", Json.quote(r.distrito), "descripcion", Json.quote(r.descripcion));
        } else {
            nivelJson = Json.entero(r.nivel);
            nivelNombreJson = Json.quote(Dominio.nombreNivelDisplay(r.nivel));
            detalle = Json.objeto("nivel", Json.entero(r.nivel), "nivelNombre", Json.quote(Dominio.nombreNivelDisplay(r.nivel)),
                    "mensaje", Json.quote(r.mensaje), "accion", Json.quote(r.accion));
        }
        return Json.objeto(
                "ubicacion", ubic,
                "id", Json.entero(r.id),
                "tipo", Json.quote(Formato.TIPOS[r.tipo]),
                "tipoCodigo", Json.entero(r.tipo),
                "marca", Json.quote(r.marca == Formato.ELIMINADO ? "ELIMINADO" : "ACTIVO"),
                "marcaCodigo", Json.entero(r.marca),
                "estacion", Json.entero(r.estacion),
                "estacionNombre", Json.quote(Dominio.nombreEstacion((int) r.estacion)),
                "parametro", Json.entero(r.parametro),
                "parametroNombre", Json.quote(Dominio.nombreParametro(r.parametro)),
                "cuenca", Json.entero(r.cuenca),
                "cuencaNombre", Json.quote(Dominio.nombreCuenca(r.cuenca)),
                "timestamp", Json.entero(r.ts),
                "fecha", Json.quote(Registro.fecha(r.ts)),
                "longitud", Json.entero(r.longitud),
                "resumen", Json.quote(r.descripcionCorta()),
                "nivel", nivelJson,
                "nivelNombre", nivelNombreJson,
                "detalle", detalle);
    }

    private static String numeroJson(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "null";
        return Double.toString(v);
    }

    private static long numeroRequerido(Map<String, String> q, String clave) {
        String v = q.get(clave);
        if (v == null || v.isBlank()) throw new IllegalArgumentException("Falta el parametro '" + clave + "'");
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("El parametro '" + clave + "' debe ser un numero entero: " + v);
        }
    }

    static String consultarJson(Path dir, Map<String, String> q) throws IOException {
        long t0 = System.nanoTime();
        String campoTexto = q.get("campo");
        if (campoTexto == null || campoTexto.isBlank()) {
            throw new IllegalArgumentException("Falta el parametro 'campo' (id, estacion, parametro, fecha o cuenca)");
        }
        int campo = Formato.codigoCampo(campoTexto);
        int limite;
        try {
            limite = q.containsKey("limite") && !q.get("limite").isBlank() ? Integer.parseInt(q.get("limite").trim()) : 50;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("El parametro 'limite' debe ser un entero");
        }
        if (limite < 1 || limite > 200) throw new IllegalArgumentException("limite debe estar entre 1 y 200");

        String claveJson = "null";
        String desdeJson = "null";
        String hastaJson = "null";
        long clave = 0, desde = 0, hasta = 0;
        boolean rango = campo == Formato.CAMPO_FECHA;
        if (rango) {
            if (q.get("desde") != null && !q.get("desde").isBlank()) {
                desde = Fechas.parseInstante(q.get("desde"));
                desdeJson = Json.quote(q.get("desde").trim());
            } else {
                desde = 0;
            }
            if (q.get("hasta") != null && !q.get("hasta").isBlank()) {
                hasta = Fechas.parseFin(q.get("hasta"));
                hastaJson = Json.quote(q.get("hasta").trim());
            } else {
                hasta = Long.MAX_VALUE;
            }
            if (hasta < desde) throw new IllegalArgumentException("'desde' debe ser anterior o igual a 'hasta'");
        } else {
            clave = numeroRequerido(q, "clave");
            claveJson = Json.entero(clave);
        }

        List<String> resultados = new ArrayList<>();
        long total = 0, omitidos = 0;
        boolean truncado = false;
        try (Indice idx = Indice.abrir(dir, campo)) {
            if (campo == Formato.CAMPO_ID) {
                long ub = idx.buscar(clave);
                if (ub >= 0) {
                    byte[] reg = Metadata.leerRegistro(dir, ub);
                    if (reg[Formato.OFF_MARCA] == Formato.ACTIVO) {
                        resultados.add(registroJson(reg, ub));
                        total = 1;
                    } else {
                        omitidos = 1;
                    }
                }
            } else if (rango) {
                Indice.ResultadoRango rr = idx.buscarRango(desde, hasta, limite);
                truncado = rr.truncado;
                for (int i = 0; i < rr.ubicaciones.n; i++) {
                    long ub = rr.ubicaciones.datos[i];
                    byte[] reg = Metadata.leerRegistro(dir, ub);
                    if (reg[Formato.OFF_MARCA] == Formato.ACTIVO) resultados.add(registroJson(reg, ub));
                    else omitidos++;
                }
                total = resultados.size();
            } else {
                Indice.ResultadoClave rc = idx.buscarConLimite(clave, limite);
                total = rc.total;
                truncado = rc.total > rc.mostrados;
                for (int i = 0; i < rc.ubicaciones.n; i++) {
                    long ub = rc.ubicaciones.datos[i];
                    byte[] reg = Metadata.leerRegistro(dir, ub);
                    if (reg[Formato.OFF_MARCA] == Formato.ACTIVO) resultados.add(registroJson(reg, ub));
                    else omitidos++;
                }
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            String consulta = Json.objeto("campo", Json.quote(Formato.CAMPOS[campo]), "clave", claveJson,
                    "desde", desdeJson, "hasta", hastaJson, "limite", Json.entero(limite));
            String indiceObj = Json.objeto("entradas", Json.entero(idx.entradas), "particiones", Json.entero(idx.particiones));
            return Json.objeto(
                    "consulta", consulta,
                    "total", Json.entero(total),
                    "mostrados", Json.entero(resultados.size()),
                    "truncado", Json.booleano(truncado),
                    "lecturasIndice", Json.entero(idx.sondeos),
                    "ms", Json.entero(ms),
                    "omitidosEliminados", Json.entero(omitidos),
                    "indice", indiceObj,
                    "resultados", Json.arreglo(resultados));
        }
    }

    // ------------------------------------------------------------------ historial / reportes

    static String historialJson(Path resultadosDir, int limite) {
        return Historial.arregloJson(resultadosDir, Math.max(0, Math.min(1000, limite)));
    }

    static String benchmarkJson(Path resultadosDir) {
        Path csv = resultadosDir.resolve("benchmark.csv");
        if (!Files.exists(csv)) return Json.objeto("disponible", "false", "filas", "[]");
        try {
            List<String> lineas = Files.readAllLines(csv, StandardCharsets.UTF_8);
            if (lineas.size() < 2) return Json.objeto("disponible", "false", "filas", "[]");
            List<String> filas = new ArrayList<>();
            for (int i = 1; i < lineas.size(); i++) {
                String l = lineas.get(i).trim();
                if (l.isEmpty()) continue;
                String[] p = l.split(",");
                if (p.length < 9) continue;
                filas.add(Json.objeto(
                        "hilos", Json.entero(Long.parseLong(p[0].trim())),
                        "indexMs", Json.entero(Long.parseLong(p[1].trim())),
                        "indexFase1Ms", Json.entero(Long.parseLong(p[2].trim())),
                        "indexFase2Ms", Json.entero(Long.parseLong(p[3].trim())),
                        "indexSpeedup", p[4].trim(),
                        "indexEficiencia", p[5].trim(),
                        "packMs", Json.entero(Long.parseLong(p[6].trim())),
                        "packSpeedup", p[7].trim(),
                        "packEficiencia", p[8].trim()));
            }
            return Json.objeto("disponible", "true", "filas", Json.arreglo(filas));
        } catch (Exception e) {
            return Json.objeto("disponible", "false", "filas", "[]");
        }
    }

    static String e2eJson(Path resultadosDir) {
        Path ruta = resultadosDir.resolve("e2e_aquadata.txt");
        if (!Files.exists(ruta)) return Json.objeto("disponible", "false");
        try {
            String texto = Files.readString(ruta, StandardCharsets.UTF_8);
            String resultado = "DESCONOCIDO";
            String fecha = "";
            for (String l : texto.split("\\R")) {
                String t = l.trim();
                if (t.startsWith("RESULTADO:")) resultado = t.substring("RESULTADO:".length()).trim();
                if (t.startsWith("Fecha")) {
                    int idx = t.indexOf(':');
                    if (idx >= 0) fecha = t.substring(idx + 1).trim();
                }
            }
            return Json.objeto("disponible", "true", "resultado", Json.quote(resultado), "fecha", Json.quote(fecha),
                    "archivo", Json.quote("resultados/" + ruta.getFileName()), "texto", Json.quote(texto));
        } catch (IOException e) {
            return Json.objeto("disponible", "false");
        }
    }

    static String artefactosJson(Path resultadosDir) {
        List<String> items = new ArrayList<>();
        if (resultadosDir != null && Files.isDirectory(resultadosDir)) {
            try (var lista = Files.list(resultadosDir)) {
                List<Path> paths = new ArrayList<>();
                for (Path p : (Iterable<Path>) lista::iterator) if (Files.isRegularFile(p)) paths.add(p);
                paths.sort((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString()));
                for (Path p : paths) {
                    items.add(Json.objeto("nombre", Json.quote(p.getFileName().toString()),
                            "tamano", Json.entero(Files.size(p)),
                            "modificado", Json.quote(Fechas.formatear(Files.getLastModifiedTime(p).toMillis()))));
                }
            } catch (IOException e) {
                // lista vacia si no se puede leer
            }
        }
        return Json.objeto("artefactos", Json.arreglo(items));
    }

    // ------------------------------------------------------------------ config / monitoreo

    static String configJson(Path dir, Path resultadosDir, int puerto) {
        Runtime rt = Runtime.getRuntime();
        int cores = rt.availableProcessors();
        return Json.objeto(
                "directorioDatos", Json.quote(dir.toAbsolutePath().normalize().toString()),
                "directorioResultados", Json.quote(resultadosDir.toAbsolutePath().normalize().toString()),
                "puerto", Json.entero(puerto),
                "hilosDisponibles", Json.entero(cores),
                "hilosPorDefecto", Json.entero(Math.max(1, cores)),
                "version", Json.quote("2.0"),
                "java", Json.quote(System.getProperty("java.version")),
                "so", Json.quote(System.getProperty("os.name") + " " + System.getProperty("os.version")),
                "topologia", Json.quote("Un servidor con paralelismo multihilo explicito (topologia cloud multi-nodo pendiente de confirmacion)"),
                "parametros", parametrosJson(),
                "cuencas", cuencasJson(),
                "niveles", nivelesJson(),
                "procedenciaDatos", Json.quote(PROCEDENCIA));
    }

    private static Double cargaSistema() {
        try {
            Object os = ManagementFactory.getOperatingSystemMXBean();
            java.lang.reflect.Method m = os.getClass().getMethod("getCpuLoad");
            Object v = m.invoke(os);
            if (v instanceof Double) {
                double d = (Double) v;
                return d >= 0 && d <= 1 ? d : null;
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    static String monitoreoJson(Path resultadosDir) {
        Runtime rt = Runtime.getRuntime();
        ThreadMXBean th = ManagementFactory.getThreadMXBean();
        long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
        Double carga = cargaSistema();
        return Json.objeto(
                "nucleos", Json.entero(rt.availableProcessors()),
                "hilosJvmActivos", Json.entero(th.getThreadCount()),
                "picoHilosJvm", Json.entero(th.getPeakThreadCount()),
                "memoriaHeapUsadaMB", Json.entero((rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)),
                "memoriaHeapMaxMB", Json.entero(rt.maxMemory() / (1024 * 1024)),
                "tiempoActivoMs", Json.entero(uptime),
                "cargaSistema", carga == null ? "null" : Json.numero(carga),
                "operacion", OperacionManager.actualJson(),
                "ultimasOperaciones", Historial.arregloJson(resultadosDir, 10));
    }
}
