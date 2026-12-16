package lsdfms;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/**
 * Consulta de un indice en disco (AquaData v2).
 *
 * Cada indice (campo 0..4) esta particionado por rangos de clave; las entradas
 * de 16 bytes estan ordenadas por (clave, ubicacion). Para buscar una clave:
 *   1. se elige la particion cuyo rango la contiene (comparando con la primera
 *      clave de cada particion, que se lee al abrir);
 *   2. dentro de la particion se hace busqueda binaria saltando con seek().
 * Costo: O(log n) lecturas, sin cargar el indice en memoria.
 *
 * Tambien ofrece recorridos secuenciales por bloque para claves repetidas
 * (buscarConLimite / contar) y para rangos (buscarRango sobre el indice fecha).
 */
final class Indice implements Closeable {
    private final RandomAccessFile[] raf;
    private final long[] entradasDe;   // entradas de cada particion
    private final long[] primeraClave; // menor clave de cada particion
    private final byte[] entrada = new byte[Formato.TAM_ENTRADA];
    private final byte[] bloque = new byte[Formato.TAM_ENTRADA * 1024];
    final long entradas;               // total del indice
    final int particiones;
    final int campo;
    final long generacion;
    int sondeos;                       // lecturas hechas por la ultima busqueda

    static final class ResultadoClave {
        long total;
        int mostrados;
        final ListaLong ubicaciones = new ListaLong();

        int size() {
            return mostrados;
        }
    }

    static final class ResultadoRango {
        final ListaLong ubicaciones = new ListaLong();
        boolean truncado;
    }

    private Indice(RandomAccessFile[] raf, long[] entradasDe, long[] primeraClave, int campo, long generacion) {
        this.raf = raf;
        this.entradasDe = entradasDe;
        this.primeraClave = primeraClave;
        this.particiones = raf.length;
        this.campo = campo;
        this.generacion = generacion;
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
        long generacion = -1;
        Indice idx = null;
        try {
            byte[] cab = new byte[Formato.TAM_CAB_INDICE];
            byte[] ocho = new byte[8];
            for (int p = 0; p < partes; p++) {
                raf[p] = new RandomAccessFile(Metadata.rutaIndice(dir, campo, p).toFile(), "r");
                if (raf[p].length() < Formato.TAM_CAB_INDICE) {
                    throw new IOException("Particion truncada: " + Metadata.rutaIndice(dir, campo, p).getFileName());
                }
                raf[p].readFully(cab);
                if (Bytes.getInt(cab, 0) != Formato.MAGIC_INDICE) throw new IOException("Indice invalido (magic)");
                if (Bytes.getInt(cab, 4) != Formato.VERSION) throw new IOException("Indice con version no soportada");
                if (Bytes.getInt(cab, 8) != campo) throw new IOException("Particion de indice de otro campo");
                if (Bytes.getLong(cab, 24) != actual) {
                    throw new IOException("El indice por " + Formato.CAMPOS[campo]
                            + " esta obsoleto (los datos fueron compactados). Ejecute 'index'.");
                }
                generacion = Bytes.getLong(cab, 24);
                entradasDe[p] = Bytes.getLong(cab, 16);
                long esperado = Formato.TAM_CAB_INDICE + entradasDe[p] * Formato.TAM_ENTRADA;
                if (raf[p].length() < esperado) {
                    throw new IOException("Particion de indice truncada: " + Metadata.rutaIndice(dir, campo, p).getFileName());
                }
                if (entradasDe[p] > 0) {
                    raf[p].readFully(ocho);
                    primera[p] = Bytes.getLong(ocho, 0);
                }
            }
            idx = new Indice(raf, entradasDe, primera, campo, generacion);
            return idx;
        } catch (IOException e) {
            if (idx != null) {
                idx.close();
            } else {
                for (RandomAccessFile r : raf) {
                    if (r != null) try { r.close(); } catch (IOException ignored) { /* se propaga el error original */ }
                }
            }
            throw e;
        }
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

    private int primeraParticionNoVacia() {
        for (int p = 0; p < particiones; p++) {
            if (entradasDe[p] > 0) return p;
        }
        return -1;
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

    /** Rango de claves [desde, hasta]; devuelve hasta 'limite' ubicaciones ordenadas por clave. */
    ResultadoRango buscarRango(long desde, long hasta, int limite) throws IOException {
        sondeos = 0;
        ResultadoRango res = new ResultadoRango();
        if (limite <= 0 || hasta < desde || entradas == 0) return res;
        int p0 = particionDe(desde);
        if (p0 < 0) p0 = primeraParticionNoVacia();
        if (p0 < 0) return res;
        for (int p = p0; p < particiones; p++) {
            if (entradasDe[p] == 0) continue;
            long pos = (p == p0) ? cotaInferior(p, desde) : 0;
            while (pos < entradasDe[p]) {
                int n = (int) Math.min(1024, entradasDe[p] - pos);
                raf[p].seek(Formato.TAM_CAB_INDICE + pos * Formato.TAM_ENTRADA);
                raf[p].readFully(bloque, 0, n * Formato.TAM_ENTRADA);
                sondeos++;
                for (int i = 0; i < n; i++) {
                    long k = Bytes.getLong(bloque, i * 16);
                    if (k > hasta) return res;
                    if (k >= desde) {
                        if (res.ubicaciones.n >= limite) {
                            res.truncado = true;
                            return res;
                        }
                        res.ubicaciones.agregar(Bytes.getLong(bloque, i * 16 + 8));
                    }
                }
                pos += n;
            }
        }
        return res;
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

    /** Busca la tupla exacta (clave, ubicacion) en O(log n): la usan el verificador y las pruebas. */
    boolean contiene(long clave, long ubicacion) throws IOException {
        sondeos = 0;
        int part = particionDe(clave);
        if (part < 0) return false;
        long lo = 0, hi = entradasDe[part];
        while (lo < hi) {
            long mid = (lo + hi) >>> 1;
            leerEntrada(part, mid);
            long k = Bytes.getLong(entrada, 0);
            long v = Bytes.getLong(entrada, 8);
            if (k < clave || (k == clave && v < ubicacion)) lo = mid + 1; else hi = mid;
        }
        if (lo >= entradasDe[part]) return false;
        leerEntrada(part, lo);
        return Bytes.getLong(entrada, 0) == clave && Bytes.getLong(entrada, 8) == ubicacion;
    }

    /**
     * Clave repetida: devuelve el total de coincidencias y almacena como maximo
     * 'limite' ubicaciones (limite=0 sirve para contar). Recorre secuencialmente
     * por bloques desde la cota inferior.
     */
    ResultadoClave buscarConLimite(long clave, int limite) throws IOException {
        sondeos = 0;
        ResultadoClave res = new ResultadoClave();
        int part = particionDe(clave);
        if (part < 0) return res;
        long pos = cotaInferior(part, clave);
        int tope = Math.max(0, limite);
        while (pos < entradasDe[part]) {
            int n = (int) Math.min(1024, entradasDe[part] - pos);
            raf[part].seek(Formato.TAM_CAB_INDICE + pos * Formato.TAM_ENTRADA);
            raf[part].readFully(bloque, 0, n * Formato.TAM_ENTRADA);
            sondeos++;
            for (int i = 0; i < n; i++) {
                long k = Bytes.getLong(bloque, i * 16);
                if (k != clave) return res;
                res.total++;
                if (res.mostrados < tope) {
                    res.ubicaciones.agregar(Bytes.getLong(bloque, i * 16 + 8));
                    res.mostrados++;
                }
            }
            pos += n;
        }
        return res;
    }

    /** Todas las ubicaciones de una clave repetida. Usar solo cuando la lista es acotada. */
    ListaLong buscarTodos(long clave) throws IOException {
        return buscarConLimite(clave, Integer.MAX_VALUE).ubicaciones;
    }

    /** Cuenta coincidencias de una clave sin almacenar ubicaciones. */
    long contar(long clave) throws IOException {
        return buscarConLimite(clave, 0).total;
    }

    @Override
    public void close() throws IOException {
        IOException primero = null;
        for (RandomAccessFile r : raf) {
            if (r == null) continue;
            try {
                r.close();
            } catch (IOException e) {
                if (primero == null) primero = e;
            }
        }
        if (primero != null) throw primero;
    }
}
