package lsdfms;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/**
 * Recorre las ranuras [desde, hasta) de un archivo de datos usando
 * RandomAccessFile y un buffer propio de ~1 MB que siempre contiene ranuras
 * completas (una llamada al sistema por bloque y no por registro).
 *
 * Como todas las ranuras miden W bytes, cualquier tramo del archivo se puede
 * leer de forma independiente: es lo que permite particionar los datos entre
 * hilos (paralelismo a nivel de datos).
 *
 * Tras cada llamada exitosa a siguiente():
 *   buf[pos .. pos+len) contiene el registro, y offset es la posicion de su
 *   ranura dentro del archivo (la referencia que se guarda en el indice).
 */
final class LectorSecuencial implements Closeable {
    final RandomAccessFile raf;
    final byte[] buf;
    final int ancho;
    int pos;
    int len;
    long offset;

    private final Path ruta;
    private final long finTramo;
    private long base;            // offset en el archivo de buf[0]
    private int ini = 0;          // proxima ranura dentro del buffer
    private int fin = 0;          // bytes validos en el buffer
    private int sucioIni = -1;    // rango del buffer modificado (marcas de eliminacion)
    private int sucioFin = -1;
    private boolean marcasGrabadas;

    LectorSecuencial(Path ruta, String modo, CabeceraArchivo cab) throws IOException {
        this(ruta, modo, cab, 0, cab.totalRegistros);
    }

    LectorSecuencial(Path ruta, String modo, CabeceraArchivo cab, long desde, long hasta) throws IOException {
        if (desde < 0 || hasta > cab.totalRegistros || desde > hasta) {
            throw new IllegalArgumentException("Tramo de ranuras invalido [" + desde + ", " + hasta + ")");
        }
        this.ruta = ruta;
        this.raf = new RandomAccessFile(ruta.toFile(), modo);
        this.ancho = cab.ancho;
        this.buf = new byte[Math.max(1, Formato.TAM_BLOQUE / ancho) * ancho];
        this.base = cab.offsetRanura(desde);
        this.finTramo = cab.offsetRanura(hasta);
    }

    boolean siguiente() throws IOException {
        if (ini == fin && !cargar()) return false;
        String error = Formato.validar(buf, ini, ancho);
        if (error != null) {
            throw new IOException(ruta.getFileName() + ": registro corrupto en offset " + (base + ini) + " (" + error + ")");
        }
        pos = ini;
        len = Bytes.getInt(buf, ini);
        offset = base + ini;
        ini += ancho;
        return true;
    }

    private boolean cargar() throws IOException {
        grabarMarcas();
        base += fin;
        ini = 0;
        fin = 0;
        long resto = finTramo - base;
        if (resto <= 0) return false;
        int pedir = (int) Math.min(buf.length, resto);
        raf.seek(base);
        try {
            raf.readFully(buf, 0, pedir);
        } catch (java.io.EOFException e) {
            throw new IOException(ruta.getFileName() + ": archivo truncado en offset " + base, e);
        }
        fin = pedir;
        return true;
    }

    /**
     * Eliminacion logica del registro actual: cambia el byte de marca en el
     * buffer. El tramo modificado se regraba en su misma posicion del
     * archivo (acceso directo) antes de cargar el siguiente bloque.
     */
    void marcarActualEliminado() {
        int p = pos + Formato.OFF_MARCA;
        buf[p] = Formato.ELIMINADO;
        if (sucioIni < 0 || p < sucioIni) sucioIni = p;
        if (p + 1 > sucioFin) sucioFin = p + 1;
    }

    private void grabarMarcas() throws IOException {
        if (sucioIni < 0) return;
        raf.seek(base + sucioIni);
        raf.write(buf, sucioIni, sucioFin - sucioIni);
        marcasGrabadas = true;
        sucioIni = -1;
        sucioFin = -1;
    }

    @Override
    public void close() throws IOException {
        try {
            grabarMarcas();
            // Las marcas deben llegar al disco antes de que el llamador actualice la cabecera: si el proceso se
            // corta entre ambas escrituras, Recuperador recuenta las marcas reales y corrige la cabecera.
            if (marcasGrabadas) raf.getFD().sync();
        } finally {
            raf.close();
        }
    }
}
