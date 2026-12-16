package lsdfms;

import java.util.Locale;

/** Salida por consola segura entre hilos. */
final class Consola {
    private Consola() {}

    static synchronized void log(String formato, Object... args) {
        System.out.println(String.format(Locale.US, formato, args));
    }

    /** Linea con el nombre del hilo que la emite: evidencia el paralelismo. */
    static synchronized void hilo(String formato, Object... args) {
        System.out.println("  [" + Thread.currentThread().getName() + "] " + String.format(Locale.US, formato, args));
    }

    static String mb(long bytes) {
        return String.format(Locale.US, "%,.1f MB", bytes / (1024.0 * 1024.0));
    }
}
