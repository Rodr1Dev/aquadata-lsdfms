package lsdfms;

import java.util.Locale;
import java.util.function.Consumer;

/** Salida por consola segura entre hilos, con oyente opcional para capturar logs reales. */
final class Consola {
    private Consola() {}

    private static volatile Consumer<String> oyente;

    static void fijarOyente(Consumer<String> nuevo) {
        oyente = nuevo;
    }

    static synchronized void log(String formato, Object... args) {
        String linea = String.format(Locale.US, formato, args);
        notificar(linea);
        System.out.println(linea);
    }

    /** Linea con el nombre del hilo que la emite: evidencia el paralelismo. */
    static synchronized void hilo(String formato, Object... args) {
        String linea = "  [" + Thread.currentThread().getName() + "] " + String.format(Locale.US, formato, args);
        notificar(linea);
        System.out.println(linea);
    }

    private static void notificar(String linea) {
        Consumer<String> c = oyente;
        if (c == null) return;
        try {
            c.accept(linea);
        } catch (RuntimeException e) {
            System.err.println("Error en oyente de Consola: " + e);
        }
    }

    static String mb(long bytes) {
        return String.format(Locale.US, "%,.1f MB", bytes / (1024.0 * 1024.0));
    }
}
