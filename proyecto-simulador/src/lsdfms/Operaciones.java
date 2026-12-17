package lsdfms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Ejecuta las operaciones lanzadas desde la interfaz web (una a la vez) en un
 * hilo explicito en segundo plano y expone su estado real: etapa, tareas
 * hechas/total (avisadas por PoolHilos), lineas de log emitidas por Consola,
 * resultado y error. Al terminar agrega una linea a resultados/historial.jsonl.
 *
 * Coordinacion con las consultas: las operaciones que modifican archivos
 * toman el candado de escritura durante toda su ejecucion; las consultas que
 * leen datos o el indice toman el de lectura (con espera acotada) y responden
 * 409 si hay una operacion de escritura en curso. Asi nadie lee un archivo que
 * PACK esta reemplazando.
 */
final class Operaciones {
    static final ReentrantReadWriteLock CANDADO = new ReentrantReadWriteLock(true);
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(Dominio.LIMA);
    private static final int MAX_LOGS = 300;

    interface Trabajo {
        /** Ejecuta la operacion; devuelve {resumen, metricas}. */
        Object[] ejecutar() throws Exception;
    }

    static final class Operacion {
        final String id, tipo;
        final Map<String, Object> parametros;
        final long inicio = System.currentTimeMillis();
        volatile long fin;
        volatile String estado = "EJECUTANDO", etapa = "Iniciando", resumen, error;
        volatile int hechas, total;
        volatile Map<String, Object> metricas;
        final ArrayDeque<String> logs = new ArrayDeque<>();

        Operacion(String id, String tipo, Map<String, Object> parametros) {
            this.id = id;
            this.tipo = tipo;
            this.parametros = parametros;
        }

        synchronized void log(String linea) {
            logs.addLast(linea);
            while (logs.size() > MAX_LOGS) logs.removeFirst();
        }

        synchronized List<String> copiaLogs() {
            return new ArrayList<>(logs);
        }

        Map<String, Object> json() {
            long ahora = fin > 0 ? fin : System.currentTimeMillis();
            return Json.obj("id", id, "tipo", tipo, "estado", estado,
                    "inicio", ISO.format(Instant.ofEpochMilli(inicio)),
                    "fin", fin > 0 ? ISO.format(Instant.ofEpochMilli(fin)) : null,
                    "duracionMs", ahora - inicio, "parametros", parametros, "etapa", etapa,
                    "tareasHechas", hechas, "tareasTotal", total,
                    "progreso", total == 0 ? null : Math.min(1.0, hechas / (double) total),
                    "resumen", resumen, "metricas", metricas, "error", error, "logs", copiaLogs());
        }
    }

    private final Path resultados;
    private volatile Operacion actual;
    private volatile Operacion ultima;
    private int secuencia;

    Operaciones(Path resultados) {
        this.resultados = resultados;
    }

    synchronized Operacion enCurso() {
        return actual;
    }

    Map<String, Object> estadoJson() {
        Operacion a = actual;
        Operacion u = a != null ? a : ultima;
        return Json.obj("activa", a != null, "detalle", u == null ? null : u.json());
    }

    /** Lanza la operacion o devuelve null si ya hay una en curso. */
    synchronized Operacion lanzar(String tipo, Map<String, Object> parametros, boolean escritura, Trabajo trabajo) {
        if (actual != null) return null;
        Operacion op = new Operacion("op-" + System.currentTimeMillis() + "-" + (++secuencia), tipo, parametros);
        Thread t = new Thread(() -> correr(op, escritura, trabajo), "operacion-" + tipo.toLowerCase());
        actual = op;
        try {
            t.start();
        } catch (Throwable e) {
            actual = null; // si no, todas las operaciones siguientes responderian 409
            throw e;
        }
        return op;
    }

    private void correr(Operacion op, boolean escritura, Trabajo trabajo) {
        var candado = escritura ? CANDADO.writeLock() : CANDADO.readLock();
        candado.lock();
        Consola.espejo = op::log;
        PoolHilos.observador = new PoolHilos.Observador() {
            @Override
            public void etapa(String nombre, int tareas) {
                op.etapa = nombre;
                op.hechas = 0;
                op.total = tareas;
            }

            @Override
            public void tareaTerminada() {
                synchronized (op) {
                    op.hechas++;
                }
            }
        };
        try {
            Object[] r = trabajo.ejecutar();
            op.resumen = (String) r[0];
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) r[1];
            op.metricas = m;
            op.estado = "COMPLETADO";
            op.etapa = "Terminado";
        } catch (Throwable e) {
            op.estado = "FALLIDO";
            op.etapa = "Error";
            op.error = e.getMessage() != null ? e.getMessage() : e.toString();
            op.log("ERROR: " + op.error);
        } finally {
            PoolHilos.observador = null;
            Consola.espejo = null;
            candado.unlock();
            op.fin = System.currentTimeMillis();
            registrar(op);
            synchronized (this) {
                ultima = op;
                actual = null;
            }
        }
    }

    private void registrar(Operacion op) {
        Map<String, Object> linea = Json.obj("fecha", ISO.format(Instant.ofEpochMilli(op.fin)), "id", op.id, "tipo",
                op.tipo,
                "parametros", op.parametros, "estado", op.estado, "duracionMs", op.fin - op.inicio, "resumen",
                        op.resumen,
                "metricas", op.metricas, "error", op.error);
        try {
            Files.createDirectories(resultados);
            Files.writeString(resultados.resolve("historial.jsonl"), Json.escribir(linea) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            Consola.log("No se pudo escribir el historial de operaciones: %s", e.getMessage());
        }
    }

    /** Historial mas reciente primero. */
    @SuppressWarnings("unchecked")
    List<Object> historial(int limite) throws IOException {
        Path ruta = resultados.resolve("historial.jsonl");
        List<Object> lista = new ArrayList<>();
        if (!Files.exists(ruta)) return lista;
        List<String> lineas = Files.readAllLines(ruta, StandardCharsets.UTF_8);
        Collections.reverse(lineas);
        for (String l : lineas) {
            if (l.isBlank()) continue;
            try {
                lista.add((Map<String, Object>) Json.parsear(l));
            } catch (IllegalArgumentException e) {
                lista.add(Json.obj("estado", "ILEGIBLE", "resumen", "Linea de historial corrupta: " + e.getMessage()));
            }
            if (lista.size() >= limite) break;
        }
        return lista;
    }

    static Map<String, Object> metricas(Object... pares) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pares.length; i += 2) m.put((String) pares[i], pares[i + 1]);
        return m;
    }
}
