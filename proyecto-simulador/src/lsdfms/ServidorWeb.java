package lsdfms;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Servidor HTTP de AquaData LSDFMS construido sobre el HttpServer del JDK
 * (sin librerias externas): sirve la interfaz estatica de web/ y expone la
 * API JSON /api/... documentada en docs/CONTRATO_API.md.
 *
 * Las operaciones que lanza la API se ejecutan en segundo plano mediante
 * OperacionManager (una a la vez, con progreso y logs reales).
 */
final class ServidorWeb {
    private ServidorWeb() {}

    private static final int MAX_BODY = 64 * 1024;

    static HttpServer iniciar(Path dirDatos, Path dirResultados, Path dirWeb, String host, int puerto) throws IOException {
        Path web = dirWeb.toAbsolutePath().normalize();
        if (!Files.isDirectory(web)) {
            throw new IOException("No existe la carpeta de la interfaz web: " + web + " (use --web <carpeta>)");
        }
        Path datos = dirDatos.toAbsolutePath().normalize();
        Path resultados = dirResultados.toAbsolutePath().normalize();
        Files.createDirectories(resultados);
        HttpServer server = HttpServer.create(new InetSocketAddress(host, puerto), 64);
        final int puertoReal = server.getAddress().getPort();
        final int hilosDefault = Math.max(1, Runtime.getRuntime().availableProcessors());
        server.createContext("/", ex -> atender(ex, datos, resultados, web, puertoReal, hilosDefault));
        int pool = Math.max(4, Math.min(16, Runtime.getRuntime().availableProcessors()));
        server.setExecutor(Executors.newFixedThreadPool(pool, r -> {
            Thread t = new Thread(r, "http-aquadata");
            t.setDaemon(false);
            return t;
        }));
        server.start();
        Consola.log("Servidor web AquaData LSDFMS escuchando en http://%s:%d (datos=%s, resultados=%s, web=%s)",
                host, puertoReal, datos, resultados, web);
        return server;
    }

    private static void atender(HttpExchange ex, Path dir, Path resultados, Path web, int puerto, int hilosDefault) {
        String metodo = ex.getRequestMethod();
        String ruta = ex.getRequestURI().getPath();
        if (ruta == null) ruta = "/";
        try {
            if ("OPTIONS".equalsIgnoreCase(metodo)) {
                ex.getResponseHeaders().set("Allow", "GET, POST, OPTIONS");
                ex.sendResponseHeaders(204, -1);
                ex.close();
                return;
            }
            if (ruta.startsWith("/api/") || ruta.equals("/health")) {
                if (ruta.equals("/health")) {
                    if (!"GET".equalsIgnoreCase(metodo)) { error(ex, 405, "Metodo no permitido"); return; }
                    enviarJson(ex, 200, Json.objeto("ok", "true", "aplicacion", Json.quote("AquaData LSDFMS"),
                            "hora", Json.quote(Fechas.isoAhora())));
                    return;
                }
                if ("POST".equalsIgnoreCase(metodo)) {
                    if (ruta.equals("/api/operaciones")) {
                        postOperacion(ex, dir, resultados, hilosDefault);
                    } else {
                        error(ex, 405, "Metodo no permitido para " + ruta);
                    }
                    return;
                }
                if (!"GET".equalsIgnoreCase(metodo)) {
                    error(ex, 405, "Metodo no permitido");
                    return;
                }
                getApi(ex, ruta, dir, resultados, puerto);
                return;
            }
            if ("GET".equalsIgnoreCase(metodo) || "HEAD".equalsIgnoreCase(metodo)) {
                servirEstatico(ex, ruta, web, "HEAD".equalsIgnoreCase(metodo));
            } else {
                error(ex, 405, "Metodo no permitido");
            }
        } catch (IllegalArgumentException e) {
            error(ex, 400, e.getMessage() == null ? "Solicitud invalida" : e.getMessage());
        } catch (OperacionManager.OperacionEnCursoException e) {
            try {
                Map<String, String> cuerpo = new LinkedHashMap<>();
                String json = "{\"error\":" + Json.quote(e.getMessage()) + ",\"operacion\":" + OperacionManager.actualJson() + "}";
                enviarJson(ex, 409, json);
            } catch (IOException ex2) {
                cerrarSilencioso(ex);
            }
        } catch (IOException e) {
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            String lower = msg.toLowerCase(Locale.ROOT);
            int status;
            if (lower.contains("obsoleto") || lower.contains("indice") || lower.contains("metadata")) status = 409;
            else if (lower.contains("no existe")) status = 404;
            else status = 500;
            if (status == 500) Consola.log("ERROR HTTP %s %s: %s", metodo, ruta, msg);
            error(ex, status, msg);
        } catch (Throwable e) {
            Consola.log("ERROR HTTP %s %s: %s", metodo, ruta, e.toString());
            error(ex, 500, "Error interno: " + e.toString());
        } finally {
            ex.close();
        }
    }

    private static void getApi(HttpExchange ex, String ruta, Path dir, Path resultados, int puerto) throws Exception {
        Map<String, String> q = query(ex);
        if (ruta.equals("/api/estado")) {
            enviarJson(ex, 200, ServicioConsultas.estadoJson(dir));
        } else if (ruta.equals("/api/archivos")) {
            enviarJson(ex, 200, ServicioConsultas.archivosJson(dir));
        } else if (ruta.matches("^/api/archivos/\\d+/registros$")) {
            String[] partes = ruta.split("/");
            int num;
            try {
                num = Integer.parseInt(partes[3]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Numero de archivo invalido");
            }
            int limite = enteroQuery(q, "limite", 20, 1, 200);
            enviarJson(ex, 200, ServicioConsultas.archivoRegistrosJson(dir, num, limite));
        } else if (ruta.equals("/api/esquema")) {
            enviarJson(ex, 200, ServicioConsultas.esquemaJson());
        } else if (ruta.equals("/api/indices")) {
            enviarJson(ex, 200, ServicioConsultas.indicesJson(dir));
        } else if (ruta.equals("/api/estaciones")) {
            enviarJson(ex, 200, ServicioConsultas.estacionesJson(dir));
        } else if (ruta.equals("/api/consultas")) {
            enviarJson(ex, 200, ServicioConsultas.consultarJson(dir, q));
        } else if (ruta.equals("/api/operacion")) {
            enviarJson(ex, 200, OperacionManager.actualJson());
        } else if (ruta.equals("/api/historial")) {
            int limite = enteroQuery(q, "limite", 50, 1, 1000);
            enviarJson(ex, 200, Json.objeto("operaciones", Historial.arregloJson(resultados, limite)));
        } else if (ruta.equals("/api/benchmark")) {
            enviarJson(ex, 200, ServicioConsultas.benchmarkJson(resultados));
        } else if (ruta.equals("/api/e2e")) {
            enviarJson(ex, 200, ServicioConsultas.e2eJson(resultados));
        } else if (ruta.equals("/api/config")) {
            enviarJson(ex, 200, ServicioConsultas.configJson(dir, resultados, puerto));
        } else if (ruta.equals("/api/monitoreo")) {
            enviarJson(ex, 200, ServicioConsultas.monitoreoJson(resultados));
        } else if (ruta.equals("/api/artefactos")) {
            enviarJson(ex, 200, ServicioConsultas.artefactosJson(resultados));
        } else if (ruta.startsWith("/api/artefactos/")) {
            String nombre = ruta.substring("/api/artefactos/".length());
            if (!nombre.matches("[A-Za-z0-9._-]+") || nombre.contains("..")) {
                throw new IllegalArgumentException("Nombre de artefacto invalido");
            }
            Path archivo = resultados.resolve(nombre).normalize();
            if (!archivo.startsWith(resultados) || !Files.isRegularFile(archivo)) {
                error(ex, 404, "No existe el artefacto " + nombre);
                return;
            }
            byte[] datos = Files.readAllBytes(archivo);
            ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(200, datos.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(datos);
            }
        } else {
            error(ex, 404, "Ruta de API no encontrada: " + ruta);
        }
    }

    @SuppressWarnings("unchecked")
    private static void postOperacion(HttpExchange ex, Path dir, Path resultados, int hilosDefault) throws Exception {
        String cuerpo = leerCuerpo(ex);
        Object parsed;
        try {
            parsed = MiniJson.parse(cuerpo);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("JSON invalido: " + e.getMessage());
        }
        if (!(parsed instanceof Map)) throw new IllegalArgumentException("El cuerpo debe ser un objeto JSON");
        Map<String, Object> obj = (Map<String, Object>) parsed;
        Object tipoObj = obj.get("tipo");
        if (!(tipoObj instanceof String)) throw new IllegalArgumentException("Falta el campo 'tipo'");
        String tipo = MotorOperaciones.tipoNormalizado((String) tipoObj);

        Map<String, String> params = new LinkedHashMap<>();
        for (String clave : new String[] {"hilos", "repeticiones", "paso", "archivos", "mb", "semilla", "criterio", "valor"}) {
            if (!obj.containsKey(clave)) continue;
            Object v = obj.get(clave);
            if (v == null) continue;
            if (v instanceof List) {
                StringBuilder sb = new StringBuilder();
                for (Object item : (List<Object>) v) {
                    if (sb.length() > 0) sb.append(',');
                    if (item instanceof Number) sb.append(numeroAEntero((Number) item));
                    else sb.append(String.valueOf(item));
                }
                params.put(clave, sb.toString());
            } else if (v instanceof Number) {
                params.put(clave, numeroAEntero((Number) v));
            } else if (v instanceof Boolean) {
                params.put(clave, String.valueOf(v));
            } else {
                params.put(clave, String.valueOf(v).trim());
            }
        }

        boolean destructiva = tipo.equals("generar") || tipo.equals("purgar") || tipo.equals("pack") || tipo.equals("benchmark");
        if (destructiva && !Boolean.TRUE.equals(obj.get("confirmar"))) {
            throw new IllegalArgumentException("La operacion " + tipo.toUpperCase(Locale.ROOT)
                    + " es destructiva: envie \"confirmar\": true para ejecutarla");
        }
        // 'fallo' y otros campos no expuestos por la API se ignoran deliberadamente.
        String id = OperacionManager.iniciar(dir, resultados, tipo, params, hilosDefault);
        enviarJson(ex, 202, Json.objeto("id", Json.quote(id), "tipo", Json.quote(tipo.toUpperCase(Locale.ROOT)),
                "estado", Json.quote("EJECUTANDO")));
    }

    private static String numeroAEntero(Number n) {
        double d = n.doubleValue();
        if (d == Math.rint(d) && !Double.isInfinite(d)) return Long.toString((long) d);
        return Double.toString(d);
    }

    private static String leerCuerpo(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] buf = in.readNBytes(MAX_BODY + 1);
            if (buf.length > MAX_BODY) throw new IllegalArgumentException("Cuerpo de solicitud demasiado grande");
            return new String(buf, StandardCharsets.UTF_8);
        }
    }

    private static int enteroQuery(Map<String, String> q, String clave, int defecto, int min, int max) {
        String v = q.get(clave);
        if (v == null || v.isBlank()) return defecto;
        try {
            int n = Integer.parseInt(v.trim());
            if (n < min || n > max) throw new IllegalArgumentException("El parametro '" + clave + "' debe estar entre " + min + " y " + max);
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("El parametro '" + clave + "' debe ser un entero");
        }
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> res = new LinkedHashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null || raw.isEmpty()) return res;
        for (String par : raw.split("&")) {
            if (par.isEmpty()) continue;
            int idx = par.indexOf('=');
            String k = idx >= 0 ? par.substring(0, idx) : par;
            String v = idx >= 0 ? par.substring(idx + 1) : "";
            try {
                k = URLDecoder.decode(k, StandardCharsets.UTF_8);
                v = URLDecoder.decode(v, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Parametro de URL invalido");
            }
            res.put(k, v);
        }
        return res;
    }

    private static void servirEstatico(HttpExchange ex, String ruta, Path web, boolean head) throws IOException {
        String rel = ruta.equals("/") ? "index.html" : ruta.substring(1);
        if (rel.contains("..") || rel.contains("\\") || rel.startsWith("/")) {
            error(ex, 400, "Ruta estatica invalida");
            return;
        }
        Path archivo = web.resolve(rel).normalize();
        if (!archivo.startsWith(web) || !Files.isRegularFile(archivo)) {
            error(ex, 404, "Recurso no encontrado: " + ruta);
            return;
        }
        byte[] datos = Files.readAllBytes(archivo);
        ex.getResponseHeaders().set("Content-Type", contentType(archivo.getFileName().toString()));
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        if (head) {
            ex.sendResponseHeaders(200, -1);
            return;
        }
        ex.sendResponseHeaders(200, datos.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(datos);
        }
    }

    private static String contentType(String nombre) {
        String n = nombre.toLowerCase(Locale.ROOT);
        if (n.endsWith(".html") || n.endsWith(".htm")) return "text/html; charset=utf-8";
        if (n.endsWith(".css")) return "text/css; charset=utf-8";
        if (n.endsWith(".js") || n.endsWith(".mjs")) return "application/javascript; charset=utf-8";
        if (n.endsWith(".json")) return "application/json; charset=utf-8";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".ico")) return "image/x-icon";
        if (n.endsWith(".txt") || n.endsWith(".md")) return "text/plain; charset=utf-8";
        return "application/octet-stream";
    }

    private static void enviarJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] datos = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(status, datos.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(datos);
        } catch (IOException e) {
            // el cliente pudo cerrar la conexion antes de leer la respuesta
        }
    }

    private static void error(HttpExchange ex, int status, String mensaje) {
        try {
            enviarJson(ex, status, Json.objeto("error", Json.quote(mensaje == null ? "Error" : mensaje)));
        } catch (IOException e) {
            cerrarSilencioso(ex);
        }
    }

    private static void cerrarSilencioso(HttpExchange ex) {
        try {
            ex.close();
        } catch (RuntimeException ignored) {
            // cierre defensivo
        }
    }

    /** Parser JSON minimo para cuerpos de solicitud: objetos, arreglos, cadenas, numeros, booleanos y null. */
    static final class MiniJson {
        private final String s;
        private int i;

        private MiniJson(String s) {
            this.s = s == null ? "" : s;
        }

        static Object parse(String texto) {
            MiniJson p = new MiniJson(texto);
            p.espacios();
            Object v = p.valor();
            p.espacios();
            if (p.i != p.s.length()) throw new RuntimeException("contenido extra al final");
            return v;
        }

        private void espacios() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        private Object valor() {
            espacios();
            if (i >= s.length()) throw new RuntimeException("fin inesperado");
            char c = s.charAt(i);
            if (c == '{') return objeto();
            if (c == '[') return arreglo();
            if (c == '"') return cadena();
            if (c == 't' && s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (c == 'f' && s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (c == 'n' && s.startsWith("null", i)) { i += 4; return null; }
            if (c == '-' || (c >= '0' && c <= '9')) return numero();
            throw new RuntimeException("caracter inesperado '" + c + "' en posicion " + i);
        }

        private Map<String, Object> objeto() {
            Map<String, Object> res = new LinkedHashMap<>();
            i++; // {
            espacios();
            if (i < s.length() && s.charAt(i) == '}') { i++; return res; }
            while (true) {
                espacios();
                if (i >= s.length() || s.charAt(i) != '"') throw new RuntimeException("se esperaba clave de objeto");
                String k = cadena();
                espacios();
                if (i >= s.length() || s.charAt(i) != ':') throw new RuntimeException("se esperaba ':'");
                i++;
                Object v = valor();
                res.put(k, v);
                espacios();
                if (i >= s.length()) throw new RuntimeException("objeto sin cerrar");
                char c = s.charAt(i++);
                if (c == '}') return res;
                if (c != ',') throw new RuntimeException("se esperaba ',' o '}'");
            }
        }

        private List<Object> arreglo() {
            List<Object> res = new ArrayList<>();
            i++; // [
            espacios();
            if (i < s.length() && s.charAt(i) == ']') { i++; return res; }
            while (true) {
                res.add(valor());
                espacios();
                if (i >= s.length()) throw new RuntimeException("arreglo sin cerrar");
                char c = s.charAt(i++);
                if (c == ']') return res;
                if (c != ',') throw new RuntimeException("se esperaba ',' o ']'");
            }
        }

        private String cadena() {
            i++; // "
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (i >= s.length()) throw new RuntimeException("escape incompleto");
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (i + 4 > s.length()) throw new RuntimeException("escape \\u incompleto");
                            try {
                                sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            } catch (NumberFormatException ex) {
                                throw new RuntimeException("escape \\u invalido");
                            }
                            i += 4;
                            break;
                        default: throw new RuntimeException("escape invalido: \\" + e);
                    }
                } else {
                    if (c < 0x20) throw new RuntimeException("caracter de control en cadena");
                    sb.append(c);
                }
            }
            throw new RuntimeException("cadena sin cerrar");
        }

        private Number numero() {
            int ini = i;
            if (s.charAt(i) == '-') i++;
            while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            boolean decimal = false;
            if (i < s.length() && s.charAt(i) == '.') {
                decimal = true;
                i++;
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            }
            if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                decimal = true;
                i++;
                if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            }
            String t = s.substring(ini, i);
            try {
                return decimal ? (Number) Double.parseDouble(t) : (Number) Long.parseLong(t);
            } catch (NumberFormatException e) {
                throw new RuntimeException("numero invalido: " + t);
            }
        }
    }
}
