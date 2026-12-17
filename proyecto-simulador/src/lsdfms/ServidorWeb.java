package lsdfms;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;

/**
 * Backend HTTP de AquaData LSDFMS (JDK com.sun.net.httpserver, sin librerias).
 * Sirve la interfaz estatica de web/ y la API /api/... descrita en
 * docs/CONTRATO_API.md. La API solo coordina: INDEX, PACK, purga, etc. son
 * las mismas clases del motor que usa la linea de comandos.
 *
 * Las solicitudes HTTP se atienden con un pool de hilos del servidor
 * (paralelismo implicito); las operaciones del LSDFMS usan PoolHilos
 * (paralelismo explicito) en un hilo de operacion aparte.
 */
final class ServidorWeb {
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(Dominio.LIMA);
    private static final DateTimeFormatter LOCAL =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(Dominio.LIMA);
    private static final int NUCLEOS = Runtime.getRuntime().availableProcessors();
    private static final String[] CPU = leerCpu();
    /** Muestras de CPU cada 2 s durante los ultimos 6 minutos: {epoch ms, sistema, proceso}. */
    private static final int MUESTRAS_CPU = 180;

    private final Path dir, resultados, web, dirBenchmark;
    private final String host, token, entorno;
    /** Nombres aceptados en la cabecera Host (defensa contra DNS rebinding): loopback mas AQUADATA_HOSTS. */
    private final java.util.Set<String> hostsPermitidos;
    private final java.util.ArrayDeque<double[]> historialCpu = new java.util.ArrayDeque<>();
    private final int puerto;
    private final Operaciones ops;
    private volatile int puertoReal;

    /** Error con codigo HTTP y cuerpo JSON. */
    static final class ErrorHttp extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int codigo;
        final Map<String, Object> extra;

        ErrorHttp(int codigo, String mensaje) {
            this(codigo, mensaje, null);
        }

        ErrorHttp(int codigo, String mensaje, Map<String, Object> extra) {
            super(mensaje);
            this.codigo = codigo;
            this.extra = extra;
        }
    }

    private interface Lectura {
        Object leer() throws Exception;
    }

    private ServidorWeb(Path dir, Map<String, String> o, String token) {
        this.dir = dir;
        this.host = o.getOrDefault("host", env("AQUADATA_HOST", "127.0.0.1"));
        this.puerto = Integer.parseInt(o.getOrDefault("puerto", env("AQUADATA_PORT", "8080")));
        this.resultados = Paths.get(o.getOrDefault("resultados", env("AQUADATA_RESULTADOS", "resultados")));
        this.web = Paths.get(o.getOrDefault("web", env("AQUADATA_WEB", "web"))).toAbsolutePath().normalize();
        this.token = token;
        if (token != null && !token.matches("[A-Za-z0-9_-]{16,}")) {
            throw new IllegalArgumentException("AQUADATA_TOKEN debe tener al menos 16 caracteres [A-Za-z0-9_-]");
        }
        this.hostsPermitidos = new java.util.HashSet<>(List.of("127.0.0.1", "localhost", "[::1]"));
        for (String h : env("AQUADATA_HOSTS", "").split(",")) {
            if (!h.isBlank()) hostsPermitidos.add(h.trim().toLowerCase());
        }
        this.entorno = env("AQUADATA_ENTORNO", null);
        String bench = env("AQUADATA_BENCH_DIR", null);
        this.dirBenchmark = bench == null ? null : validarDirBenchmark(Paths.get(bench), dir, resultados, web);
        this.ops = new Operaciones(resultados);
    }

    private static String env(String nombre, String defecto) {
        String v = System.getenv(nombre);
        return v == null || v.isBlank() ? defecto : v;
    }

    static HttpServer iniciar(Path dir, Map<String, String> o) throws Exception {
        return iniciar(dir, o, env("AQUADATA_TOKEN", null));
    }

    /** El token solo llega por variable de entorno (no por argumentos, que se ven en la lista de procesos). */
    static HttpServer iniciar(Path dir, Map<String, String> o, String token) throws Exception {
        ServidorWeb s = new ServidorWeb(dir, o, token);
        if (s.token == null && !esLoopback(s.host)) {
            throw new IllegalArgumentException("Para escuchar en " + s.host + " defina AQUADATA_TOKEN: las operaciones"
                    + " (PACK, purga, generar) modifican el repositorio y no pueden quedar abiertas en la red");
        }
        if (!esLoopback(s.host) && s.hostsPermitidos.size() == 3) {
            Consola.log("AVISO: escuchando en %s sin AQUADATA_HOSTS solo se aceptan peticiones dirigidas a localhost;"
                    + " defina AQUADATA_HOSTS con el nombre o la IP publica para acceder desde la red", s.host);
        }
        if (!Files.isDirectory(s.web)) throw new IOException("No existe la carpeta de la interfaz: " + s.web);
        java.nio.channels.FileChannel bloqueo = Metadata.bloquear(dir);
        if (Files.exists(dir.resolve(Metadata.ARCHIVO)) || Files.exists(Metadata.rutaDatos(dir, 1))) {
            try {
                for (String l : Recuperador.recuperar(dir)) Consola.log("ARRANQUE: %s", l);
            } catch (IOException e) {
                // El servidor arranca igual: desde la interfaz se puede regenerar o reintentar la recuperacion.
                Consola.log("ARRANQUE: recuperacion fallida: %s", e.getMessage());
            }
        }
        HttpServer http;
        try {
            http = HttpServer.create(new InetSocketAddress(s.host, s.puerto), 64);
        } catch (IOException e) {
            bloqueo.close();
            throw e;
        }
        BLOQUEOS.put(http, bloqueo);
        AtomicInteger n = new AtomicInteger();
        http.setExecutor(Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "http-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        }));
        s.puertoReal = http.getAddress().getPort();
        http.createContext("/", s::manejar);
        http.start();
        s.muestrearCpu();
        Consola.log("AquaData LSDFMS escuchando en http://%s:%d  (datos: %s, resultados: %s, interfaz: %s%s)", s.host,
                http.getAddress().getPort(), dir.toAbsolutePath(), s.resultados.toAbsolutePath(), s.web,
                s.token != null ? ", operaciones protegidas con AQUADATA_TOKEN" : "");
        return http;
    }

    /** El bloqueo del repositorio vive mientras viva el servidor; se guarda aqui para poder liberarlo al detenerlo. */
    private static final Map<HttpServer, java.nio.channels.FileChannel> BLOQUEOS =
            new java.util.concurrent.ConcurrentHashMap<>();

    static void detener(HttpServer http) throws IOException {
        http.stop(0);
        java.nio.channels.FileChannel bloqueo = BLOQUEOS.remove(http);
        if (bloqueo != null) bloqueo.close();
    }

    // ------------------------------------------------------------------ enrutamiento

    private void manejar(HttpExchange ex) {
        try {
            exigirHostLocal(ex);
            String ruta = ex.getRequestURI().getPath();
            String metodo = ex.getRequestMethod();
            if (ruta.equals("/health")) {
                json(ex, 200, Json.obj("ok", true, "aplicacion", "AquaData LSDFMS", "hora", ISO.format(Instant.now())));
            } else if (ruta.startsWith("/api/")) {
                Map<String, String> q = consulta(ex);
                if (metodo.equals("POST") && ruta.equals("/api/operaciones")) {
                    json(ex, 202, lanzar(ex));
                } else if (!metodo.equals("GET")) {
                    throw new ErrorHttp(405, "Método " + metodo + " no permitido en " + ruta);
                } else {
                    json(ex, 200, api(ruta, q));
                }
            } else if (metodo.equals("GET") || metodo.equals("HEAD")) {
                estatico(ex, ruta);
            } else {
                throw new ErrorHttp(405, "Método no permitido");
            }
        } catch (ErrorHttp e) {
            Map<String, Object> cuerpo = Json.obj("error", e.getMessage());
            if (e.extra != null) cuerpo.putAll(e.extra);
            responder(ex, e.codigo, cuerpo);
        } catch (IllegalArgumentException e) {
            responder(ex, 400, Json.obj("error", e.getMessage()));
        } catch (Exception e) {
            Consola.log("ERROR HTTP %s %s: %s", ex.getRequestMethod(), ex.getRequestURI(), e);
            responder(ex, 500, Json.obj("error", e.getMessage() != null ? e.getMessage() : e.toString()));
        } finally {
            ex.close();
        }
    }

    private void responder(HttpExchange ex, int codigo, Object cuerpo) {
        try {
            json(ex, codigo, cuerpo);
        } catch (IOException e) {
            Consola.log("No se pudo responder %s: %s", ex.getRequestURI(), e.getMessage());
        }
    }

    private Object api(String ruta, Map<String, String> q) throws Exception {
        String[] p = ruta.substring(5).split("/");
        switch (p[0]) {
            case "estado": return estado();
            case "archivos":
                if (p.length == 1) return archivos();
                if (p.length == 3 && p[2].equals("registros")) {
                    return conLectura(() -> registrosArchivo(entero(p[1], "archivo"), largo(q, "desde", 0),
                            (int) largo(q, "limite", 20)));
                }
                break;
            case "registro":
                return conLectura(() -> registroPorPosicion((int) largo(q, "archivo", 1), largo(q, "pos", 1)));
            case "esquema": return esquema();
            case "indices": return indices();
            case "consultas": return conLectura(() -> consultar(q));
            case "estaciones": return conLectura(this::estaciones);
            case "serie":
                return conLectura(() -> Analisis.serie(dir, largo(q, "estacion", 110), (int) largo(q, "parametro", 2),
                        (int) largo(q, "limite", 200)));
            case "ejemplo-indice":
                return conLectura(() -> {
                    infoArchivo((int) largo(q, "archivo", 1));
                    return Analisis.ejemploIndice(dir, (int) largo(q, "archivo", 1), largo(q, "desde", 13),
                            (int) largo(q, "n", 9), (int) largo(q, "paso", 37));
                });
            case "operacion": return ops.estadoJson();
            case "historial": return Json.obj("operaciones", ops.historial((int) largo(q, "limite", 50)));
            case "benchmark": return benchmark();
            case "e2e": return e2e();
            case "config": return config();
            case "monitoreo": return monitoreo();
            case "artefactos":
                if (p.length == 1) return artefactos();
                break;
            default:
        }
        throw new ErrorHttp(404, "No existe la ruta " + ruta);
    }

    /** Lectura de datos o indice: espera hasta 2 s si hay una operacion que esta modificando archivos. */
    private Object conLectura(Lectura l) throws Exception {
        Lock lock = Operaciones.CANDADO.readLock();
        if (!lock.tryLock(2, TimeUnit.SECONDS)) {
            Operaciones.Operacion op = ops.enCurso();
            throw new ErrorHttp(409, "Hay una operación " + (op != null ? op.tipo : "") + " modificando el repositorio;"
                    + " la consulta estará disponible al terminar", Json.obj("operacion", ops.estadoJson()));
        }
        try {
            return l.leer();
        } catch (IOException e) {
            if (e.getMessage() != null && (e.getMessage().contains("indice") || e.getMessage().contains("Ejecute"))) {
                throw new ErrorHttp(409, e.getMessage());
            }
            throw e;
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ lecturas

    private Map<String, Object> estado() throws Exception {
        Map<String, Object> repo = new LinkedHashMap<>();
        repo.put("ruta", dir.toAbsolutePath().toString());
        Metadata.Catalogo c = catalogo();
        repo.put("existe", c != null);
        if (c != null) {
            long gen = generacionDatos(c);
            repo.put("ultimaOperacion", c.operacion);
            repo.put("actualizado", LOCAL.format(Instant.ofEpochMilli(c.fecha)));
            repo.put("archivos", c.archivos.size());
            repo.put("registrosTotales", c.totalRegistros());
            repo.put("registrosActivos", c.totalRegistros() - c.totalEliminados());
            repo.put("eliminadosLogicos", c.totalEliminados());
            repo.put("tamanoDatos", c.tamanoDatos());
            repo.put("bytesRelleno", c.relleno());
            repo.put("bytesEliminados", c.bytesEliminados());
            repo.put("anchoRanura", c.archivos.isEmpty() ? Formato.ANCHO_RANURA : c.archivos.get(0).ancho);
            repo.put("tamanoIndice", Metadata.existeIndice(dir) ? c.tamanoIndice() : 0);
            repo.put("generacionDatos", gen);
            String problema = Indice.problema(dir);
            repo.put("indiceVigente", problema == null);
            repo.put("problemaIndice", problema);
        }
        return Json.obj("aplicacion", "AquaData LSDFMS", "version", "2.0", "formato", Formato.VERSION, "repositorio",
                repo,
                "entorno", entornoJson(), "operacion", ops.estadoJson());
    }

    private Metadata.Catalogo catalogo() throws IOException {
        if (!Files.exists(dir.resolve(Metadata.ARCHIVO))) return null;
        return Metadata.leer(dir);
    }

    private long generacionDatos(Metadata.Catalogo c) {
        long g = 0;
        for (Metadata.InfoArchivo a : c.archivos) g += a.generacion;
        return g;
    }

    private Map<String, Object> archivoJson(Metadata.InfoArchivo a) {
        return Json.obj("num", a.num, "nombre", a.nombre, "tamano", a.tamano, "total", a.total, "eliminados",
                a.eliminados,
                "activos", a.activos(), "anchoRanura", a.ancho, "bytesUtiles", a.bytesUtiles, "bytesRelleno",
                        a.relleno(),
                "bytesEliminados", a.eliminados * a.ancho, "generacion", a.generacion, "idMin", a.idMin, "idMax",
                        a.idMax);
    }

    private Map<String, Object> archivos() throws IOException {
        Metadata.Catalogo c = catalogo();
        List<Object> lista = new ArrayList<>();
        if (c != null) for (Metadata.InfoArchivo a : c.archivos) lista.add(archivoJson(a));
        return Json.obj("archivos", lista, "totalTamano", c == null ? 0 : c.tamanoDatos(),
                "totalRegistros", c == null ? 0 : c.totalRegistros(),
                "totalActivos", c == null ? 0 : c.totalRegistros() - c.totalEliminados(),
                "totalRelleno", c == null ? 0 : c.relleno());
    }

    private Metadata.InfoArchivo infoArchivo(int num) throws IOException {
        Metadata.Catalogo c = catalogo();
        if (c == null || num < 1 || num > c.archivos.size()) throw new ErrorHttp(404, "No existe el archivo " + num);
        return c.archivos.get(num - 1);
    }

    /** Ranuras [desde, desde + limite) del archivo, incluidas las de registros eliminados logicamente. */
    private Map<String, Object> registrosArchivo(int num, long desde, int limite) throws IOException {
        if (limite < 1 || limite > 200) throw new IllegalArgumentException("limite debe estar entre 1 y 200");
        Metadata.InfoArchivo a = infoArchivo(num);
        if (desde < 0 || desde > a.total) throw new IllegalArgumentException("desde fuera de rango (0.." + a.total + ")");
        Path ruta = Metadata.rutaDatos(dir, num);
        List<Object> regs = new ArrayList<>();
        long hasta = Math.min(a.total, desde + limite);
        try (LectorSecuencial in = new LectorSecuencial(ruta, "r", CabeceraArchivo.leer(ruta), desde, hasta)) {
            while (in.siguiente()) {
                regs.add(registroJson(Formato.ubicacion(num, in.offset), java.util.Arrays.copyOfRange(in.buf, in.pos,
                        in.pos + in.len), a.ancho));
            }
        }
        return Json.obj("archivo", archivoJson(a), "desde", desde, "registros", regs, "leidos", regs.size(),
                "siguiente", hasta < a.total ? hasta : null);
    }

    private Map<String, Object> registroPorPosicion(int num, long pos) throws IOException {
        Metadata.InfoArchivo a = infoArchivo(num);
        long u;
        try {
            u = Metadata.ubicacionPorPosicion(dir, num, pos);
        } catch (IOException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
        return Json.obj("formula", "offset = " + Formato.TAM_CABECERA + " + (" + pos + " - 1) x " + a.ancho + " = "
                + Formato.offsetDe(u), "registro", registroJson(u, Metadata.leerRegistro(dir, u), a.ancho));
    }

    static Map<String, Object> registroJson(long ubic, byte[] b, int ancho) {
        Registro r = Registro.decodificar(b, 0);
        Map<String, Object> detalle;
        switch (r.tipo) {
            case Formato.TIPO_MEDICION:
                detalle = Json.obj("valor", r.valor, "unidad", r.unidad, "metodo", r.metodo, "observacion",
                        r.observacion);
                break;
            case Formato.TIPO_ESTACION:
                detalle = Json.obj("altitud", r.altitud, "latitud", r.latitud, "longitud", r.longitud2, "nombre",
                        r.nombre,
                        "distrito", r.distrito, "descripcion", r.descripcion);
                break;
            default:
                detalle = Json.obj("nivel", r.nivel, "nivelNombre", Dominio.nombreNivel(r.nivel), "mensaje", r.mensaje,
                        "accion", r.accion);
        }
        int num = Formato.archivoDe(ubic);
        long off = Formato.offsetDe(ubic);
        return Json.obj("ubicacion", Json.obj("archivo", num, "archivoNombre", Metadata.nombreDatos(num), "offset", off,
                "posicion", (off - Formato.TAM_CABECERA) / ancho + 1),
                "id", r.id, "tipo", Formato.TIPOS[r.tipo], "tipoCodigo", (int) r.tipo,
                "marca", r.marca == Formato.ACTIVO ? "ACTIVO" : "ELIMINADO", "marcaCodigo", (int) r.marca,
                "estacion", r.estacion, "estacionNombre", Dominio.nombreEstacion(r.estacion),
                "parametro", r.parametro, "parametroNombre", Dominio.nombreParametro(r.parametro),
                "cuenca", r.cuenca, "cuencaNombre", Dominio.nombreCuenca(r.cuenca),
                "timestamp", r.ts, "fecha", r.fecha(), "longitud", r.longitud, "relleno", ancho - r.longitud,
                "resumen", r.resumen(), "nivel", r.nivel < 0 ? null : r.nivel,
                "nivelNombre", r.nivel < 0 ? null : Dominio.nombreNivel(r.nivel), "detalle", detalle);
    }

    private Map<String, Object> esquema() {
        List<Object> esq = new ArrayList<>();
        for (String[] e : Metadata.ESQUEMA) esq.add(Json.obj("registro", e[0], "campo", e[1], "tipo", e[2],
                "descripcion", e[3]));
        List<Object> niveles = new ArrayList<>();
        for (int i = 0; i < Dominio.NIVELES.length; i++) niveles.add(Json.obj("codigo", i, "nombre",
                Dominio.NIVELES[i]));
        return Json.obj("formato", Json.obj("magic", "AQDF", "version", Formato.VERSION, "cabeceraBytes",
                Formato.TAM_CABECERA, "anchoRanura", Formato.ANCHO_RANURA, "maxMedicion", Formato.MAX_MEDICION,
                "maxEstacion", Formato.MAX_ESTACION, "maxAlerta", Formato.MAX_ALERTA),
                "esquema", esq, "parametros", parametros(), "cuencas", cuencas(), "niveles", niveles,
                "indicesConfig", indicesConfig(), "procedenciaDatos", Dominio.PROCEDENCIA);
    }

    private static List<Object> parametros() {
        List<Object> l = new ArrayList<>();
        for (Dominio.Parametro p : Dominio.PARAMETROS) {
            l.add(Json.obj("codigo", p.codigo, "nombre", p.nombre, "unidad", p.unidad, "metodo", p.metodo,
                    "descripcion", p.descripcion, "umbral", p.umbral));
        }
        return l;
    }

    private static List<Object> cuencas() {
        List<Object> l = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            l.add(Json.obj("codigo", i, "nombre", Dominio.CUENCAS[i], "descripcion", Dominio.DESCRIPCION_CUENCAS[i]));
        }
        return l;
    }

    private static final String[][] PROPOSITO = {
        {"primaria única", "Ficha de un registro por su id"},
        {"secundaria", "Historial de un punto de muestreo"},
        {"secundaria", "Mediciones de un parámetro (0 = fichas de estación)"},
        {"secundaria ordenada", "Qué se midió en un rango de fechas"},
        {"secundaria", "Registros de la Cuenca Alta, Media o Baja"},
    };

    private static List<Object> indicesConfig() {
        List<Object> l = new ArrayList<>();
        for (int c = 0; c < Formato.CAMPOS.length; c++) {
            l.add(Json.obj("campo", Formato.CAMPOS[c], "tipo", PROPOSITO[c][0], "proposito", PROPOSITO[c][1],
                    "hilo", "indice-" + Formato.CAMPOS[c]));
        }
        return l;
    }

    private Map<String, Object> indices() throws IOException {
        Metadata.Catalogo c = catalogo();
        long gen = c == null ? 0 : generacionDatos(c);
        List<Object> lista = new ArrayList<>();
        // El catalogo describe el indice que habia al grabarse; la vigencia se comprueba sobre indice.idx.
        String problema = c == null ? "No hay repositorio" : Indice.problema(dir);
        boolean existe = c != null && Metadata.existeIndice(dir);
        boolean completos = c != null && !c.indices.isEmpty() && problema == null;
        for (int i = 0; i < Formato.CAMPOS.length; i++) {
            Metadata.InfoIndice ii = !existe || c.indices.size() <= i ? null : c.indices.get(i);
            boolean actualizado = ii != null && problema == null;
            completos &= actualizado;
            lista.add(Json.obj("campo", Formato.CAMPOS[i], "archivo", Metadata.INDICE, "tipo", PROPOSITO[i][0],
                    "proposito", PROPOSITO[i][1], "hilo", "indice-" + Formato.CAMPOS[i], "construido", ii != null,
                    "actualizado", actualizado, "entradas", ii == null ? 0 : ii.entradas,
                    "tamano", ii == null ? 0 : ii.tamano, "generacion", ii == null ? null : ii.generacion));
        }
        return Json.obj("generacionDatos", gen, "archivo", Metadata.INDICE, "tamanoArchivo",
                existe ? c.tamanoIndice() : 0,
                "indices", lista, "completos", completos, "problema", problema);
    }

    private Map<String, Object> consultar(Map<String, String> q) throws IOException {
        String nombre = q.get("campo");
        if (nombre == null) throw new IllegalArgumentException("Falta el parámetro campo");
        int campo = Formato.campo(nombre);
        int limite = (int) largo(q, "limite", 50);
        if (limite < 1 || limite > 200) throw new IllegalArgumentException("limite debe estar entre 1 y 200");
        long saltar = largo(q, "saltar", 0);
        if (saltar < 0) throw new IllegalArgumentException("saltar no puede ser negativo");
        if (catalogo() == null) throw new ErrorHttp(409, "No hay repositorio: genere los datos primero");
        long t0 = System.nanoTime();
        try (Indice idx = Indice.abrir(dir, campo)) {
            long desde, hasta;
            if (campo == Formato.CAMPO_FECHA) {
                desde = q.containsKey("desde") && !q.get("desde").isBlank() ? Dominio.parseFecha(q.get("desde"), false)
                        : idx.entradas == 0 ? 0 : idx.claveEn(0);
                hasta = q.containsKey("hasta") && !q.get("hasta").isBlank() ? Dominio.parseFecha(q.get("hasta"), true)
                        : idx.entradas == 0 ? 0 : idx.claveEn(idx.entradas - 1);
            } else {
                if (!q.containsKey("clave") || q.get("clave").isBlank()) throw new IllegalArgumentException("Falta la clave");
                desde = hasta = largo(q, "clave", 0);
            }
            long total = idx.contar(desde, hasta);
            int sondeosBusqueda = idx.sondeos;
            int lecturas = sondeosBusqueda;
            List<Object> res = new ArrayList<>();
            long examinados = 0, omitidos = 0;
            try (AccesoDirecto acceso = new AccesoDirecto(dir)) {
                while (res.size() < limite && saltar + examinados < total && examinados < 20_000) {
                    ListaLong u = idx.ubicaciones(desde, hasta, saltar + examinados, Math.min(500, limite * 2));
                    lecturas += idx.sondeos;
                    if (u.n == 0) break;
                    for (int i = 0; i < u.n && res.size() < limite; i++) {
                        examinados++;
                        byte[] reg = acceso.leer(u.datos[i]);
                        if (reg[Formato.OFF_MARCA] != Formato.ACTIVO) {
                            omitidos++;
                            continue;
                        }
                        res.add(registroJson(u.datos[i], reg, Formato.ANCHO_RANURA));
                    }
                }
            }
            long siguiente = saltar + examinados;
            return Json.obj("consulta", Json.obj("campo", Formato.CAMPOS[campo], "clave",
                    campo == Formato.CAMPO_FECHA ? null
                    : desde, "desde", campo == Formato.CAMPO_FECHA ? LOCAL.format(Instant.ofEpochMilli(desde)) : null,
                    "hasta", campo == Formato.CAMPO_FECHA ? LOCAL.format(Instant.ofEpochMilli(hasta)) : null,
                    "limite", limite, "saltar", saltar),
                    "total", total, "mostrados", res.size(), "truncado", siguiente < total,
                    "siguiente", siguiente < total ? siguiente : null, "lecturasIndice", lecturas,
                    "sondeosBusqueda", sondeosBusqueda,
                    "log2Entradas", Math.log(Math.max(1, idx.entradas)) / Math.log(2),
                    "ms", (System.nanoTime() - t0) / 1_000_000, "omitidosEliminados", omitidos,
                    "indice", Json.obj("entradas", idx.entradas, "columna", Formato.CAMPOS[campo]), "resultados", res);
        }
    }

    private Map<String, Object> estaciones() throws IOException {
        if (catalogo() == null) return Json.obj("estaciones", List.of(), "total", 0, "fuente", null);
        Map<Long, Registro> fichas = new LinkedHashMap<>();
        Map<Long, Long> conteos = new HashMap<>();
        String fuente;
        if (indiceVigente()) {
            fuente = "fichas leídas con la columna parametro = 0 del índice; conteos con la columna estacion";
            try (Indice par = Indice.abrir(dir, Formato.CAMPO_PARAMETRO); Indice est = Indice.abrir(dir,
                    Formato.CAMPO_ESTACION)) {
                ListaLong u = par.ubicaciones(0, 0, 0, 12);
                for (int i = 0; i < u.n; i++) {
                    Registro r = Registro.decodificar(Metadata.leerRegistro(dir, u.datos[i]), 0);
                    fichas.putIfAbsent(r.estacion, r);
                }
                for (Long e : fichas.keySet()) conteos.put(e, est.contar(e, e));
            }
        } else {
            fuente = "fichas leídas por acceso directo en las 12 primeras ranuras de F001.dat (el índice no está vigente)";
            for (int pos = 1; pos <= 12; pos++) {
                Registro r = Registro.decodificar(Metadata.leerRegistro(dir, Metadata.ubicacionPorPosicion(dir, 1,
                        pos)), 0);
                if (r.tipo == Formato.TIPO_ESTACION) fichas.putIfAbsent(r.estacion, r);
            }
        }
        List<Object> lista = new ArrayList<>();
        for (Registro r : fichas.values()) {
            lista.add(Json.obj("codigo", r.estacion, "nombre", r.nombre, "distrito", r.distrito, "cuenca", r.cuenca,
                    "cuencaNombre", Dominio.nombreCuenca(r.cuenca), "altitud", r.altitud, "latitud", r.latitud,
                    "longitud", r.longitud2, "descripcion", r.descripcion, "registros", conteos.get(r.estacion)));
        }
        return Json.obj("estaciones", lista, "total", lista.size(), "fuente", fuente);
    }

    private boolean indiceVigente() throws IOException {
        return catalogo() != null && Indice.problema(dir) == null;
    }

    private Map<String, Object> benchmark() throws IOException {
        Path csv = resultados.resolve("benchmark.csv");
        if (!Files.exists(csv)) return Json.obj("disponible", false, "filas", List.of());
        List<String> lineas = Files.readAllLines(csv, StandardCharsets.UTF_8);
        List<Object> filas = new ArrayList<>();
        String[] cab = lineas.get(0).split(",");
        for (String l : lineas.subList(1, lineas.size())) {
            if (l.isBlank()) continue;
            String[] v = l.split(",");
            Map<String, Object> f = new LinkedHashMap<>();
            for (int i = 0; i < cab.length && i < v.length; i++) {
                String k = camel(cab[i]);
                if (v[i].matches("-?\\d+")) f.put(k, Long.parseLong(v[i]));
                else if (v[i].matches("-?\\d+\\.\\d+")) f.put(k, Double.parseDouble(v[i]));
                else if (v[i].equals("true") || v[i].equals("false")) f.put(k, Boolean.parseBoolean(v[i]));
                else f.put(k, v[i]);
            }
            filas.add(f);
        }
        return Json.obj("disponible", true, "modificado", LOCAL.format(Files.getLastModifiedTime(csv).toInstant()),
                "filas", filas);
    }

    private static String camel(String s) {
        StringBuilder sb = new StringBuilder();
        boolean mayus = false;
        for (char c : s.toCharArray()) {
            if (c == '_') {
                mayus = true;
            } else {
                sb.append(mayus ? Character.toUpperCase(c) : c);
                mayus = false;
            }
        }
        return sb.toString();
    }

    private Map<String, Object> e2e() throws IOException {
        Path f = resultados.resolve("e2e_aquadata.txt");
        if (!Files.exists(f)) return Json.obj("disponible", false);
        String texto = Files.readString(f, StandardCharsets.UTF_8);
        String resultado = texto.contains("RESULTADO: PASS") ? "PASS" : texto.contains("RESULTADO: FAIL") ? "FAIL" : "INCOMPLETO";
        return Json.obj("disponible", true, "resultado", resultado,
                "fecha", LOCAL.format(Files.getLastModifiedTime(f).toInstant()), "archivo",
                        "resultados/e2e_aquadata.txt",
                "texto", texto);
    }

    private Map<String, Object> entornoJson() {
        Runtime rt = Runtime.getRuntime();
        return Json.obj("host", PruebaE2E.host(), "nucleos", NUCLEOS, "maxHilos", Main.MAX_HILOS,
                "nucleosFisicos", CPU[1] == null ? null : Integer.parseInt(CPU[1]), "cpu", CPU[0],
                "java", System.getProperty("java.version"),
                "so", System.getProperty("os.name") + " " + System.getProperty("os.version"),
                "arquitectura", System.getProperty("os.arch"), "memoriaMaxMB", rt.maxMemory() >> 20,
                "memoriaUsadaMB", (rt.totalMemory() - rt.freeMemory()) >> 20,
                "despliegue", entorno != null ? entorno : "local (AQUADATA_ENTORNO no definido)");
    }

    private Map<String, Object> config() {
        return Json.obj("directorioDatos", dir.toAbsolutePath().toString(),
                "directorioResultados", resultados.toAbsolutePath().toString(), "host", host, "puerto", puerto,
                "hilosDisponibles", NUCLEOS, "hilosPorDefecto", NUCLEOS, "version", "2.0",
                "operacionesProtegidas", token != null, "entorno", entornoJson(),
                "topologia", "Un servidor: el backend y los hilos de INDEX/PACK se ejecutan en la misma máquina ("
                        + procesadores() + "). Fase 1 de INDEX: paralelismo de datos; fase 2: un hilo por índice.",
                "directorioBenchmark", dirBenchmark == null ? null : dirBenchmark.toAbsolutePath().toString(),
                "anchoRanura", Formato.ANCHO_RANURA, "ranurasPorTarea", Indexador.RANURAS_POR_TAREA,
                "parametros", parametros(), "cuencas", cuencas(), "procedenciaDatos", Dominio.PROCEDENCIA);
    }

    private static String procesadores() {
        return CPU[1] == null ? NUCLEOS + " procesadores lógicos"
                : NUCLEOS + " procesadores lógicos sobre " + CPU[1] + " núcleos físicos";
    }

    /** Modelo de CPU y numero de nucleos fisicos segun /proc/cpuinfo (Linux); null donde no existe. */
    private static String[] leerCpu() {
        Path info = Paths.get("/proc/cpuinfo");
        if (!Files.isReadable(info)) return new String[2];
        try {
            String modelo = null, fisico = "0";
            java.util.Set<String> nucleos = new java.util.HashSet<>();
            for (String l : Files.readAllLines(info, StandardCharsets.UTF_8)) {
                int i = l.indexOf(':');
                if (i < 0) continue;
                String k = l.substring(0, i).trim(), v = l.substring(i + 1).trim();
                if (k.equals("model name") && modelo == null) modelo = v;
                else if (k.equals("physical id")) fisico = v;
                else if (k.equals("core id")) nucleos.add(fisico + ":" + v);
            }
            return new String[] {modelo, nucleos.isEmpty() ? null : String.valueOf(nucleos.size())};
        } catch (IOException e) {
            return new String[2];
        }
    }

    private void muestrearCpu() {
        java.lang.management.OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        if (!(os instanceof com.sun.management.OperatingSystemMXBean)) return;
        com.sun.management.OperatingSystemMXBean s = (com.sun.management.OperatingSystemMXBean) os;
        Thread t = new Thread(() -> {
            while (true) {
                double c = s.getCpuLoad(), p = s.getProcessCpuLoad();
                synchronized (historialCpu) {
                    if (historialCpu.size() == MUESTRAS_CPU) historialCpu.removeFirst();
                    historialCpu.addLast(new double[] {System.currentTimeMillis(), c, p});
                }
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "monitor-cpu");
        t.setDaemon(true);
        t.start();
    }

    private List<Object> historialCpu() {
        List<Object> l = new ArrayList<>();
        synchronized (historialCpu) {
            for (double[] m : historialCpu) {
                l.add(Json.obj("t", (long) m[0], "sistema", m[1] < 0 ? null : m[1], "proceso",
                        m[2] < 0 ? null : m[2]));
            }
        }
        return l;
    }

    private static final String[] PREFIJOS_HILOS = {"index-", "fusion-", "indice-", "pack-", "purga-", "verif-", "gen-",
        "servidor-", "cliente-", "operacion-", "http-"};

    private Map<String, Object> monitoreo() throws IOException {
        ThreadMXBean th = ManagementFactory.getThreadMXBean();
        Runtime rt = Runtime.getRuntime();
        java.lang.management.OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        Double cpuSistema = null, cpuProceso = null;
        Long memTotal = null, memLibre = null;
        if (os instanceof com.sun.management.OperatingSystemMXBean) {
            com.sun.management.OperatingSystemMXBean s = (com.sun.management.OperatingSystemMXBean) os;
            double c = s.getCpuLoad(), p = s.getProcessCpuLoad();
            cpuSistema = c < 0 ? null : c;
            cpuProceso = p < 0 ? null : p;
            memTotal = s.getTotalMemorySize() >> 20;
            memLibre = s.getFreeMemorySize() >> 20;
        }
        double carga = os.getSystemLoadAverage();
        List<Object> hilos = new ArrayList<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            for (String pre : PREFIJOS_HILOS) {
                if (t.getName().startsWith(pre)) {
                    hilos.add(Json.obj("nombre", t.getName(), "estado", t.getState().toString()));
                    break;
                }
            }
        }
        hilos.sort((a, b) -> ((String) ((Map<?, ?>) a).get("nombre")).compareTo((String) ((Map<?,
                ?>) b).get("nombre")));
        return Json.obj("nucleos", NUCLEOS, "hilosJvmActivos", th.getThreadCount(), "picoHilosJvm",
                th.getPeakThreadCount(),
                "memoriaHeapUsadaMB", (rt.totalMemory() - rt.freeMemory()) >> 20, "memoriaHeapMaxMB",
                        rt.maxMemory() >> 20,
                "memoriaSistemaMB", memTotal, "memoriaSistemaLibreMB", memLibre,
                "cpuSistema", cpuSistema, "cpuProceso", cpuProceso, "cargaSistema", carga < 0 ? null : carga,
                "discoLibreMB", dir.toAbsolutePath().toFile().getUsableSpace() >> 20,
                "discoTotalMB", dir.toAbsolutePath().toFile().getTotalSpace() >> 20,
                "tiempoActivoMs", ManagementFactory.getRuntimeMXBean().getUptime(), "hilos", hilos,
                "historialCpu", historialCpu(), "nucleosFisicos", CPU[1] == null ? null : Integer.parseInt(CPU[1]),
                "operacion", ops.estadoJson(), "ultimasOperaciones", ops.historial(10), "entorno", entornoJson());
    }

    private Map<String, Object> artefactos() throws IOException {
        List<Object> l = new ArrayList<>();
        if (Files.isDirectory(resultados)) {
            try (var s = Files.list(resultados)) {
                for (Path p : (Iterable<Path>) s.sorted()::iterator) {
                    if (!Files.isRegularFile(p)) continue;
                    l.add(Json.obj("nombre", p.getFileName().toString(), "tamano", Files.size(p),
                            "modificado", LOCAL.format(Files.getLastModifiedTime(p).toInstant())));
                }
            }
        }
        return Json.obj("artefactos", l);
    }

    // ------------------------------------------------------------------ operaciones

    /**
     * Sin token el servidor solo escucha en loopback; aun asi un dominio ajeno
     * que resuelva a 127.0.0.1 (DNS rebinding) podria hablarle desde el
     * navegador. Por eso, en ese modo, Host debe ser exactamente una direccion
     * local con el puerto del servidor.
     */
    private void exigirHostLocal(HttpExchange ex) {
        String h = ex.getRequestHeaders().getFirst("Host");
        if (h == null || !hostPermitido(h)) throw new ErrorHttp(421, "Host no permitido: " + h);
    }

    /** Compara solo el nombre (sin puerto): un ataque de DNS rebinding llega con el nombre del atacante. */
    private boolean hostPermitido(String h) {
        String nombre = h.toLowerCase();
        int dosPuntos = nombre.lastIndexOf(':');
        if (dosPuntos > nombre.lastIndexOf(']')) nombre = nombre.substring(0, dosPuntos);
        return hostsPermitidos.contains(nombre);
    }

    private static boolean esLoopback(String host) {
        return host.equals("127.0.0.1") || host.equals("localhost") || host.equals("::1");
    }

    /**
     * Defensa de las operaciones que modifican el repositorio: exige JSON (un
     * formulario de otro sitio no puede enviarlo sin preflight CORS), rechaza
     * un Origin distinto del Host y, si hay AQUADATA_TOKEN, lo compara en
     * tiempo constante.
     */
    private void autorizar(HttpExchange ex) {
        String tipo = ex.getRequestHeaders().getFirst("Content-Type");
        if (tipo == null || !tipo.toLowerCase().startsWith("application/json")) {
            throw new ErrorHttp(415, "Las operaciones requieren Content-Type: application/json");
        }
        String origen = ex.getRequestHeaders().getFirst("Origin");
        if (origen != null) {
            String hostOrigen = origen.replaceFirst("^https?://", "");
            boolean valido = hostPermitido(hostOrigen) && hostOrigen.equals(ex.getRequestHeaders().getFirst("Host"));
            if (!valido) throw new ErrorHttp(403, "Origen no permitido: " + origen);
        }
        if (token != null) {
            String enviado = ex.getRequestHeaders().getFirst("X-AquaData-Token");
            if (enviado == null || !java.security.MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                    enviado.getBytes(StandardCharsets.UTF_8))) {
                throw new ErrorHttp(401, "Operación protegida: envíe la cabecera X-AquaData-Token");
            }
        }
    }

    private Map<String, Object> lanzar(HttpExchange ex) throws IOException {
        autorizar(ex);
        String texto;
        try (InputStream in = ex.getRequestBody()) {
            texto = new String(in.readNBytes(64 * 1024), StandardCharsets.UTF_8);
        }
        Object cuerpo = Json.parsear(texto.isBlank() ? "{}" : texto);
        if (!(cuerpo instanceof Map)) throw new IllegalArgumentException("El cuerpo debe ser un objeto JSON");
        @SuppressWarnings("unchecked")
        Map<String, Object> b = (Map<String, Object>) cuerpo;
        String tipo = String.valueOf(b.getOrDefault("tipo", "")).toLowerCase();
        // En benchmark "hilos" es una lista ("1,2,4"); se valida en su propio caso.
        int hilos = tipo.equals("benchmark") ? NUCLEOS : (int) num(b, "hilos", NUCLEOS, 1, Main.MAX_HILOS);
        boolean confirmado = Boolean.TRUE.equals(b.get("confirmar"));
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("hilos", hilos);
        Operaciones.Trabajo trabajo;
        boolean escritura = true;
        switch (tipo) {
            case "index":
                exigirRepositorio();
                trabajo = () -> {
                    Indexador.Resultado r = Indexador.construir(dir, hilos, true);
                    return new Object[] {String.format("INDEX: %,d registros × 5 columnas en %,d ms (fase 1: %,d ms en %d tramos;"
                            + " fase 2: %,d ms con un hilo por índice)", r.activos, r.msTotal, r.msFase1, r.tramos,
                                r.msFase2),
                        Operaciones.metricas("activos", r.activos, "tramos", r.tramos, "msTotal", r.msTotal,
                                "msFase1", r.msFase1, "msFase2", r.msFase2)};
                };
                break;
            case "verificar":
                exigirRepositorio();
                int paso = (int) num(b, "paso", 2000, 1, 1_000_000);
                params.put("paso", paso);
                escritura = false;
                trabajo = () -> {
                    Verificador.Resultado r = Verificador.ejecutar(dir, hilos, paso);
                    if (!r.ok) throw new IOException("Repositorio INCONSISTENTE: " + r.errores + " errores");
                    return new Object[] {String.format("VERIFICAR: repositorio consistente, %,d referencias comprobadas en %,d ms",
                            r.referencias, r.ms), Operaciones.metricas("activos", r.activos, "referencias",
                                    r.referencias,
                            "errores", r.errores, "detalle", r.detalle)};
                };
                break;
            case "recuperar":
                trabajo = () -> {
                    List<String> acciones = Recuperador.recuperar(dir);
                    for (String a : acciones) Consola.log("RECUPERAR: %s", a);
                    return new Object[] {"RECUPERAR: " + acciones.get(0), Operaciones.metricas("acciones", acciones)};
                };
                break;
            case "pack":
                exigirRepositorio();
                confirmar(confirmado, "PACK elimina físicamente los registros marcados");
                trabajo = () -> {
                    Compactador.Resultado r = Compactador.compactar(dir, hilos, false, true);
                    Consola.log("PACK terminado; reindexando en paralelo");
                    Indexador.Resultado ri = Indexador.construir(dir, hilos, true);
                    long quitados = r.registrosAntes - r.registrosDespues, liberados = r.bytesAntes - r.bytesDespues;
                    return new Object[] {String.format("PACK: %,d %s físicamente, %s recuperados en %,d ms;"
                            + " reindexación en %,d ms", quitados, quitados == 1 ? "registro eliminado" : "registros eliminados",
                            liberados < 1 << 20 ? String.format("%,d bytes", liberados) : Consola.mb(liberados), r.ms,
                            ri.msTotal),
                        Operaciones.metricas("eliminados", r.registrosAntes - r.registrosDespues, "bytesAntes",
                                r.bytesAntes,
                                "bytesDespues", r.bytesDespues, "msPack", r.ms, "msReindexacion", ri.msTotal)};
                };
                break;
            case "purgar":
                exigirRepositorio();
                String criterio = String.valueOf(b.getOrDefault("criterio", ""));
                int cri = Eliminador.criterio(criterio);
                Object valor = b.get("valor");
                if (valor == null || String.valueOf(valor).isBlank()) throw new IllegalArgumentException("Falta el valor del criterio");
                long v = cri == 3 ? Dominio.parseFecha(String.valueOf(valor),
                        false) : Long.parseLong(String.valueOf(valor));
                params.put("criterio", Eliminador.CRITERIOS[cri]);
                params.put("valor", String.valueOf(valor));
                confirmar(confirmado, "La purga marca registros como eliminados");
                trabajo = () -> {
                    long[] t = Eliminador.purgar(dir, hilos, cri, v, true);
                    return new Object[] {String.format("PURGAR %s=%s: %,d registros marcados (%s de ranuras por recuperar con PACK);"
                            + " índice reconstruido sin ellos en %,d ms", Eliminador.CRITERIOS[cri], valor, t[0],
                            Consola.mb(t[2]), t[3]),
                        Operaciones.metricas("marcados", t[0], "bytesUtiles", t[1], "bytesRanuras", t[2],
                                "msReindexacion", t[3])};
                };
                break;
            case "eliminar":
                exigirRepositorio();
                long id = num(b, "id", -1, Long.MIN_VALUE, Long.MAX_VALUE);
                params.put("id", id);
                confirmar(confirmado, "Eliminar marca el registro como eliminado");
                trabajo = () -> {
                    long[] e = Eliminador.eliminarPorId(dir, id, hilos, true);
                    if (e[0] == 0) throw new IOException("No existe un registro activo con id " + id);
                    return new Object[] {String.format("ELIMINAR: registro %d marcado (eliminación lógica); índice"
                            + " reconstruido sin él en %,d ms", id, e[1]),
                        Operaciones.metricas("marcados", e[0], "msReindexacion", e[1])};
                };
                break;
            case "generar":
                int archivos = (int) num(b, "archivos", 5, 1, 999);
                int mb = (int) num(b, "mb", 16, 1, 1 << 16);
                long semilla = num(b, "semilla", 2026, Long.MIN_VALUE, Long.MAX_VALUE);
                long necesario = archivos * (long) mb << 20;
                long libre = dir.toAbsolutePath().toFile().getUsableSpace();
                if (necesario > libre * 0.9) {
                    throw new IllegalArgumentException("Espacio insuficiente: se necesitan " + Consola.mb(necesario)
                            + " y hay " + Consola.mb(libre) + " libres");
                }
                params.put("archivos", archivos);
                params.put("mb", mb);
                params.put("semilla", semilla);
                confirmar(confirmado, "Generar reemplaza todo el repositorio actual");
                trabajo = () -> {
                    Generador.generar(dir, archivos, mb * 1024L * 1024L, hilos, semilla);
                    Metadata.Catalogo c = Metadata.leer(dir);
                    return new Object[] {String.format("GENERAR: %d archivos, %,d registros, %s", archivos,
                            c.totalRegistros(),
                            Consola.mb(c.tamanoDatos())), Operaciones.metricas("registros", c.totalRegistros(),
                            "bytes", c.tamanoDatos(), "relleno", c.relleno())};
                };
                break;
            case "benchmark":
                exigirRepositorio();
                Object h = b.get("hilos");
                String lista = h instanceof List ? String.join(",",
                        ((List<?>) h).stream().map(String::valueOf).toList())
                        : h != null ? String.valueOf(h) : Main.listaHilos();
                int[] arr = Main.parsear(lista);
                int reps = (int) num(b, "repeticiones", 3, 1, 10);
                params.put("hilos", lista);
                params.put("repeticiones", reps);
                confirmar(confirmado, "El benchmark reconstruye el índice varias veces");
                // Con AQUADATA_BENCH_DIR se mide sobre una copia (p. ej. en tmpfs): el repositorio no se toca y
                // las consultas siguen disponibles mientras corre.
                escritura = dirBenchmark == null;
                if (dirBenchmark != null) params.put("copia", dirBenchmark.resolve(COPIA_BENCHMARK).toString());
                trabajo = () -> {
                    Path donde = dirBenchmark == null ? dir : copiarRepositorio(dirBenchmark);
                    boolean eq;
                    try {
                        eq = Benchmark.ejecutar(donde, arr, reps, resultados.resolve("benchmark.csv"));
                    } finally {
                        if (dirBenchmark != null) borrarCopia(dirBenchmark);
                    }
                    if (!eq) throw new IOException("El índice paralelo difiere del serial");
                    return new Object[] {"BENCHMARK " + lista + " hilos: indice paralelo identico al serial",
                        Operaciones.metricas("hilos", lista, "equivalente", true)};
                };
                break;
            case "e2e":
                int ea = (int) num(b, "archivos", 5, 2, 64);
                int emb = (int) num(b, "mb", 16, 2, 4096);
                params.put("archivos", ea);
                params.put("mb", emb);
                escritura = false; // trabaja en una carpeta aparte, no en el repositorio principal
                Path dirE2e = dir.toAbsolutePath().resolveSibling(dir.toAbsolutePath().getFileName() + "_e2e");
                trabajo = () -> {
                    boolean ok = PruebaE2E.ejecutar(dirE2e, ea, emb, 8, 120, hilos, 2026,
                            resultados.resolve("e2e_aquadata.txt"));
                    if (!ok) throw new IOException("La prueba E2E falló; ver resultados/e2e_aquadata.txt");
                    return new Object[] {"E2E: PASS (" + ea + " archivos x " + emb + " MB)",
                            Operaciones.metricas("resultado", "PASS")};
                };
                break;
            default:
                throw new IllegalArgumentException("Tipo de operación desconocido: '" + tipo + "'");
        }
        Operaciones.Operacion op = ops.lanzar(tipo.toUpperCase(), params, escritura, trabajo);
        if (op == null) throw new ErrorHttp(409, "Ya hay una operación en ejecución", Json.obj("operacion",
                ops.estadoJson()));
        return Json.obj("id", op.id, "tipo", op.tipo, "estado", op.estado);
    }

    /** Subcarpeta que el servidor crea dentro de AQUADATA_BENCH_DIR; solo ahi borra, y solo lo que copio. */
    private static final String COPIA_BENCHMARK = "copia-benchmark", MARCA_COPIA = ".aquadata-benchmark";

    /**
     * La copia del benchmark se borra al terminar, asi que su carpeta no puede coincidir con el repositorio,
     * los resultados o la interfaz, ni contenerlos o estar dentro de ellos.
     */
    static Path validarDirBenchmark(Path bench, Path... protegidas) {
        Path b = bench.toAbsolutePath().normalize();
        for (Path p : protegidas) {
            Path q = p.toAbsolutePath().normalize();
            if (b.startsWith(q) || q.startsWith(b)) {
                throw new IllegalArgumentException("AQUADATA_BENCH_DIR (" + b + ") no puede coincidir con " + q
                        + ", contenerla ni estar dentro de ella: la copia del benchmark se borra al terminar");
            }
        }
        return b;
    }

    private Path copiarRepositorio(Path base) throws IOException {
        Metadata.Catalogo c = Metadata.leer(dir);
        Path destino = base.resolve(COPIA_BENCHMARK);
        if (Files.isDirectory(destino) && !Files.exists(destino.resolve(MARCA_COPIA))) {
            try (var s = Files.list(destino)) {
                if (s.findAny().isPresent()) {
                    throw new IOException(destino + " existe, no está vacía y no la creó AquaData: no se usa para"
                            + " la copia del benchmark");
                }
            }
        }
        long libre = Files.createDirectories(destino).toFile().getUsableSpace();
        if (c.tamanoDatos() > libre * 0.8) {
            throw new IOException("No hay espacio para la copia del benchmark en " + destino + ": se necesitan "
                    + Consola.mb(c.tamanoDatos()) + " y hay " + Consola.mb(libre));
        }
        borrarCopia(base);
        Files.createDirectories(destino);
        Files.writeString(destino.resolve(MARCA_COPIA), "copia temporal del benchmark de AquaData\n");
        Consola.log("Copiando el repositorio a %s (%s) para medir sin tocar los datos principales",
                destino.toAbsolutePath(), Benchmark.almacenamiento(destino));
        for (int i = 1; i <= c.archivos.size(); i++) {
            Files.copy(Metadata.rutaDatos(dir, i), Metadata.rutaDatos(destino, i));
        }
        Files.copy(dir.resolve(Metadata.ARCHIVO), destino.resolve(Metadata.ARCHIVO));
        return destino;
    }

    /** Borra solo los archivos que generan la copia y el benchmark; cualquier otro queda y se informa. */
    private static void borrarCopia(Path base) throws IOException {
        Path d = base.resolve(COPIA_BENCHMARK);
        if (!Files.exists(d.resolve(MARCA_COPIA))) return;
        Indexador.borrarDirectorio(d.resolve(Indexador.DIR_RUNS));
        List<String> ajenos = new ArrayList<>();
        try (var s = Files.list(d)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                String n = p.getFileName().toString();
                if (n.matches("F\\d{3}\\.dat(\\.tmp)?") || n.equals(Metadata.ARCHIVO)
                        || n.equals(Metadata.ARCHIVO + ".tmp") || n.equals(Metadata.INDICE)
                        || n.equals(Metadata.INDICE + ".tmp")
                        || n.startsWith(Compactador.JOURNAL)) {
                    Files.delete(p);
                } else if (!n.equals(MARCA_COPIA)) {
                    ajenos.add(n);
                }
            }
        }
        if (!ajenos.isEmpty()) {
            Consola.log("La copia del benchmark en %s conserva archivos que no creó: %s", d, ajenos);
            return;
        }
        Files.delete(d.resolve(MARCA_COPIA));
        Files.delete(d);
    }

    private void exigirRepositorio() throws IOException {
        if (catalogo() == null) throw new ErrorHttp(409, "No hay repositorio: genere los datos primero");
    }

    private static void confirmar(boolean confirmado, String motivo) {
        if (!confirmado) throw new IllegalArgumentException(motivo + ": envíe \"confirmar\": true");
    }

    private static long num(Map<String, Object> b, String clave, long defecto, long min, long max) {
        Object v = b.get(clave);
        if (v == null || String.valueOf(v).isBlank()) {
            if (defecto < min) throw new IllegalArgumentException("Falta " + clave);
            return defecto;
        }
        long n;
        try {
            n = v instanceof Number ? ((Number) v).longValue() : Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(clave + " debe ser un entero");
        }
        if (n < min || n > max) throw new IllegalArgumentException(clave + " fuera de rango [" + min + ", " + max + "]");
        return n;
    }

    // ------------------------------------------------------------------ utilidades HTTP

    private static Map<String, String> consulta(HttpExchange ex) {
        Map<String, String> q = new HashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null) return q;
        for (String par : raw.split("&")) {
            if (par.isEmpty()) continue;
            int i = par.indexOf('=');
            String k = URLDecoder.decode(i < 0 ? par : par.substring(0, i), StandardCharsets.UTF_8);
            String v = i < 0 ? "" : URLDecoder.decode(par.substring(i + 1), StandardCharsets.UTF_8);
            q.put(k, v);
        }
        return q;
    }

    private static long largo(Map<String, String> q, String k, long defecto) {
        String v = q.get(k);
        if (v == null || v.isBlank()) return defecto;
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(k + " debe ser un entero");
        }
    }

    private static int entero(String v, String nombre) {
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(nombre + " debe ser un entero");
        }
    }

    private static void json(HttpExchange ex, int codigo, Object cuerpo) throws IOException {
        enviar(ex, codigo, "application/json; charset=utf-8", Json.escribir(cuerpo).getBytes(StandardCharsets.UTF_8));
    }

    private static void enviar(HttpExchange ex, int codigo, String tipo, byte[] datos) throws IOException {
        ex.getResponseHeaders().set("Content-Type", tipo);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        boolean head = ex.getRequestMethod().equals("HEAD");
        ex.sendResponseHeaders(codigo, head ? -1 : datos.length);
        if (!head) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(datos);
            }
        }
    }

    private void estatico(HttpExchange ex, String ruta) throws IOException {
        if (ruta.startsWith("/resultados/")) {
            String nombre = ruta.substring("/resultados/".length());
            if (!nombre.matches("[A-Za-z0-9._-]+")) throw new ErrorHttp(400, "Nombre de artefacto inválido");
            Path f = resultados.resolve(nombre);
            if (!Files.isRegularFile(f)) throw new ErrorHttp(404, "No existe el artefacto " + nombre);
            String tipo = nombre.endsWith(".png") ? "image/png" : "text/plain; charset=utf-8";
            enviar(ex, 200, tipo, Files.readAllBytes(f));
            return;
        }
        String rel = ruta.equals("/") ? "index.html" : ruta.substring(1);
        Path f = web.resolve(rel).normalize();
        if (!f.startsWith(web) || !Files.isRegularFile(f)) throw new ErrorHttp(404, "No existe " + ruta);
        String n = f.getFileName().toString();
        String tipo = n.endsWith(".html") ? "text/html; charset=utf-8"
                : n.endsWith(".css") ? "text/css; charset=utf-8"
                : n.endsWith(".js") ? "text/javascript; charset=utf-8"
                : n.endsWith(".svg") ? "image/svg+xml"
                : n.endsWith(".png") ? "image/png"
                : "application/octet-stream";
        enviar(ex, 200, tipo, Files.readAllBytes(f));
    }
}
