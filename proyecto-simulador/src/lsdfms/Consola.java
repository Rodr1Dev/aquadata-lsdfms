package lsdfms;

import java.util.Locale;
import java.util.function.Consumer;

/** Salida por consola segura entre hilos. */
final class Consola {
    private Consola() {}

    /** Copia de cada linea para el registro de la operacion en curso del servidor web. */
    static volatile Consumer<String> espejo;

    static synchronized void log(String formato, Object... args) {
        emitir(String.format(Locale.US, formato, args));
    }

    /** Linea con el nombre del hilo que la emite: evidencia el paralelismo. */
    static synchronized void hilo(String formato, Object... args) {
        emitir("  [" + Thread.currentThread().getName() + "] " + String.format(Locale.US, formato, args));
    }

    private static void emitir(String linea) {
        System.out.println(linea);
        Consumer<String> e = espejo;
        if (e != null) e.accept(linea);
    }

    static String mb(long bytes) {
        return String.format(Locale.US, "%,.1f MB", bytes / (1024.0 * 1024.0));
    }
}
