package lsdfms;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/** Escritura secuencial con buffer propio de 1 MB sobre RandomAccessFile. */
final class EscritorBloques implements Closeable {
    final RandomAccessFile raf;
    final byte[] buf = new byte[Formato.TAM_BLOQUE];
    private int pos = 0;
    private long base;

    /** Crea (o vacia) el archivo y empieza a escribir en offsetInicial. */
    EscritorBloques(Path ruta, long offsetInicial) throws IOException {
        this(ruta, offsetInicial, true);
    }

    /**
     * Con vaciar=false escribe sobre un archivo existente sin truncarlo: lo
     * usan los hilos de INDEX que escriben cada uno su propia columna del
     * mismo archivo de indice (regiones disjuntas).
     */
    EscritorBloques(Path ruta, long offsetInicial, boolean vaciar) throws IOException {
        raf = new RandomAccessFile(ruta.toFile(), "rw");
        if (vaciar) raf.setLength(0);
        base = offsetInicial;
    }

    /** Reserva n bytes en el buffer y devuelve la posicion donde escribirlos. */
    int reservar(int n) throws IOException {
        if (pos + n > buf.length) vaciar();
        int p = pos;
        pos += n;
        return p;
    }

    void escribir(byte[] origen, int desde, int n) throws IOException {
        int p = reservar(n);
        System.arraycopy(origen, desde, buf, p, n);
    }

    /** Escribe un registro en una ranura de 'ancho' bytes; el resto se rellena con ceros. */
    void escribirRanura(byte[] origen, int desde, int n, int ancho) throws IOException {
        if (n > ancho) throw new IOException("Registro de " + n + " bytes no cabe en una ranura de " + ancho);
        int p = reservar(ancho);
        System.arraycopy(origen, desde, buf, p, n);
        java.util.Arrays.fill(buf, p + n, p + ancho, (byte) 0);
    }

    void escribirEntrada(long clave, long valor) throws IOException {
        int p = reservar(16);
        Bytes.putLong(buf, p, clave);
        Bytes.putLong(buf, p + 8, valor);
    }

    /** Offset del archivo donde caera el proximo byte. */
    long posicion() {
        return base + pos;
    }

    void vaciar() throws IOException {
        raf.seek(base);
        raf.write(buf, 0, pos);
        base += pos;
        pos = 0;
    }

    /** Escribe datos en un offset absoluto (se usa para la cabecera al final). */
    void escribirEn(long offsetAbsoluto, byte[] datos) throws IOException {
        vaciar();
        raf.seek(offsetAbsoluto);
        raf.write(datos);
    }

    @Override
    public void close() throws IOException {
        vaciar();
        raf.close();
    }
}
