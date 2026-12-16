package lsdfms;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/**
 * Recorre secuencialmente los registros de un archivo de datos usando
 * RandomAccessFile y un buffer propio de 1 MB (una llamada al sistema por
 * bloque y no por registro).
 *
 * Tras cada llamada exitosa a siguiente():
 *   buf[pos .. pos+len) contiene el registro, y offset es su posicion
 *   dentro del archivo (la referencia que se guarda en el indice).
 */
final class LectorSecuencial implements Closeable {
    final RandomAccessFile raf;
    final byte[] buf = new byte[Formato.TAM_BLOQUE];
    int pos;
    int len;
    long offset;

    private int ini = 0;          // primer byte no consumido del buffer
    private int fin = 0;          // bytes validos en el buffer
    private long base;            // offset en el archivo de buf[0]
    private long posLectura;      // proxima posicion a leer del archivo
    private final long finDatos;
    private int sucioIni = -1;    // rango del buffer modificado (marcas de eliminacion)
    private int sucioFin = -1;

    LectorSecuencial(Path ruta, String modo, long finDatos) throws IOException {
        this(ruta, modo, Formato.TAM_CABECERA, finDatos);
    }

    /** Permite recorrer un segmento [inicio, finDatos) que empieza en un limite de registro. */
    LectorSecuencial(Path ruta, String modo, long inicio, long finDatos) throws IOException {
        if (inicio < Formato.TAM_CABECERA || finDatos < inicio) {
            throw new IOException("Segmento invalido: [" + inicio + ", " + finDatos + ")");
        }
        this.raf = new RandomAccessFile(ruta.toFile(), modo);
        this.base = inicio;
        this.posLectura = inicio;
        this.finDatos = finDatos;
    }

    boolean siguiente() throws IOException {
        if (base + ini >= finDatos) return false;
        if (!asegurar(4)) throw new IOException("Archivo truncado en offset " + (base + ini));
        int l = Bytes.getInt(buf, ini);
        if (l < Formato.OFF_CARGA || l > Formato.MAX_REGISTRO) {
            throw new IOException("Registro corrupto en offset " + (base + ini) + " (longitud " + l + ")");
        }
        if (!asegurar(l)) throw new IOException("Registro truncado en offset " + (base + ini));
        pos = ini;
        len = l;
        offset = base + ini;
        ini += l;
        return true;
    }

    /** Garantiza que haya al menos n bytes disponibles a partir de ini. */
    private boolean asegurar(int n) throws IOException {
        if (fin - ini >= n) return true;
        grabarMarcas();
        int resto = fin - ini;
        System.arraycopy(buf, ini, buf, 0, resto);
        base += ini;
        ini = 0;
        fin = resto;
        raf.seek(posLectura);
        while (fin < n) {
            int r = raf.read(buf, fin, buf.length - fin);
            if (r < 0) return false;
            fin += r;
            posLectura += r;
        }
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
        sucioIni = -1;
        sucioFin = -1;
    }

    @Override
    public void close() throws IOException {
        try {
            grabarMarcas();
        } finally {
            raf.close();
        }
    }
}
