package lsdfms;

import java.util.List;

/**
 * Paralelismo EXPLICITO: crea los hilos a mano. No usa ExecutorService ni
 * parallel streams.
 *
 *  - ejecutar: N hilos trabajadores consumen tareas de una ColaSincronizada
 *    propia (paralelismo a nivel de datos: muchas tareas iguales).
 *  - ejecutarFuncional: un hilo con nombre propio por tarea (paralelismo
 *    funcional: cada hilo hace un trabajo distinto, p. ej. un indice).
 *
 * Si una tarea falla, se descarta lo pendiente, se esperan los hilos y la
 * excepcion se propaga al coordinador.
 */
final class PoolHilos {
    private PoolHilos() {}

    interface Tarea {
        void ejecutar() throws Exception;
    }

    /** Recibe el avance real de las operaciones (lo usa el servidor web). */
    interface Observador {
        void etapa(String nombre, int tareas);

        void tareaTerminada();
    }

    static volatile Observador observador;

    /** Ejecuta todas las tareas con 'hilos' trabajadores y espera a que terminen. */
    static void ejecutar(String nombre, int hilos, List<Tarea> tareas) throws Exception {
        final ColaSincronizada<Tarea> cola = new ColaSincronizada<>();
        for (Tarea t : tareas) cola.poner(t);
        cola.cerrar();
        avisarEtapa(nombre, tareas.size());

        final Throwable[] error = new Throwable[1];
        int n = Math.max(1, Math.min(hilos, tareas.size()));
        Thread[] trabajadores = new Thread[n];
        for (int i = 0; i < n; i++) {
            trabajadores[i] = new Thread(() -> {
                try {
                    Tarea t;
                    while ((t = cola.tomar()) != null) {
                        t.ejecutar();
                        avisarTarea();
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
        esperar(nombre, trabajadores, error);
    }

    /** Un hilo por tarea, con el nombre dado (nombres.get(i) ejecuta tareas.get(i)). */
    static void ejecutarFuncional(List<String> nombres, List<Tarea> tareas) throws Exception {
        avisarEtapa(String.join(", ", nombres), tareas.size());
        final Throwable[] error = new Throwable[1];
        Thread[] hilos = new Thread[tareas.size()];
        for (int i = 0; i < hilos.length; i++) {
            final Tarea t = tareas.get(i);
            hilos[i] = new Thread(() -> {
                try {
                    t.ejecutar();
                    avisarTarea();
                } catch (Throwable e) {
                    synchronized (error) {
                        if (error[0] == null) error[0] = e;
                    }
                }
            }, nombres.get(i));
            hilos[i].start();
        }
        esperar("funcional", hilos, error);
    }

    private static void esperar(String nombre, Thread[] hilos, Throwable[] error) throws Exception {
        for (Thread t : hilos) t.join();
        if (error[0] != null) {
            throw new Exception("Fallo una tarea de " + nombre + ": " + error[0], error[0]);
        }
    }

    private static void avisarEtapa(String nombre, int tareas) {
        Observador o = observador;
        if (o != null) o.etapa(nombre, tareas);
    }

    private static void avisarTarea() {
        Observador o = observador;
        if (o != null) o.tareaTerminada();
    }
}
