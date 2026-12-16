package lsdfms;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/**
 * Consulta de un indice en disco.
 *
 * El indice esta particionado por rangos de clave (una particion por cada
 * hilo que lo construyo). Para buscar una clave:
 *   1. se elige la particion cuyo rango la contiene (comparando con la
 *      primera clave de cada particion, que se lee al abrir);
 *   2. dentro de la particion, como las entradas miden 16 bytes y estan
 *      ordenadas, se hace busqueda binaria saltando con seek().
 * Costo: O(log n) lecturas, sin cargar el indice en memoria.
 */
final class Indice implements Closeable {
    private final RandomAccessFile[] raf;
    private final long[] entradasDe;   // entradas de cada particion
    private final long[] primeraClave; // menor clave de cada particion
    private final byte[] entrada = new byte[Formato.TAM_ENTRADA];
    final long entradas;               // total del indice
    final int particiones;
    int sondeos;                       // lecturas hechas por la ultima busqueda

    private Indice(RandomAccessFile[] raf, long[] entradasDe, long[] primeraClave) {
        this.raf = raf;
        this.entradasDe = entradasDe;
        this.primeraClave = primeraClave;
        this.particiones = raf.length;
        long t = 0;
        for (long e : entradasDe) t += e;
        this.entradas = t;
    }

    static Indice abrir(Path dir, int campo) throws IOException {
        int partes = Metadata.particionesIndice(dir, campo);
        if (partes == 0) {
            throw new IOException("No existe el indice por " + Formato.CAMPOS[campo] + ". Ejecute 'index'.");
        }
        long actual = Metadata.generacionActual(dir, Metadata.leer(dir));
        RandomAccessFile[] raf = new RandomAccessFile[partes];
        long[] entradasDe = new long[partes];
        long[] primera = new long[partes];
        Indice idx = new Indice(raf, entradasDe, primera);
        try {
            byte[] cab = new byte[Formato.TAM_CAB_INDICE];
            byte[] ocho = new byte[8];
            for (int p = 0; p < partes; p++) {
                raf[p] = new RandomAccessFile(Metadata.rutaIndice(dir, campo, p).toFile(), "r");
                raf[p].readFully(cab);
                if (Bytes.getInt(cab, 0) != Formato.MAGIC_INDICE) throw new IOException("Indice invalido");
                if (Bytes.getLong(cab, 24) != actual) {
                    throw new IOException("El indice esta obsoleto (los datos fueron compactados). Ejecute 'index'.");
                }
                entradasDe[p] = Bytes.getLong(cab, 16);
                if (entradasDe[p] > 0) {
                    raf[p].readFully(ocho);
                    primera[p] = Bytes.getLong(ocho, 0);
                }
            }
        } catch (IOException e) {
            idx.close();
            throw e;
        }
        return new Indice(raf, entradasDe, primera);
    }

    private void leerEntrada(int part, long i) throws IOException {
        raf[part].seek(Formato.TAM_CAB_INDICE + i * Formato.TAM_ENTRADA);
        raf[part].readFully(entrada);
        sondeos++;
    }

    /** Ultima particion no vacia cuya primera clave es <= clave (-1 si ninguna). */
    private int particionDe(long clave) {
        int elegida = -1;
        for (int p = 0; p < particiones; p++) {
            if (entradasDe[p] > 0 && primeraClave[p] <= clave) elegida = p;
        }
        return elegida;
    }

    /** Busqueda binaria en una particion: primera posicion cuya clave es >= clave. */
    private long cotaInferior(int part, long clave) throws IOException {
        long lo = 0, hi = entradasDe[part];
        while (lo < hi) {
            long mid = (lo + hi) >>> 1;
            leerEntrada(part, mid);
            if (Bytes.getLong(entrada, 0) < clave) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    /** Clave unica (indice por id): devuelve la ubicacion o -1. */
    long buscar(long clave) throws IOException {
        sondeos = 0;
        int part = particionDe(clave);
        if (part < 0) return -1;
        long p = cotaInferior(part, clave);
        if (p >= entradasDe[part]) return -1;
        leerEntrada(part, p);
        return Bytes.getLong(entrada, 0) == clave ? Bytes.getLong(entrada, 8) : -1;
    }

    /**
     * Clave repetida (indice por pid): todas las ubicaciones con esa clave.
     * Todas estan en la misma particion porque se particiona por clave.
     */
    ListaLong buscarTodos(long clave) throws IOException {
        sondeos = 0;
        ListaLong res = new ListaLong();
        int part = particionDe(clave);
        if (part < 0) return res;
        long p = cotaInferior(part, clave);
        while (p < entradasDe[part]) {
            leerEntrada(part, p);
            if (Bytes.getLong(entrada, 0) != clave) break;
            res.agregar(Bytes.getLong(entrada, 8));
            p++;
        }
        return res;
    }

    @Override
    public void close() throws IOException {
        for (RandomAccessFile r : raf) {
            if (r != null) r.close();
        }
    }
}
