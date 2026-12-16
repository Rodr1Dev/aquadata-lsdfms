package lsdfms;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * INDEX(): construccion paralela de los indices del LSDFMS.
 *
 * Es un ordenamiento externo (los datos no caben en memoria) en dos fases:
 *
 * FASE 1 (paralela, una tarea por archivo Fk):
 *   cada hilo recorre su archivo, y por cada registro ACTIVO guarda el par
 *   (clave, ubicacion) en memoria. Cuando junta CAP_RUN pares los ordena
 *   (merge sort propio) y los vuelca a disco como un "run" ordenado.
 *
 * FASE 2 (paralela, una tarea por particion de claves):
 *   el espacio de claves de cada indice se divide en P rangos. Como los
 *   runs estan ordenados y sus entradas miden 16 bytes, una busqueda
 *   binaria con seek() dice donde empieza cada rango dentro de cada run.
 *   Cada hilo fusiona un rango (mezcla de k vias con monticulo propio) y
 *   escribe una particion del indice: indice_<campo>_pNN.idx.
 *
 * Se construyen dos indices: por id (primario) y por pid (secundario).
 * El indice solo guarda referencias (archivo + offset), nunca copia el dato.
 */
final class Indexador {
    private Indexador() {}

    static final int CAP_RUN = 1 << 19;        // 524,288 entradas por run (8 MB por arreglo)
    private static final int MUESTRAS_POR_RUN = 256;
    private static final int MIN_PARA_PARTICIONAR = 200_000;

    static final class Resultado {
        long activos;
        int runs;
        long msFase1, msFase2, msTotal;
    }

    static Resultado construir(Path dir, int hilos, boolean detalle) throws Exception {
        Metadata.Catalogo cat = Metadata.leer(dir);
        long generacion = Metadata.generacionActual(dir, cat);
        Path tmp = dir.resolve("tmp_runs");
        borrarDirectorio(tmp);
        Files.createDirectories(tmp);

        final int nCampos = Formato.CAMPOS.length;
        final List<List<Path>> runs = new ArrayList<>();
        for (int c = 0; c < nCampos; c++) runs.add(new ArrayList<>());
        final long[] activos = new long[1];

        // ---------- FASE 1: recorrer archivos y generar runs ordenados ----------
        long t0 = System.nanoTime();
        List<PoolHilos.Tarea> fase1 = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) {
            final int num = a.num;
            fase1.add(() -> {
                long ti = System.nanoTime();
                List<List<Path>> propios = new ArrayList<>();
                for (int c = 0; c < nCampos; c++) propios.add(new ArrayList<>());
                long n = recorrerArchivo(dir, tmp, num, propios);
                synchronized (runs) { // seccion critica: resultados compartidos
                    for (int c = 0; c < nCampos; c++) runs.get(c).addAll(propios.get(c));
                    activos[0] += n;
                }
                if (detalle) {
                    Consola.hilo("INDEX fase 1  %s: %,d registros activos -> %d runs, %,d ms",
                            Metadata.nombreDatos(num), n, propios.get(0).size(), (System.nanoTime() - ti) / 1_000_000);
                }
            });
        }
        PoolHilos.ejecutar("index", hilos, fase1);
        long t1 = System.nanoTime();

        // ---------- FASE 2: fusion particionada por rangos de clave ----------
        List<PoolHilos.Tarea> fase2 = new ArrayList<>();
        int[] particiones = new int[nCampos];
        for (int c = 0; c < nCampos; c++) {
            particiones[c] = planificarFusion(runs.get(c), tmp, c, generacion, hilos, fase2, detalle);
        }
        PoolHilos.ejecutar("fusion", hilos, fase2);
        // Publicar: reemplazar las particiones anteriores por las nuevas
        for (int c = 0; c < nCampos; c++) {
            Metadata.borrarIndices(dir, c);
            for (int p = 0; p < particiones[c]; p++) {
                Files.move(rutaParcial(tmp, c, p), Metadata.rutaIndice(dir, c, p), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        long t2 = System.nanoTime();

        borrarDirectorio(tmp);
        Metadata.actualizar(dir, cat.archivos.size(), "INDEX (" + hilos + " hilos)");

        Resultado r = new Resultado();
        r.activos = activos[0];
        r.runs = runs.get(0).size();
        r.msFase1 = (t1 - t0) / 1_000_000;
        r.msFase2 = (t2 - t1) / 1_000_000;
        r.msTotal = (t2 - t0) / 1_000_000;
        return r;
    }

    // =====================================================================
    // FASE 1
    // =====================================================================

    /** Fase 1 para un archivo. Devuelve la cantidad de registros activos. */
    private static long recorrerArchivo(Path dir, Path tmp, int num, List<List<Path>> propios) throws IOException {
        Path ruta = Metadata.rutaDatos(dir, num);
        CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
        long[] kId = new long[CAP_RUN], kPid = new long[CAP_RUN];
        long[] vId = new long[CAP_RUN], vPid = new long[CAP_RUN];
        long[] tk = new long[CAP_RUN], tv = new long[CAP_RUN];
        int n = 0;
        long total = 0;
        try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
            byte[] b = in.buf;
            while (in.siguiente()) {
                if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue; // eliminados no se indexan
                long ubic = Formato.ubicacion(num, in.offset);
                kId[n] = Bytes.getLong(b, in.pos + Formato.OFF_ID);
                vId[n] = ubic;
                kPid[n] = Bytes.getLong(b, in.pos + Formato.OFF_PID);
                vPid[n] = ubic;
                n++;
                if (n == CAP_RUN) {
                    volcarRun(tmp, num, Formato.CAMPO_ID, kId, vId, n, tk, tv, propios);
                    volcarRun(tmp, num, Formato.CAMPO_PID, kPid, vPid, n, tk, tv, propios);
                    total += n;
                    n = 0;
                }
            }
        }
        if (n > 0) {
            volcarRun(tmp, num, Formato.CAMPO_ID, kId, vId, n, tk, tv, propios);
            volcarRun(tmp, num, Formato.CAMPO_PID, kPid, vPid, n, tk, tv, propios);
            total += n;
        }
        return total;
    }

    private static void volcarRun(Path tmp, int num, int campo, long[] k, long[] v, int n, long[] tk, long[] tv,
            List<List<Path>> propios) throws IOException {
        Ordenamiento.ordenar(k, v, n, tk, tv);
        List<Path> lista = propios.get(campo);
        Path ruta = tmp.resolve(String.format("%s_F%03d_%05d.run", Formato.CAMPOS[campo], num, lista.size()));
        try (EscritorBloques out = new EscritorBloques(ruta, 0)) {
            for (int i = 0; i < n; i++) out.escribirEntrada(k[i], v[i]);
        }
        lista.add(ruta);
    }

    // =====================================================================
    // FASE 2
    // =====================================================================

    private static Path rutaParcial(Path tmp, int campo, int part) {
        return tmp.resolve(Formato.CAMPOS[campo] + "_particion_" + part + ".idx");
    }

    /**
     * Divide la fusion de un indice en particiones por rango de clave y
     * agrega una tarea por particion a la lista. Devuelve cuantas particiones.
     */
    private static int planificarFusion(List<Path> rutas, Path tmp, int campo, long generacion, int hilos,
            List<PoolHilos.Tarea> tareas, boolean detalle) throws IOException {
        final int k = rutas.size();
        long[] n = new long[k];
        long total = 0;
        ListaLong muestra = new ListaLong();
        byte[] ocho = new byte[8];
        for (int r = 0; r < k; r++) {
            try (RandomAccessFile raf = new RandomAccessFile(rutas.get(r).toFile(), "r")) {
                n[r] = raf.length() / Formato.TAM_ENTRADA;
                total += n[r];
                long m = Math.min(n[r], MUESTRAS_POR_RUN);
                for (long i = 0; i < m; i++) { // claves equiespaciadas del run
                    raf.seek((i * n[r] / m) * Formato.TAM_ENTRADA);
                    raf.readFully(ocho);
                    muestra.agregar(Bytes.getLong(ocho, 0));
                }
            }
        }
        final int particiones = total < MIN_PARA_PARTICIONAR ? 1 : Math.max(1, hilos);

        // Claves de corte: cuantiles de la muestra
        muestra.ordenar();
        long[] cortes = new long[particiones - 1];
        for (int j = 1; j < particiones; j++) cortes[j - 1] = muestra.datos[(int) ((long) j * muestra.n / particiones)];

        // lim[j][r] = primera entrada del run r que pertenece a la particion j
        final long[][] lim = new long[particiones + 1][k];
        for (int r = 0; r < k; r++) {
            lim[particiones][r] = n[r];
            if (particiones == 1) continue;
            try (RandomAccessFile raf = new RandomAccessFile(rutas.get(r).toFile(), "r")) {
                for (int j = 1; j < particiones; j++) lim[j][r] = cotaInferiorRun(raf, n[r], cortes[j - 1], ocho);
            }
        }

        for (int j = 0; j < particiones; j++) {
            final int part = j;
            tareas.add(() -> {
                long ti = System.nanoTime();
                byte[] cab = new byte[Formato.TAM_CAB_INDICE];
                Bytes.putInt(cab, 0, Formato.MAGIC_INDICE);
                Bytes.putInt(cab, 4, Formato.VERSION);
                Bytes.putInt(cab, 8, campo);
                Bytes.putInt(cab, 12, particiones);
                Bytes.putLong(cab, 24, generacion);
                long e = fusionarParticion(rutas, lim[part], lim[part + 1], rutaParcial(tmp, campo, part), cab);
                if (detalle) {
                    Consola.hilo("INDEX fase 2  indice por %-3s particion %d/%d: fusion de %d runs -> %,d entradas,"
                            + " %,d ms", Formato.CAMPOS[campo], part + 1, particiones, k, e,
                            (System.nanoTime() - ti) / 1_000_000);
                }
            });
        }
        return particiones;
    }

    /** Busqueda binaria dentro de un run: primera entrada con clave >= clave. */
    private static long cotaInferiorRun(RandomAccessFile raf, long n, long clave, byte[] ocho) throws IOException {
        long lo = 0, hi = n;
        while (lo < hi) {
            long mid = (lo + hi) >>> 1;
            raf.seek(mid * Formato.TAM_ENTRADA);
            raf.readFully(ocho);
            if (Bytes.getLong(ocho, 0) < clave) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    /** Lector de un tramo [desde, hasta) de un run: entradas de 16 bytes leidas por bloques. */
    private static final class LectorRun implements Closeable {
        final RandomAccessFile raf;
        final byte[] buf;
        int pos = 0, fin = 0;
        long porLeer; // bytes del tramo que aun no se cargaron
        long clave, valor;

        LectorRun(Path ruta, long desde, long hasta, int tamBuffer) throws IOException {
            raf = new RandomAccessFile(ruta.toFile(), "r");
            raf.seek(desde * Formato.TAM_ENTRADA);
            porLeer = (hasta - desde) * Formato.TAM_ENTRADA;
            buf = new byte[tamBuffer];
        }

        boolean siguiente() throws IOException {
            if (pos == fin) {
                if (porLeer == 0) return false;
                int pedir = (int) Math.min(buf.length, porLeer);
                raf.readFully(buf, 0, pedir);
                porLeer -= pedir;
                pos = 0;
                fin = pedir;
            }
            clave = Bytes.getLong(buf, pos);
            valor = Bytes.getLong(buf, pos + 8);
            pos += Formato.TAM_ENTRADA;
            return true;
        }

        @Override
        public void close() throws IOException {
            raf.close();
        }
    }

    /**
     * Mezcla de k vias con un monticulo minimo (heap) implementado a mano.
     * hk/hv = clave y ubicacion de la cabeza de cada run, hs = de que run viene.
     * Fusiona el tramo [desde, hasta) de cada run y escribe una particion del indice.
     */
    private static long fusionarParticion(List<Path> rutas, long[] desde, long[] hasta, Path destino, byte[] cab)
            throws IOException {
        int k = rutas.size();
        // buffer por run: hasta 64 KB, sin pasar de ~32 MB en total por tarea
        int tamBuffer = Math.max(4096, Math.min(1 << 16, (32 << 20) / Math.max(1, k))) & ~(Formato.TAM_ENTRADA - 1);
        LectorRun[] lectores = new LectorRun[k];
        long[] hk = new long[k], hv = new long[k];
        int[] hs = new int[k];
        int tam = 0;
        long entradas = 0;
        try (EscritorBloques out = new EscritorBloques(destino, Formato.TAM_CAB_INDICE)) {
            for (int i = 0; i < k; i++) {
                if (desde[i] >= hasta[i]) continue;
                lectores[i] = new LectorRun(rutas.get(i), desde[i], hasta[i], tamBuffer);
                lectores[i].siguiente();
                hk[tam] = lectores[i].clave;
                hv[tam] = lectores[i].valor;
                hs[tam] = i;
                subir(hk, hv, hs, tam);
                tam++;
            }
            while (tam > 0) {
                out.escribirEntrada(hk[0], hv[0]);
                entradas++;
                LectorRun l = lectores[hs[0]];
                if (l.siguiente()) {
                    hk[0] = l.clave;
                    hv[0] = l.valor;
                } else {
                    tam--;
                    hk[0] = hk[tam];
                    hv[0] = hv[tam];
                    hs[0] = hs[tam];
                }
                hundir(hk, hv, hs, tam);
            }
            Bytes.putLong(cab, 16, entradas);
            out.escribirEn(0, cab);
        } finally {
            for (LectorRun l : lectores) {
                if (l != null) l.close();
            }
        }
        return entradas;
    }

    private static boolean menor(long[] hk, long[] hv, int a, int b) {
        return hk[a] < hk[b] || (hk[a] == hk[b] && hv[a] < hv[b]);
    }

    private static void intercambiar(long[] hk, long[] hv, int[] hs, int a, int b) {
        long x = hk[a]; hk[a] = hk[b]; hk[b] = x;
        x = hv[a]; hv[a] = hv[b]; hv[b] = x;
        int s = hs[a]; hs[a] = hs[b]; hs[b] = s;
    }

    private static void subir(long[] hk, long[] hv, int[] hs, int i) {
        while (i > 0) {
            int padre = (i - 1) / 2;
            if (!menor(hk, hv, i, padre)) break;
            intercambiar(hk, hv, hs, i, padre);
            i = padre;
        }
    }

    private static void hundir(long[] hk, long[] hv, int[] hs, int tam) {
        int i = 0;
        while (true) {
            int izq = 2 * i + 1, der = izq + 1, min = i;
            if (izq < tam && menor(hk, hv, izq, min)) min = izq;
            if (der < tam && menor(hk, hv, der, min)) min = der;
            if (min == i) return;
            intercambiar(hk, hv, hs, i, min);
            i = min;
        }
    }

    static void borrarDirectorio(Path d) throws IOException {
        if (!Files.exists(d)) return;
        List<Path> archivos = new ArrayList<>();
        try (var lista = Files.list(d)) {
            for (Path p : (Iterable<Path>) lista::iterator) archivos.add(p);
        }
        for (Path p : archivos) Files.delete(p);
        Files.delete(d);
    }
}
