package lsdfms;

import java.nio.charset.StandardCharsets;

/** Codificacion manual de enteros y cadenas sobre arreglos de bytes (big-endian). */
final class Bytes {
    private Bytes() {}

    static void putInt(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 24);
        b[p + 1] = (byte) (v >>> 16);
        b[p + 2] = (byte) (v >>> 8);
        b[p + 3] = (byte) v;
    }

    static int getInt(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    static void putLong(byte[] b, int p, long v) {
        putInt(b, p, (int) (v >>> 32));
        putInt(b, p + 4, (int) v);
    }

    static long getLong(byte[] b, int p) {
        return ((long) getInt(b, p) << 32) | (getInt(b, p + 4) & 0xFFFFFFFFL);
    }

    /**
     * Campo de longitud variable: 2 bytes con la longitud + los bytes UTF-8.
     * Devuelve la posicion siguiente al campo escrito.
     */
    static int putCadena(byte[] b, int p, String s) {
        byte[] datos = s.getBytes(StandardCharsets.UTF_8);
        b[p] = (byte) (datos.length >>> 8);
        b[p + 1] = (byte) datos.length;
        System.arraycopy(datos, 0, b, p + 2, datos.length);
        return p + 2 + datos.length;
    }

    static int lenCadena(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    static String getCadena(byte[] b, int p) {
        return new String(b, p + 2, lenCadena(b, p), StandardCharsets.UTF_8);
    }

    /** Compara el campo cadena ubicado en p con los bytes dados. */
    static boolean cadenaIgual(byte[] b, int p, byte[] valor) {
        if (lenCadena(b, p) != valor.length) return false;
        for (int i = 0; i < valor.length; i++) {
            if (b[p + 2 + i] != valor[i]) return false;
        }
        return true;
    }
}
