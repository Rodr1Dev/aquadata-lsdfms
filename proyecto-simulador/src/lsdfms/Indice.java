package lsdfms;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/**
 * Consulta de una columna del indice en disco (indice.idx).
 *
 * La columna del campo k empieza en cabecera + k * N * 16 y sus N entradas
 * (clave, ubicacion) estan ordenadas. Como cada entrada mide 16 bytes, la
 * entrada i esta en inicio + i * 16 y se hace busqueda binaria saltando con
 * seek(). Costo: O(log N) lecturas, sin cargar el indice en memoria.
 */
final class Indice implements Closeable {
    private final RandomAccessFile raf;
    private final long inicio;
    private final byte[] entrada = new byte[Formato.TAM_ENTRADA];
    final int campo;
    final long entradas;
    int sondeos;                       // lecturas hechas por la ultima consulta

    private Indice(RandomAccessFile raf, int campo, long entradas) {
        this.raf = raf;
        this.campo = campo;
        this.entradas = entradas;
        this.inicio = Formato.TAM_CAB_INDICE + campo * entradas * Formato.TAM_ENTRADA;
    }

    static Indice abrir(Path dir, int campo) throws IOException {
        if (!Metadata.existeIndice(dir)) throw new IOException("No existe el indice. Ejecute 'index'.");
        Metadata.Catalogo cat = Metadata.leer(dir);
        long actual = Metadata.generacionActual(dir, cat);
        RandomAccessFile raf = new RandomAccessFile(Metadata.rutaIndice(dir).toFile(), "r");
        try {
            byte[] cab = new byte[Formato.TAM_CAB_INDICE];
            raf.readFully(cab);
            if (Bytes.getInt(cab, 0) != Formato.MAGIC_INDICE || Bytes.getInt(cab, 4) != Formato.VERSION) {
                throw new IOException("indice.idx invalido (magic o version)");
            }
            int campos = Bytes.getInt(cab, 8);
            long n = Bytes.getLong(cab, 16);
            if (campo < 0 || campo >= campos) throw new IOException("El indice no tiene la columna " + campo);
            if (raf.length() != Formato.TAM_CAB_INDICE + campos * n * Formato.TAM_ENTRADA) {
                throw new IOException("indice.idx truncado: mide " + raf.length() + " bytes");
            }
            if (Bytes.getLong(cab, 24) != actual) {
                throw new IOException("El indice esta obsoleto (los datos fueron compactados). Ejecute 'index'.");
            }
            // Solo se indexan registros activos y no existe insercion: si los activos no coinciden con las
            // entradas, hubo eliminaciones logicas despues del ultimo INDEX y el indice apunta a eliminados.
            long activos = cat.totalRegistros() - cat.totalEliminados();
            if (n != activos) {
                throw new IOException("El indice no refleja las eliminaciones posteriores al ultimo INDEX (" + n
                        + " entradas, " + activos + " registros activos). Ejecute 'index'.");
            }
            return new Indice(raf, campo, n);
        } catch (IOException e) {
            raf.close();
            throw e;
        }
    }

    /** null si el indice existe, es valido y esta vigente; si no, el motivo. */
    static String problema(Path dir) {
        try {
            abrir(dir, Formato.CAMPO_ID).close();
            return null;
        } catch (IOException e) {
            return e.getMessage();
        }
    }

    private void leerEntrada(long i) throws IOException {
        raf.seek(inicio + i * Formato.TAM_ENTRADA);
        raf.readFully(entrada);
        sondeos++;
    }

    long claveEn(long i) throws IOException {
        leerEntrada(i);
        return Bytes.getLong(entrada, 0);
    }

    long ubicacionEn(long i) throws IOException {
        leerEntrada(i);
        return Bytes.getLong(entrada, 8);
    }

    /** Busqueda binaria: primera posicion cuya entrada es >= (clave, ubic). */
    long cotaInferior(long clave, long ubic) throws IOException {
        long lo = 0, hi = entradas;
        while (lo < hi) {
            long mid = (lo + hi) >>> 1;
            leerEntrada(mid);
            long k = Bytes.getLong(entrada, 0);
            if (k < clave || (k == clave && Bytes.getLong(entrada, 8) < ubic)) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    long cotaInferior(long clave) throws IOException {
        return cotaInferior(clave, Long.MIN_VALUE);
    }

    /** Primera posicion con clave > clave. */
    private long cotaSuperior(long clave) throws IOException {
        return clave == Long.MAX_VALUE ? entradas : cotaInferior(clave + 1);
    }

    /** Clave unica (columna id): devuelve la ubicacion o -1. */
    long buscar(long clave) throws IOException {
        sondeos = 0;
        long p = cotaInferior(clave);
        if (p >= entradas) return -1;
        leerEntrada(p);
        return Bytes.getLong(entrada, 0) == clave ? Bytes.getLong(entrada, 8) : -1;
    }

    /** Cantidad de entradas con clave en [desde, hasta]: dos busquedas binarias, sin recorrer. */
    long contar(long desde, long hasta) throws IOException {
        sondeos = 0;
        if (desde > hasta) return 0;
        return cotaSuperior(hasta) - cotaInferior(desde);
    }

    /** Hasta 'max' ubicaciones con clave en [desde, hasta], en orden de clave, a partir de la n-esima (saltar). */
    ListaLong ubicaciones(long desde, long hasta, long saltar, int max) throws IOException {
        sondeos = 0;
        ListaLong res = new ListaLong();
        long p = cotaInferior(desde) + saltar;
        while (p < entradas && res.n < max) {
            leerEntrada(p);
            if (Bytes.getLong(entrada, 0) > hasta) break;
            res.agregar(Bytes.getLong(entrada, 8));
            p++;
        }
        return res;
    }

    ListaLong buscarTodos(long clave) throws IOException {
        return ubicaciones(clave, clave, 0, Integer.MAX_VALUE);
    }

    /** Busqueda binaria compuesta: esta exactamente la entrada (clave, ubic)? */
    boolean contiene(long clave, long ubic) throws IOException {
        sondeos = 0;
        long p = cotaInferior(clave, ubic);
        if (p >= entradas) return false;
        leerEntrada(p);
        return Bytes.getLong(entrada, 0) == clave && Bytes.getLong(entrada, 8) == ubic;
    }

    @Override
    public void close() throws IOException {
        raf.close();
    }
}
