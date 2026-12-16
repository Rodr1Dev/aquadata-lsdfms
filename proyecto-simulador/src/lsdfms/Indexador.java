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
 * INDEX(): construccion paralela de los 5 indices del LSDFMS AquaData.
 *
 * Es un ordenamiento externo (los datos no caben en memoria) en dos fases:
 *
 * FASE 1 (paralela, tareas por archivo o por segmento de archivo):
 *   cada hilo recorre su tramo, y por cada registro ACTIVO guarda las claves de
 *   los 5 campos y su ubicacion. Cuando junta CAP_RUN registros ordena cada campo
 *   (merge sort propio) y vuelca runs ordenados a disco. Si hay mas hilos que
 *   archivos, cada archivo se divide en segmentos con limites de registro reales
 *   para que el paralelismo no dependa de la cantidad de archivos.
 *
 * FASE 2 (paralela, una tarea por particion de claves de cada campo):
 *   el espacio de claves de cada indice se divide en P rangos. Como los runs
 *   estan ordenados y sus entradas miden 16 bytes, una busqueda binaria con seek()
 *   dice donde empieza cada rango dentro de cada run. Cada hilo fusiona un rango
 *   (mezcla de k vias con monticulo propio) y escribe una particion del indice:
 *   indice_<campo>_pNN.idx.
 *
 * Se construyen los 5 indices: id, estacion, parametro, fecha y cuenca.
 * El indice solo guarda referencias (archivo + offset), nunca copia el dato.
 */
final class Indexador {
    private Indexador() {}

    static final int CAP_RUN = 1 << 18;        // 262,144 registros por run (~2 MB por arreglo)
    private static final int MUESTRAS_POR_RUN = 256;
    private static final int MIN_PARA_PARTICIONAR = 200_000;
    private static final int MAX_SEGMENTOS_POR_ARCHIVO = 8;

    static final class Resultado {
        long activos;
        int runs;
        long msFase1, msFase2, msTotal;
        int segmentos;
    }

    static Resultado construir(Path dir, int hilos, boolean detalle) throws Exception {
        if (hilos < 1) throw new IllegalArgumentException("La cantidad de hilos debe ser >= 1");
        Metadata.Catalogo cat = Metadata.leer(dir);
        if (cat.archivos.isEmpty()) throw new IOException("El repositorio no tiene archivos de datos. Ejecute 'generar'.");
        long generacion = Metadata.generacionActual(dir, cat);
        Path tmp = dir.resolve("tmp_runs");
        borrarDirectorio(tmp);
        Files.createDirectories(tmp);

        final int nCampos = Formato.CAMPOS.length;
        final List<List<Path>> runs = new ArrayList<>();
        for (int c = 0; c < nCampos; c++) runs.add(new ArrayList<>());
        final long[] activos = new long[1];

        final int nArchivos = cat.archivos.size();
        final int segs = hilos > nArchivos
                ? Math.min(MAX_SEGMENTOS_POR_ARCHIVO, (hilos + nArchivos - 1) / nArchivos)
                : 1;

        // ---------- Limites de segmento (solo si se va a segmentar) ----------
        long t0 = System.nanoTime();
        final long[][] limites;
        if (segs <= 1) {
            limites = new long[nArchivos][];
            for (int i = 0; i < nArchivos; i++) {
                Metadata.InfoArchivo a = cat.archivos.get(i);
                CabeceraArchivo cab = CabeceraArchivo.leer(Metadata.rutaDatos(dir, a.num));
                limites[i] = new long[] {Formato.TAM_CABECERA, cab.finDatos};
            }
        } else {
            limites = new long[nArchivos][];
            final long[][] resultado = new long[nArchivos][];
            List<PoolHilos.Tarea> tareasLimites = new ArrayList<>();
            for (int i = 0; i < nArchivos; i++) {
                final int idx = i;
                final int num = cat.archivos.get(i).num;
                tareasLimites.add(() -> {
                    resultado[idx] = calcularLimites(dir, num, segs);
                });
            }
            PoolHilos.ejecutar("limites", hilos, tareasLimites);
            System.arraycopy(resultado, 0, limites, 0, nArchivos);
        }

        // ---------- FASE 1: recorrer archivos/segmentos y generar runs ordenados ----------
        long t1 = System.nanoTime();
        List<PoolHilos.Tarea> fase1 = new ArrayList<>();
        int totalSegmentos = 0;
        for (int i = 0; i < nArchivos; i++) {
            final int num = cat.archivos.get(i).num;
            long[] lim = limites[i];
            int nSeg = lim.length - 1;
            for (int s = 0; s < nSeg; s++) {
                final long ini = lim[s];
                final long fin = lim[s + 1];
                final int segId = s;
                final int segTotal = nSeg;
                totalSegmentos++;
                fase1.add(() -> {
                    long ti = System.nanoTime();
                    List<List<Path>> propios = new ArrayList<>();
                    for (int c = 0; c < nCampos; c++) propios.add(new ArrayList<>());
                    long n = recorrerSegmento(dir, tmp, num, ini, fin, segId, propios);
                    synchronized (runs) { // seccion critica: resultados compartidos
                        for (int c = 0; c < nCampos; c++) runs.get(c).addAll(propios.get(c));
                        activos[0] += n;
                    }
                    if (detalle) {
                        String seg = segTotal > 1 ? " [seg " + (segId + 1) + "/" + segTotal + "]" : "";
                        Consola.hilo("INDEX fase 1  %s%s: %,d registros activos -> %d runs, %,d ms",
                                Metadata.nombreDatos(num), seg, n, propios.get(0).size(),
                                (System.nanoTime() - ti) / 1_000_000);
                    }
                });
            }
        }
        PoolHilos.ejecutar("index", hilos, fase1);
        long t2 = System.nanoTime();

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
        long t3 = System.nanoTime();

        borrarDirectorio(tmp);
        Metadata.actualizar(dir, cat.archivos.size(), "INDEX (" + hilos + " hilos)");

        Resultado r = new Resultado();
        r.activos = activos[0];
        r.runs = runs.get(0).size();
        r.msFase1 = (t2 - t1) / 1_000_000;
        r.msFase2 = (t3 - t2) / 1_000_000;
        r.msTotal = (t3 - t1) / 1_000_000;
        r.segmentos = totalSegmentos;
        return r;
    }

    /**
     * Calcula limites [cabecera, b1, ..., finDatos] en offsets que caen exactamente
     * al inicio de un registro. Recorre solo hasta encontrar los cortes internos.
     */
    static long[] calcularLimites(Path dir, int num, int segs) throws IOException {
        Path ruta = Metadata.rutaDatos(dir, num);
        CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
        long inicio = Formato.TAM_CABECERA;
        long fin = cab.finDatos;
        if (segs <= 1 || fin <= inicio + Formato.OFF_CARGA) return new long[] {inicio, fin};
        ListaLong cortes = new ListaLong();
        cortes.agregar(inicio);
        int siguienteCorte = 1;
        try (LectorSecuencial in = new LectorSecuencial(ruta, "r", inicio, fin)) {
            while (siguienteCorte < segs && in.siguiente()) {
                long objetivo = inicio + (fin - inicio) * siguienteCorte / segs;
                if (in.offset >= objetivo) {
                    if (in.offset > cortes.datos[cortes.n - 1] && in.offset < fin) {
                        cortes.agregar(in.offset);
                        siguienteCorte++;
                    }
                }
            }
        }
        if (cortes.datos[cortes.n - 1] < fin) cortes.agregar(fin);
        long[] res = new long[cortes.n];
        System.arraycopy(cortes.datos, 0, res, 0, cortes.n);
        return res;
    }

    // =====================================================================
    // FASE 1
    // =====================================================================

    /** Fase 1 para un segmento [ini, fin) de un archivo. Devuelve la cantidad de registros activos. */
    private static long recorrerSegmento(Path dir, Path tmp, int num, long ini, long fin, int segId,
            List<List<Path>> propios) throws IOException {
        Path ruta = Metadata.rutaDatos(dir, num);
        final int nCampos = Formato.CAMPOS.length;
        long[][] k = new long[nCampos][CAP_RUN];
        long[] locs = new long[CAP_RUN];
        long[] sortK = new long[CAP_RUN], sortV = new long[CAP_RUN];
        long[] tmpK = new long[CAP_RUN], tmpV = new long[CAP_RUN];
        int n = 0;
        long total = 0;
        try (LectorSecuencial in = new LectorSecuencial(ruta, "r", ini, fin)) {
            byte[] b = in.buf;
            while (in.siguiente()) {
                if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue; // eliminados no se indexan
                Formato.validarComun(b, in.pos, in.len);
                locs[n] = Formato.ubicacion(num, in.offset);
                k[0][n] = Bytes.getLong(b, in.pos + Formato.OFF_ID);
                k[1][n] = Bytes.getLong(b, in.pos + Formato.OFF_ESTACION);
                k[2][n] = Bytes.getInt(b, in.pos + Formato.OFF_PARAMETRO) & 0xFFFFFFFFL;
                k[3][n] = Bytes.getLong(b, in.pos + Formato.OFF_TS);
                k[4][n] = Bytes.getInt(b, in.pos + Formato.OFF_CUENCA) & 0xFFFFFFFFL;
                n++;
                if (n == CAP_RUN) {
                    volcarBloque(tmp, num, segId, k, locs, sortK, sortV, tmpK, tmpV, n, propios);
                    total += n;
                    n = 0;
                }
            }
        }
        if (n > 0) {
            volcarBloque(tmp, num, segId, k, locs, sortK, sortV, tmpK, tmpV, n, propios);
            total += n;
        }
        return total;
    }

    /** Ordena y vuelca un run por cada uno de los 5 campos. */
    private static void volcarBloque(Path tmp, int num, int segId, long[][] k, long[] locs,
            long[] sortK, long[] sortV, long[] tmpK, long[] tmpV, int n, List<List<Path>> propios) throws IOException {
        for (int c = 0; c < Formato.CAMPOS.length; c++) {
            System.arraycopy(k[c], 0, sortK, 0, n);
            System.arraycopy(locs, 0, sortV, 0, n);
            Ordenamiento.ordenar(sortK, sortV, n, tmpK, tmpV);
            List<Path> lista = propios.get(c);
            Path ruta = tmp.resolve(String.format("%s_F%03d_s%02d_%05d.run", Formato.CAMPOS[c], num, segId, lista.size()));
            try (EscritorBloques out = new EscritorBloques(ruta, 0)) {
                for (int i = 0; i < n; i++) out.escribirEntrada(sortK[i], sortV[i]);
            }
            lista.add(ruta);
        }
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
                if (n[r] == 0) continue;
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
        for (int j = 1; j < particiones; j++) {
            if (muestra.n == 0) cortes[j - 1] = Long.MAX_VALUE;
            else cortes[j - 1] = muestra.datos[(int) ((long) j * muestra.n / particiones)];
        }

        // lim[j][r] = primera entrada del run r que pertenece a la particion j
        long[][] limBruto = new long[particiones + 1][k];
        for (int r = 0; r < k; r++) {
            limBruto[particiones][r] = n[r];
            if (particiones == 1) continue;
            try (RandomAccessFile raf = new RandomAccessFile(rutas.get(r).toFile(), "r")) {
                for (int j = 1; j < particiones; j++) limBruto[j][r] = cotaInferiorRun(raf, n[r], cortes[j - 1], ocho);
            }
        }
        // Claves repetidas (p. ej. cuenca o parametro) pueden repetir la misma frontera:
        // se eliminan particiones vacias consecutivas para no crear archivos sin entradas.
        List<long[]> limites = new ArrayList<>();
        limites.add(limBruto[0]);
        for (int j = 1; j <= particiones; j++) {
            long[] actual = limBruto[j];
            long[] anterior = limites.get(limites.size() - 1);
            boolean igual = true;
            for (int r = 0; r < k; r++) {
                if (actual[r] != anterior[r]) {
                    igual = false;
                    break;
                }
            }
            if (!igual) limites.add(actual);
        }
        final int nPart = limites.size() - 1;
        final long[][] lim = limites.toArray(new long[0][]);
        for (int j = 0; j < nPart; j++) {
            final int part = j;
            tareas.add(() -> {
                long ti = System.nanoTime();
                byte[] cab = new byte[Formato.TAM_CAB_INDICE];
                Bytes.putInt(cab, 0, Formato.MAGIC_INDICE);
                Bytes.putInt(cab, 4, Formato.VERSION);
                Bytes.putInt(cab, 8, campo);
                Bytes.putInt(cab, 12, nPart);
                Bytes.putLong(cab, 24, generacion);
                long e = fusionarParticion(rutas, lim[part], lim[part + 1], rutaParcial(tmp, campo, part), cab);
                if (detalle) {
                    Consola.hilo("INDEX fase 2  indice por %-9s particion %d/%d: fusion de %d runs -> %,d entradas,"
                            + " %,d ms", Formato.CAMPOS[campo], part + 1, nPart, k, e,
                            (System.nanoTime() - ti) / 1_000_000);
                }
            });
        }
        return nPart;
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
            IOException errorCierre = null;
            for (LectorRun l : lectores) {
                if (l != null) {
                    try {
                        l.close();
                    } catch (IOException e) {
                        if (errorCierre == null) errorCierre = e;
                    }
                }
            }
            if (errorCierre != null) throw errorCierre;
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
