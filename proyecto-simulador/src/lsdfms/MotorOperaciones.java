package lsdfms;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Ejecutor sincrono de las operaciones del LSDFMS. Lo usan tanto la CLI como
 * la API web (a traves de OperacionManager) para que ambos caminos ejecuten
 * exactamente la misma logica y produzcan resumen + metricas reales.
 */
final class MotorOperaciones {
    private MotorOperaciones() {}

    private static final AtomicLong SECUENCIA_CLI = new AtomicLong();

    static final class Resultado {
        boolean ok = true;
        String resumen = "";
        String metricasJson = "{}";
    }

    static int entero(Map<String, String> p, String clave, int defecto) {
        String v = p.get(clave);
        if (v == null || v.isBlank()) return defecto;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Valor invalido para '" + clave + "': " + v);
        }
    }

    static long largo(Map<String, String> p, String clave, long defecto) {
        String v = p.get(clave);
        if (v == null || v.isBlank()) return defecto;
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Valor invalido para '" + clave + "': " + v);
        }
    }

    private static int hilos(Map<String, String> p, int defecto) {
        int h = entero(p, "hilos", defecto);
        if (h < 1) throw new IllegalArgumentException("La cantidad de hilos debe ser >= 1");
        if (h > 1024) throw new IllegalArgumentException("La cantidad de hilos es demasiado grande (max 1024)");
        return h;
    }

    static String tipoNormalizado(String tipo) {
        if (tipo == null) throw new IllegalArgumentException("Tipo de operacion vacio");
        String t = tipo.trim().toLowerCase();
        switch (t) {
            case "generar":
            case "index":
            case "purgar":
            case "pack":
            case "verificar":
            case "recuperar":
            case "benchmark":
                return t;
            default:
                throw new IllegalArgumentException("Tipo de operacion desconocido: " + tipo
                        + " (use generar, index, purgar, pack, verificar, recuperar o benchmark)");
        }
    }

    /** Valida parametros sin ejecutar nada (para responder 400 de inmediato en la API). */
    static void validar(String tipo, Map<String, String> p) {
        String t = tipoNormalizado(tipo);
        switch (t) {
            case "generar": {
                int archivos = entero(p, "archivos", 5);
                if (archivos < 1 || archivos > 500) throw new IllegalArgumentException("archivos debe estar entre 1 y 500");
                int mb = entero(p, "mb", 16);
                if (mb < 1 || mb > 1_000_000) throw new IllegalArgumentException("mb debe ser >= 1");
                largo(p, "semilla", 2026);
                hilos(p, 1);
                break;
            }
            case "index":
            case "recuperar":
                hilos(p, 1);
                break;
            case "pack": {
                hilos(p, 1);
                String f = p.get("fallo");
                if (f != null && !f.isBlank() && !f.equalsIgnoreCase("pre") && !f.equalsIgnoreCase("mid")) {
                    throw new IllegalArgumentException("fallo debe ser 'pre' o 'mid'");
                }
                break;
            }
            case "verificar": {
                hilos(p, 1);
                int paso = entero(p, "paso", 2000);
                if (paso < 1) throw new IllegalArgumentException("paso debe ser >= 1");
                break;
            }
            case "purgar": {
                hilos(p, 1);
                Eliminador.Criterio.crear(p.get("criterio"), p.get("valor"));
                break;
            }
            case "benchmark": {
                parseHilos(p.getOrDefault("hilos", "1,2,4,8"));
                int reps = entero(p, "repeticiones", 1);
                if (reps < 1 || reps > 20) throw new IllegalArgumentException("repeticiones debe estar entre 1 y 20");
                break;
            }
            default:
                throw new IllegalArgumentException("Tipo no soportado: " + t);
        }
    }

    static int[] parseHilos(String texto) {
        if (texto == null || texto.isBlank()) return new int[] {1, 2, 4, 8};
        String[] partes = texto.replace("[", "").replace("]", "").split(",");
        if (partes.length == 0 || partes.length > 16) throw new IllegalArgumentException("Lista de hilos invalida");
        int[] res = new int[partes.length];
        for (int i = 0; i < partes.length; i++) {
            int h;
            try {
                h = Integer.parseInt(partes[i].trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Lista de hilos invalida: " + texto);
            }
            if (h < 1 || h > 1024) throw new IllegalArgumentException("Cada cantidad de hilos debe estar entre 1 y 1024");
            res[i] = h;
        }
        return res;
    }

    /** Ejecuta una operacion sincronamente (sin historial). */
    static Resultado ejecutar(Path dir, Path resultadosDir, String tipo, Map<String, String> p, int hilosDefault) throws Exception {
        String t = tipoNormalizado(tipo);
        long t0 = System.nanoTime();
        switch (t) {
            case "generar": {
                int archivos = entero(p, "archivos", 5);
                int mb = entero(p, "mb", 16);
                long semilla = largo(p, "semilla", 2026);
                int h = hilos(p, hostCores());
                Generador.generar(dir, archivos, mb * 1024L * 1024L, h, semilla);
                Metadata.Catalogo c = Metadata.leer(dir);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                Resultado r = new Resultado();
                r.resumen = String.format("GENERAR terminado: %,d registros en %d archivo(s) (%s) con %d hilos en %,d ms",
                        c.totalRegistros(), c.archivos.size(), Consola.mb(c.tamanoDatos()), h, ms);
                r.metricasJson = Json.objeto("archivos", Json.entero(c.archivos.size()), "registros", Json.entero(c.totalRegistros()),
                        "bytes", Json.entero(c.tamanoDatos()), "hilos", Json.entero(h), "ms", Json.entero(ms));
                return r;
            }
            case "index": {
                int h = hilos(p, hilosDefault);
                Recuperador.recuperarSiNecesario(dir, h, false);
                Consola.log("INDEX() con %d hilos", h);
                Indexador.Resultado idx = Indexador.construir(dir, h, true);
                Consola.log("INDEX terminado: %,d registros indexados en %,d ms (fase 1: %,d ms, fase 2: %,d ms)",
                        idx.activos, idx.msTotal, idx.msFase1, idx.msFase2);
                Resultado r = new Resultado();
                r.resumen = String.format("INDEX terminado: %,d registros indexados en 5 indices (%,d ms; fase 1 %,d ms, fase 2 %,d ms)",
                        idx.activos, idx.msTotal, idx.msFase1, idx.msFase2);
                r.metricasJson = Json.objeto("registros", Json.entero(idx.activos), "msTotal", Json.entero(idx.msTotal),
                        "msFase1", Json.entero(idx.msFase1), "msFase2", Json.entero(idx.msFase2),
                        "runs", Json.entero(idx.runs), "segmentos", Json.entero(idx.segmentos), "hilos", Json.entero(h));
                return r;
            }
            case "purgar": {
                int h = hilos(p, hilosDefault);
                Eliminador.Criterio criterio = Eliminador.Criterio.crear(p.get("criterio"), p.get("valor"));
                Recuperador.recuperarSiNecesario(dir, h, false);
                Consola.log("PURGAR (eliminacion logica masiva) %s con %d hilos", criterio.descripcion(), h);
                Eliminador.Resultado pr = Eliminador.purgar(dir, h, criterio, true);
                Resultado r = new Resultado();
                r.resumen = String.format("PURGAR terminado: %,d registros marcados (%s) [%s]",
                        pr.marcados, Consola.mb(pr.bytes), criterio.descripcion());
                r.metricasJson = Json.objeto("marcados", Json.entero(pr.marcados), "bytes", Json.entero(pr.bytes),
                        "archivosAfectados", Json.entero(pr.archivosAfectados), "hilos", Json.entero(h));
                return r;
            }
            case "pack": {
                int h = hilos(p, hilosDefault);
                String fallo = p.get("fallo");
                Recuperador.recuperarSiNecesario(dir, h, false);
                Consola.log("PACK() con %d hilos%s", h, (fallo == null || fallo.isBlank()) ? "" : " (fallo simulado: " + fallo + ")");
                Compactador.Resultado pk = Compactador.compactar(dir, h, false, true, fallo);
                Consola.log("PACK terminado: %,d registros eliminados fisicamente, %s recuperados (%s -> %s) en %,d ms",
                        pk.registrosAntes - pk.registrosDespues, Consola.mb(pk.bytesAntes - pk.bytesDespues),
                        Consola.mb(pk.bytesAntes), Consola.mb(pk.bytesDespues), pk.ms);
                Consola.log("Los registros cambiaron de posicion: se reindexa en paralelo.");
                Indexador.Resultado re = Indexador.construir(dir, h, true);
                Resultado r = new Resultado();
                r.resumen = String.format("PACK terminado: %,d registros eliminados fisicamente, %s recuperados (%s -> %s); reindexados %,d registros en 5 indices",
                        pk.registrosAntes - pk.registrosDespues, Consola.mb(pk.bytesAntes - pk.bytesDespues),
                        Consola.mb(pk.bytesAntes), Consola.mb(pk.bytesDespues), re.activos);
                r.metricasJson = Json.objeto("eliminados", Json.entero(pk.registrosAntes - pk.registrosDespues),
                        "bytesAntes", Json.entero(pk.bytesAntes), "bytesDespues", Json.entero(pk.bytesDespues),
                        "msPack", Json.entero(pk.ms), "msFaseA", Json.entero(pk.msFaseA), "msCommit", Json.entero(pk.msCommit),
                        "reindexados", Json.entero(re.activos), "msIndex", Json.entero(re.msTotal), "hilos", Json.entero(h));
                return r;
            }
            case "verificar": {
                int h = hilos(p, hilosDefault);
                int paso = entero(p, "paso", 2000);
                Recuperador.recuperarSiNecesario(dir, h, false);
                boolean ok = Verificador.verificar(dir, h, paso);
                Resultado r = new Resultado();
                r.ok = ok;
                r.resumen = "VERIFICAR: " + (ok ? "CORRECTO" : "INCONSISTENTE");
                r.metricasJson = Json.objeto("correcto", Json.booleano(ok), "paso", Json.entero(paso), "hilos", Json.entero(h));
                return r;
            }
            case "recuperar": {
                int h = hilos(p, hilosDefault);
                Recuperador.Resultado rr = Recuperador.reparar(dir, h, true);
                Resultado r = new Resultado();
                r.resumen = "RECUPERAR terminado: " + rr.detalle + " (" + rr.ms + " ms)";
                r.metricasJson = Json.objeto("journalRecuperado", Json.booleano(rr.journalRecuperado),
                        "archivosConfirmados", Json.entero(rr.archivosConfirmados),
                        "temporalesEliminados", Json.entero(rr.temporalesEliminados),
                        "catalogoReconstruido", Json.booleano(rr.catalogoReconstruido),
                        "indicesReconstruidos", Json.booleano(rr.indicesReconstruidos), "ms", Json.entero(rr.ms),
                        "hilos", Json.entero(h));
                return r;
            }
            case "benchmark": {
                Recuperador.recuperarSiNecesario(dir, hilosDefault, false);
                int[] lista = parseHilos(p.getOrDefault("hilos", "1,2,4,8"));
                int reps = entero(p, "repeticiones", 1);
                Path csv = resultadosDir.resolve("benchmark.csv");
                Benchmark.ejecutar(dir, lista, reps, csv);
                Resultado r = new Resultado();
                r.resumen = "BENCHMARK terminado: resultados guardados en " + csv;
                StringBuilder hs = new StringBuilder();
                for (int i = 0; i < lista.length; i++) {
                    if (i > 0) hs.append(',');
                    hs.append(lista[i]);
                }
                r.metricasJson = Json.objeto("hilos", Json.quote(hs.toString()), "repeticiones", Json.entero(reps));
                return r;
            }
            default:
                throw new IllegalArgumentException("Tipo no soportado: " + t);
        }
    }

    private static int hostCores() {
        return Math.max(1, Runtime.getRuntime().availableProcessors());
    }

    /** Ejecuta una operacion de CLI y la registra en el historial (exito o fallo). */
    static Resultado ejecutarRegistrado(Path dir, Path resultadosDir, String tipo, Map<String, String> p, int hilosDefault) throws Exception {
        String t = tipoNormalizado(tipo);
        Map<String, String> copia = new LinkedHashMap<>(p);
        long inicio = System.currentTimeMillis();
        String id = "cli-" + inicio + "-" + SECUENCIA_CLI.incrementAndGet();
        try {
            validar(t, copia);
            Resultado r = ejecutar(dir, resultadosDir, t, copia, hilosDefault);
            String estado = r.ok ? "COMPLETADO" : "FALLIDO";
            String error = r.ok ? null : r.resumen;
            Historial.registrar(resultadosDir, id, t.toUpperCase(), copia, estado, inicio,
                    System.currentTimeMillis() - inicio, r.resumen, r.metricasJson, error);
            return r;
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.toString();
            Historial.registrar(resultadosDir, id, t.toUpperCase(), copia, "FALLIDO", inicio,
                    System.currentTimeMillis() - inicio, null, "{}", msg);
            throw e;
        }
    }
}
