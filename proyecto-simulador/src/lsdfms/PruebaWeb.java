package lsdfms;

import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * E2E por HTTP: levanta el servidor web sobre una carpeta propia y recorre la
 * API en el mismo orden que la interfaz (estado vacio -> generar -> explorar
 * archivos y ranuras -> INDEX -> consultas -> purga -> PACK -> verificar ->
 * historial y monitoreo). Tambien comprueba las defensas de las operaciones
 * (confirmacion, Content-Type, Origin, Host y una segunda operacion
 * simultanea), el estado cuando falta indice.idx y, con un segundo servidor
 * arrancado con token, el modo protegido (401 sin token o con token erroneo).
 * Escribe resultados/e2e_web.txt; codigo de salida 0 solo si todo pasa.
 */
final class PruebaWeb {
    private PruebaWeb() {}

    static {
        // Permite fijar la cabecera Host para simular un ataque de DNS rebinding.
        System.setProperty("jdk.httpclient.allowRestrictedHeaders", "host");
    }

    private static final HttpClient CLIENTE = HttpClient.newHttpClient();
    private static StringBuilder out;
    private static int fallos;
    private static String base;

    static boolean ejecutar(Path dir, int archivos, int mb, int hilos, Path salida, Path web) throws Exception {
        out = new StringBuilder();
        fallos = 0;
        Indexador.borrarDirectorio(dir.resolve(Indexador.DIR_RUNS));
        Path resultados = dir.resolve("resultados_web");
        // La carpeta de resultados de una corrida anterior se vacia pero no se borra: en Windows
        // recrearla justo despues de borrarla falla mientras el borrado sigue pendiente.
        for (Path d : new Path[] {resultados, dir}) {
            if (!Files.isDirectory(d)) continue;
            try (var s = Files.list(d)) {
                for (Path p : (Iterable<Path>) s::iterator) if (!p.equals(resultados)) Files.delete(p);
            }
        }
        Map<String, String> o = new HashMap<>();
        o.put("puerto", "0");
        o.put("host", "127.0.0.1");
        o.put("resultados", resultados.toString());
        o.put("web", web.toString());
        HttpServer http = ServidorWeb.iniciar(dir, o);
        base = "http://127.0.0.1:" + http.getAddress().getPort();
        linea("==============================================================================");
        linea(" AquaData LSDFMS - PRUEBA E2E DE LA API WEB");
        linea("==============================================================================");
        linea(" Fecha     : %s", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        linea(" Servidor  : %s (host %s, %d nucleos)", base, PruebaE2E.host(),
                Runtime.getRuntime().availableProcessors());
        linea(" Escenario : %d archivos x %d MB, %d hilos", archivos, mb, hilos);
        linea("------------------------------------------------------------------------------");
        try {
            escenario(dir, archivos, mb, hilos);
        } catch (Exception e) {
            fallos++;
            linea("EXCEPCION: %s", e);
        } finally {
            ServidorWeb.detener(http);
        }
        try {
            escenarioToken(dir, o);
        } catch (Exception e) {
            fallos++;
            linea("EXCEPCION: %s", e);
        }
        boolean ok = fallos == 0;
        linea("------------------------------------------------------------------------------");
        linea("RESULTADO: %s (%d comprobaciones fallidas)", ok ? "PASS" : "FAIL", fallos);
        linea("  Repetible con ... java -cp out lsdfms.Main e2e-web");
        linea("==============================================================================");
        Files.createDirectories(salida.toAbsolutePath().getParent());
        Files.writeString(salida, out.toString(), StandardCharsets.UTF_8);
        Consola.log("Artefacto escrito en %s", salida.toAbsolutePath());
        return ok;
    }

    @SuppressWarnings("unchecked")
    private static void escenario(Path dir, int archivos, int mb, int hilos) throws Exception {
        titulo("1. INTERFAZ Y ESTADO INICIAL");
        HttpResponse<String> html = CLIENTE.send(HttpRequest.newBuilder(URI.create(base + "/")).build(),
                HttpResponse.BodyHandlers.ofString());
        comprobar(html.statusCode() == 200 && html.body().contains("AquaData"), "GET / sirve la interfaz web");
        Map<String, Object> estado = get("/api/estado");
        comprobar(!(Boolean) mapa(estado, "repositorio").get("existe"), "repositorio vacio reportado como inexistente");
        comprobar(lista(get("/api/archivos"), "archivos").isEmpty(), "sin archivos todavia");
        comprobar(post("{\"tipo\":\"index\"}").statusCode() == 409, "INDEX sin datos -> 409");

        titulo("2. GENERAR DESDE LA API (operacion destructiva)");
        String generar = String.format("{\"tipo\":\"generar\",\"archivos\":%d,\"mb\":%d,\"hilos\":%d", archivos, mb,
                hilos);
        comprobar(post(generar + "}").statusCode() == 400, "sin \"confirmar\": true -> 400");
        comprobar(enviar(generar + ",\"confirmar\":true}", "text/plain", null).statusCode() == 415,
                "Content-Type distinto de JSON -> 415");
        comprobar(enviar(generar + ",\"confirmar\":true}", "application/json",
                "http://otro-sitio.example").statusCode() == 403,
                "Origin ajeno -> 403");
        String puerto = base.substring(base.lastIndexOf(':') + 1);
        HttpResponse<String> rebinding = CLIENTE.send(HttpRequest.newBuilder(URI.create(base + "/api/estado"))
                .header("Host", "atacante.example:" + puerto).build(), HttpResponse.BodyHandlers.ofString());
        comprobar(rebinding.statusCode() == 421, "Host ajeno (DNS rebinding) -> 421");
        HttpResponse<String> r = post(generar + ",\"confirmar\":true}");
        comprobar(r.statusCode() == 202, "generar aceptado (202)");
        HttpResponse<String> doble = post("{\"tipo\":\"recuperar\"}");
        if (doble.statusCode() == 409) {
            comprobar(doble.body().contains("en ejecución"), "segunda operacion mientras generar corre -> 409");
        } else {
            linea("    (generar termino antes del segundo POST: la exclusion no se pudo observar en esta corrida)");
        }
        esperar();
        if (doble.statusCode() == 202) esperar();
        comprobar(Boolean.TRUE.equals(mapa(get("/api/estado"), "repositorio").get("existe")), "generar COMPLETADO");
        Map<String, Object> archivosResp = get("/api/archivos");
        List<Object> lista = lista(archivosResp, "archivos");
        long total = num(archivosResp, "totalRegistros");
        dato("Archivos / registros", "%d / %,d", lista.size(), total);
        comprobar(lista.size() == archivos && total > 0, "catalogo con %d archivos", archivos);

        titulo("3. EXPLORAR ARCHIVOS Y ACCESO DIRECTO");
        Map<String, Object> f1 = (Map<String, Object>) lista.get(0);
        Map<String, Object> ranuras = get("/api/archivos/1/registros?desde=10&limite=5");
        List<Object> regs = lista(ranuras, "registros");
        Map<String, Object> primero = (Map<String, Object>) regs.get(0);
        comprobar(regs.size() == 5 && num(mapa(primero, "ubicacion"), "posicion") == 11,
                "ranuras 11..15 de F001 leidas por tramo");
        Map<String, Object> pos = get("/api/registro?archivo=1&pos=11");
        comprobar(num(mapa(pos, "registro"), "id") == num(primero, "id") && num(primero, "id") == num(f1, "idMin") + 10,
                "registro #11 por seek: %s", pos.get("formula"));
        comprobar(get("/api/registro?archivo=1&pos=0", 400) != null, "posicion invalida -> 400");
        comprobar(get("/api/archivos/99/registros", 404) != null, "archivo inexistente -> 404");
        comprobar(get("/api/consultas?campo=estacion&clave=110", 409) != null, "consulta sin indice -> 409");

        titulo("4. INDEX Y CONSULTAS");
        post("{\"tipo\":\"index\",\"hilos\":" + hilos + "}");
        Map<String, Object> fin = esperar();
        comprobar("COMPLETADO".equals(mapa(fin, "detalle").get("estado")), "INDEX COMPLETADO: %s",
                mapa(fin, "detalle").get("resumen"));
        Map<String, Object> indices = get("/api/indices");
        comprobar(Boolean.TRUE.equals(indices.get("completos")) && lista(indices, "indices").size() == 5,
                "5 columnas vigentes en indice.idx");
        Map<String, Object> est = get("/api/estaciones");
        Map<String, Object> e110 = null;
        for (Object x : lista(est, "estaciones")) {
            if (num((Map<String, Object>) x, "codigo") == 110) e110 = (Map<String, Object>) x;
        }
        Map<String, Object> c = get("/api/consultas?campo=estacion&clave=110&limite=10");
        comprobar(e110 != null && num(c, "total") == num(e110, "registros") && lista(c, "resultados").size() == 10,
                "estacion 110: %,d coincidencias, %d lecturas del indice", num(c, "total"), num(c, "lecturasIndice"));
        Map<String, Object> rango = get("/api/consultas?campo=fecha&desde=2025-01-01T06:00&hasta=2025-01-01T06:14&limite=200");
        boolean enRango = true;
        for (Object x : lista(rango, "resultados")) enRango &= ((String) ((Map<String,
                Object>) x).get("fecha")).startsWith("2025-01-01 06:");
        comprobar(enRango && num(rango, "total") > 0, "ronda de las 06:00: %,d registros en rango", num(rango,
                "total"));
        Map<String, Object> id = get("/api/consultas?campo=id&clave=" + num(primero, "id"));
        comprobar(num(id, "total") == 1, "busqueda por id exacta");
        Map<String, Object> serie = get("/api/serie?estacion=110&parametro=2&limite=50");
        List<Object> pts = lista(serie, "puntos");
        boolean ordenada = pts.size() == 50;
        for (int i = 1; i < pts.size(); i++) {
            ordenada &= num((Map<String, Object>) pts.get(i - 1), "timestamp") < num((Map<String, Object>) pts.get(i),
                    "timestamp");
        }
        comprobar(ordenada, "serie de turbidez en RJ-10: 50 mediciones en orden cronologico");
        Map<String, Object> ej = get("/api/ejemplo-indice?archivo=1&desde=13&n=9&paso=37");
        List<Object> ordenEst = lista(mapa(ej, "indice"), "estacion");
        List<Object> regsEj = lista(ej, "registros");
        boolean permutacion = ordenEst.size() == 9 && regsEj.size() == 9;
        long previo = Long.MIN_VALUE;
        for (Object o : ordenEst) {
            long codigo = num((Map<String, Object>) regsEj.get((int) ((Number) o).longValue() - 1), "estacion");
            permutacion &= codigo >= previo;
            previo = codigo;
        }
        comprobar(permutacion, "ejemplo DATA -> INDEX: la columna estacion ordena las 9 posiciones");

        titulo("5. PURGA LOGICA Y PACK");
        post("{\"tipo\":\"purgar\",\"criterio\":\"estacion\",\"valor\":110,\"confirmar\":true}");
        fin = esperar();
        long marcados = num(mapa(mapa(fin, "detalle"), "metricas"), "marcados");
        Map<String, Object> trasPurga = get("/api/consultas?campo=estacion&clave=110&limite=5");
        comprobar(marcados > 0 && num(trasPurga, "total") == archivos && num(trasPurga, "omitidosEliminados") == 0,
                "%,d marcados; el indice se reconstruyo sin ellos (estacion 110: %d fichas, 0 eliminados por filtrar)",
                marcados, archivos);
        Map<String, Object> repoPurga = mapa(get("/api/estado"), "repositorio");
        long eliminados = num(repoPurga, "eliminadosLogicos");
        comprobar(eliminados == marcados && Boolean.TRUE.equals(repoPurga.get("indiceVigente")),
                "estado reporta %,d eliminados logicos pendientes de PACK e indice vigente", eliminados);
        post("{\"tipo\":\"verificar\",\"hilos\":" + hilos + ",\"paso\":200}");
        fin = esperar();
        comprobar("COMPLETADO".equals(mapa(fin, "detalle").get("estado")),
                "VERIFICAR entre la purga y PACK: %s", mapa(fin, "detalle").get("resumen"));
        post("{\"tipo\":\"pack\",\"hilos\":" + hilos + ",\"confirmar\":true}");
        fin = esperar();
        Map<String, Object> repo = mapa(get("/api/estado"), "repositorio");
        comprobar("COMPLETADO".equals(mapa(fin, "detalle").get("estado")) && num(repo, "eliminadosLogicos") == 0
                && num(repo, "registrosActivos") == total - marcados && Boolean.TRUE.equals(repo.get("indiceVigente")),
                "PACK + reindexacion: %,d activos, 0 eliminados, indice vigente", num(repo, "registrosActivos"));
        Map<String, Object> despues = get("/api/consultas?campo=estacion&clave=110");
        comprobar(num(despues, "total") == archivos,
                "tras PACK de la estacion 110 solo quedan sus %d fichas (una por lote)",
                archivos);

        titulo("6. INDICE AUSENTE, VERIFICAR, HISTORIAL Y MONITOREO");
        Files.delete(Metadata.rutaIndice(dir));
        Map<String, Object> sinIndice = mapa(get("/api/estado"), "repositorio");
        Map<String, Object> estadoIndices = get("/api/indices");
        comprobar(Boolean.FALSE.equals(sinIndice.get("indiceVigente")) && num(sinIndice, "tamanoIndice") == 0
                && Boolean.FALSE.equals(estadoIndices.get("completos")) && estadoIndices.get("problema") != null
                && get("/api/consultas?campo=id&clave=1", 409) != null,
                "indice.idx borrado: estado e indices lo reportan (%s) y las consultas responden 409",
                estadoIndices.get("problema"));
        post("{\"tipo\":\"index\",\"hilos\":" + hilos + "}");
        esperar();
        post("{\"tipo\":\"verificar\",\"hilos\":" + hilos + ",\"paso\":200}");
        fin = esperar();
        comprobar("COMPLETADO".equals(mapa(fin, "detalle").get("estado")), "verificador por la API: %s", mapa(fin,
                "detalle").get("resumen"));
        post("{\"tipo\":\"benchmark\",\"hilos\":\"1,2\",\"repeticiones\":1,\"confirmar\":true}");
        fin = esperar();
        List<Object> filas = lista(get("/api/benchmark"), "filas");
        boolean iguales = filas.size() == 2;
        for (Object f : filas) iguales &= Boolean.TRUE.equals(((Map<?, ?>) f).get("igualASerial"));
        comprobar("COMPLETADO".equals(mapa(fin, "detalle").get("estado")) && iguales,
                "benchmark por la API (hilos \"1,2\"): %d filas, indice paralelo = serial", filas.size());
        List<Object> hist = lista(get("/api/historial"), "operaciones");
        comprobar(hist.size() >= 5, "historial persistente con %d operaciones", hist.size());
        Map<String, Object> mon = get("/api/monitoreo");
        comprobar(num(mon, "nucleos") > 0 && num(mon, "hilosJvmActivos") > 0,
                "monitoreo con metricas reales de la JVM");
        comprobar(get("/api/no-existe", 404) != null, "ruta inexistente -> 404");
    }

    /** Segundo servidor sobre el mismo repositorio, arrancado con token como en la nube. */
    private static void escenarioToken(Path dir, Map<String, String> o) throws Exception {
        titulo("7. MODO PROTEGIDO CON TOKEN");
        final String token = "prueba-e2e-" + Long.toHexString(System.nanoTime());
        comprobar(falla(() -> ServidorWeb.iniciar(dir, o, "corto")),
                "un token de menos de 16 caracteres [A-Za-z0-9_-] impide arrancar");
        HttpServer http = ServidorWeb.iniciar(dir, o, token);
        base = "http://127.0.0.1:" + http.getAddress().getPort();
        try {
            String cuerpo = "{\"tipo\":\"verificar\",\"paso\":500}";
            comprobar(get("/api/estado").containsKey("repositorio"), "lecturas publicas sin token (GET /api/estado)");
            comprobar(conToken(cuerpo, null, null).statusCode() == 401, "operacion sin token -> 401");
            comprobar(conToken(cuerpo, token + "x", null).statusCode() == 401, "token erroneo -> 401");
            comprobar(conToken(cuerpo, token, "http://atacante.example").statusCode() == 403,
                    "token correcto con Origin ajeno -> 403");
            HttpResponse<String> rebinding = CLIENTE.send(HttpRequest.newBuilder(URI.create(base + "/api/estado"))
                    .header("Host", "atacante.example").build(), HttpResponse.BodyHandlers.ofString());
            comprobar(rebinding.statusCode() == 421, "con token, un Host ajeno sigue rechazado -> 421 (DNS rebinding)");
            comprobar(conToken(cuerpo, token, null).statusCode() == 202
                    && "COMPLETADO".equals(mapa(esperar(), "detalle").get("estado")),
                    "token correcto -> 202 y la operacion se completa");
        } finally {
            ServidorWeb.detener(http);
        }
    }

    private static HttpResponse<String> conToken(String cuerpo, String token, String origen) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/api/operaciones"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(cuerpo));
        if (token != null) b.header("X-AquaData-Token", token);
        if (origen != null) b.header("Origin", origen);
        return CLIENTE.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private interface Accion {
        void ejecutar() throws Exception;
    }

    private static boolean falla(Accion a) {
        try {
            a.ejecutar();
            return false;
        } catch (Exception e) {
            linea("    rechazo esperado: %s", e.getMessage());
            return true;
        }
    }

    // ------------------------------------------------------------------ cliente

    private static HttpResponse<String> enviar(String cuerpo, String tipo, String origen) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/api/operaciones"))
                .header("Content-Type", tipo).POST(HttpRequest.BodyPublishers.ofString(cuerpo));
        if (origen != null) b.header("Origin", origen);
        return CLIENTE.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String cuerpo) throws Exception {
        return enviar(cuerpo, "application/json", null);
    }

    private static Map<String, Object> get(String ruta) throws Exception {
        return get(ruta, 200);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> get(String ruta, int esperado) throws Exception {
        HttpResponse<String> r = CLIENTE.send(HttpRequest.newBuilder(URI.create(base + ruta)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != esperado) {
            linea("    GET %s -> %d (esperado %d): %s", ruta, r.statusCode(), esperado, r.body());
            return esperado == 200 ? Map.of() : null;
        }
        return (Map<String, Object>) Json.parsear(r.body());
    }

    /** Espera a que termine la operacion en curso (sondeo como la interfaz). */
    private static Map<String, Object> esperar() throws Exception {
        for (int i = 0; i < 1200; i++) {
            Map<String, Object> op = get("/api/operacion");
            if (!Boolean.TRUE.equals(op.get("activa"))) {
                Map<String, Object> d = mapa(op, "detalle");
                linea("    operacion %s %s en %,d ms", d.get("tipo"), d.get("estado"), num(d, "duracionMs"));
                if (d.get("error") != null) linea("    error: %s", d.get("error"));
                return op;
            }
            Thread.sleep(250);
        }
        throw new IllegalStateException("La operacion no termino en 5 minutos");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapa(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof Map ? (Map<String, Object>) v : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> lista(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof List ? (List<Object>) v : List.of();
    }

    private static long num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof Number ? ((Number) v).longValue() : -1;
    }

    // ------------------------------------------------------------------ artefacto

    private static void comprobar(boolean ok, String formato, Object... args) {
        if (!ok) fallos++;
        linea("  [%s] %s", ok ? "OK" : "FALLO", String.format(Locale.US, formato, args));
    }

    private static void titulo(String t) {
        linea("");
        linea("%s", t);
    }

    private static void dato(String etiqueta, String formato, Object... args) {
        linea("  %s: %s", etiqueta, String.format(Locale.US, formato, args));
    }

    private static void linea(String formato, Object... args) {
        String texto = String.format(Locale.US, formato, args);
        System.out.println(texto);
        out.append(texto).append(System.lineSeparator());
    }
}
