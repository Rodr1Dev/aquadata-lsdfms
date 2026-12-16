package lsdfms;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Paralelismo EXPLICITO: crea N hilos trabajadores que consumen tareas de
 * una ColaSincronizada propia. No usa ExecutorService ni parallel streams.
 * Cada tarea completada reporta progreso real a Progreso.
 */
final class PoolHilos {
    private PoolHilos() {}

    interface Tarea {
        void ejecutar() throws Exception;
    }

    /** Ejecuta todas las tareas con 'hilos' trabajadores y espera a que terminen. */
    static void ejecutar(String nombre, int hilos, List<Tarea> tareas) throws Exception {
        final ColaSincronizada<Tarea> cola = new ColaSincronizada<>();
        for (Tarea t : tareas) cola.poner(t);
        cola.cerrar();

        final String etapa = nombre + " (" + tareas.size() + " tarea" + (tareas.size() == 1 ? "" : "s") + ")";
        final AtomicInteger hechas = new AtomicInteger();
        final int total = tareas.size();
        Progreso.etapa(etapa, total);

        final Throwable[] error = new Throwable[1];
        int n = Math.max(1, Math.min(hilos, tareas.size()));
        Thread[] trabajadores = new Thread[n];
        for (int i = 0; i < n; i++) {
            trabajadores[i] = new Thread(() -> {
                try {
                    Tarea t;
                    while ((t = cola.tomar()) != null) {
                        t.ejecutar();
                        Progreso.avance(etapa, hechas.incrementAndGet(), total);
                    }
                } catch (Throwable e) {
                    synchronized (error) {
                        if (error[0] == null) error[0] = e;
                    }
                    cola.vaciar();
                }
            }, nombre + "-" + (i + 1));
            trabajadores[i].start();
        }
        for (Thread t : trabajadores) t.join();
        if (error[0] != null) {
            throw new Exception("Fallo una tarea de " + nombre + ": " + error[0], error[0]);
        }
    }
}
