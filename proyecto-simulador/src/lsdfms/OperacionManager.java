package lsdfms;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Gestiona la operacion asincrona que lanza la API web: como maximo una
 * operacion en ejecucion a la vez, hilo explicito propio, captura de logs
 * reales de Consola, progreso real de PoolHilos (Progreso) e historial.
 */
final class OperacionManager {
    private OperacionManager() {}

    private static final Object LOCK = new Object();
    private static final AtomicLong SECUENCIA = new AtomicLong();
    private static volatile Operacion actual;
    private static volatile Path resultadosActuales;

    static final class OperacionEnCursoException extends Exception {
        OperacionEnCursoException(String mensaje) {
            super(mensaje);
        }
    }

    static final class Operacion {
        final String id;
        final String tipo;
        final Map<String, String> parametros;
        final long inicioMs;
        volatile String estado = "EJECUTANDO";
        volatile long finMs;
        volatile String etapa = "Iniciando";
        volatile int tareasHechas;
        volatile int tareasTotal;
        volatile String resumen;
        volatile String error;
        volatile String metricasJson = "{}";
        final List<String> logs = Collections.synchronizedList(new ArrayList<>());

        Operacion(String id, String tipo, Map<String, String> parametros, long inicioMs) {
            this.id = id;
            this.tipo = tipo;
            this.parametros = Collections.unmodifiableMap(new LinkedHashMap<>(parametros));
            this.inicioMs = inicioMs;
        }

        void agregarLog(String linea) {
            synchronized (logs) {
                if (logs.size() >= 300) logs.remove(0);
                logs.add(linea);
            }
        }

        boolean activa() {
            return "EJECUTANDO".equals(estado);
        }

        String json() {
            long ahora = System.currentTimeMillis();
            long fin = finMs > 0 ? finMs : 0;
            long duracion = Math.max(0, (fin > 0 ? fin : ahora) - inicioMs);
            double progreso = tareasTotal > 0 ? Math.min(1.0, (double) tareasHechas / tareasTotal) : 0;
            List<String> logsCopia;
            synchronized (logs) {
                logsCopia = new ArrayList<>(logs);
            }
            List<String> logsJson = new ArrayList<>(logsCopia.size());
            for (String l : logsCopia) logsJson.add(Json.quote(l));
            return Json.objeto(
                    "id", Json.quote(id),
                    "tipo", Json.quote(tipo),
                    "estado", Json.quote(estado),
                    "inicio", Json.quote(Fechas.iso(inicioMs)),
                    "fin", fin > 0 ? Json.quote(Fechas.iso(fin)) : "null",
                    "duracionMs", Json.entero(duracion),
                    "parametros", Json.mapa(parametros),
                    "etapa", Json.quote(etapa),
                    "tareasHechas", Json.entero(tareasHechas),
                    "tareasTotal", Json.entero(tareasTotal),
                    "progreso", Json.numero(progreso),
                    "resumen", resumen == null ? "null" : Json.quote(resumen),
                    "error", error == null ? "null" : Json.quote(error),
                    "logs", Json.arreglo(logsJson));
        }
    }

    /** Valida parametros y lanza la operacion en un hilo explicito. */
    static String iniciar(Path dir, Path resultadosDir, String tipo, Map<String, String> parametros, int hilosDefault)
            throws Exception {
        String t = MotorOperaciones.tipoNormalizado(tipo);
        MotorOperaciones.validar(t, parametros);
        synchronized (LOCK) {
            if (actual != null && actual.activa()) {
                throw new OperacionEnCursoException("Ya hay una operación en ejecución (" + actual.tipo + ")");
            }
            String id = "op-" + System.currentTimeMillis() + "-" + SECUENCIA.incrementAndGet();
            Operacion op = new Operacion(id, t.toUpperCase(), parametros, System.currentTimeMillis());
            actual = op;
            resultadosActuales = resultadosDir;
            Thread hilo = new Thread(() -> ejecutar(op, dir, resultadosDir, t, parametros, hilosDefault),
                    "operacion-" + t);
            hilo.setDaemon(false);
            hilo.start();
            return id;
        }
    }

    private static void ejecutar(Operacion op, Path dir, Path resultadosDir, String tipoT, Map<String, String> parametros,
            int hilosDefault) {
        Consola.fijarOyente(op::agregarLog);
        Progreso.fijarOyente((etapa, hechas, total) -> {
            op.etapa = etapa;
            op.tareasHechas = hechas;
            op.tareasTotal = total;
        });
        try {
            MotorOperaciones.Resultado r = MotorOperaciones.ejecutar(dir, resultadosDir, tipoT, parametros, hilosDefault);
            op.resumen = r.resumen;
            op.metricasJson = r.metricasJson;
            if (r.ok) {
                op.estado = "COMPLETADO";
            } else {
                op.estado = "FALLIDO";
                op.error = r.resumen;
            }
        } catch (Throwable e) {
            op.estado = "FALLIDO";
            Throwable causa = e;
            while (causa.getCause() != null && causa.getCause() != causa) causa = causa.getCause();
            String msg = e.getMessage() != null ? e.getMessage() : e.toString();
            if (causa != e && causa.getMessage() != null && !msg.contains(causa.getMessage())) {
                msg = msg + " (causa: " + causa.getMessage() + ")";
            }
            op.error = msg;
            Consola.log("ERROR en operacion %s: %s", op.tipo, msg);
        } finally {
            op.finMs = System.currentTimeMillis();
            if (op.tareasTotal > 0) op.tareasHechas = Math.min(op.tareasHechas, op.tareasTotal);
            op.etapa = "COMPLETADO".equals(op.estado) ? "Finalizado" : "Error";
            Progreso.fijarOyente(null);
            Consola.fijarOyente(null);
            Historial.registrar(resultadosDir, op.id, op.tipo, op.parametros, op.estado, op.inicioMs,
                    op.finMs - op.inicioMs, op.resumen, op.metricasJson, op.error);
        }
    }

    static String actualJson() {
        Operacion op = actual;
        boolean activa = op != null && op.activa();
        return Json.objeto("activa", Json.booleano(activa), "detalle", op == null ? "null" : op.json());
    }

    static Operacion ultima() {
        return actual;
    }

    static boolean hayActiva() {
        Operacion op = actual;
        return op != null && op.activa();
    }
}
