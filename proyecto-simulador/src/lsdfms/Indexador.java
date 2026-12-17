package lsdfms;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * INDEX(): construccion paralela del indice del LSDFMS.
 *
 * Es un ordenamiento externo (los datos no caben en memoria) en dos fases
 * que combinan los dos tipos de paralelismo pedidos:
 *
 * FASE 1 - paralelismo a nivel de DATOS:
 *   los datos se particionan en tramos de ranuras (como las ranuras miden W
 *   bytes, el tramo [i, j) de Fk empieza en cabecera + i*W y se lee sin tocar
 *   el resto del archivo). Cada tarea recorre su tramo y, por cada registro
 *   ACTIVO, extrae las 5 claves y la ubicacion. Ordena cada campo (merge sort
 *   propio) y vuelca un "run" ordenado por campo. Los 'hilos' trabajadores
 *   toman tramos de una cola sincronizada hasta agotarlos.
 *
 * FASE 2 - paralelismo FUNCIONAL:
 *   cada indice es un hilo. Los 5 hilos (indice-id, indice-estacion, ...)
 *   fusionan los runs de su campo (mezcla de k vias con monticulo propio) y
 *   escriben su columna en el MISMO archivo indice.idx. Las columnas son
 *   regiones disjuntas calculadas de antemano (todas tienen N entradas), asi
 *   que no hace falta sincronizar las escrituras.
 *
 * Con hilos=1 todo se ejecuta en un solo hilo: es la referencia serial con la
 * que se compara el resultado paralelo (el archivo debe ser identico).
 * El indice solo guarda referencias (archivo + offset), nunca copia el dato.
 */
final class Indexador {
    private Indexador() {}

    static final String DIR_RUNS = "tmp_runs";
    static final int RANURAS_POR_TAREA = 1 << 18;   // 262,144 ranuras (~62 MB de datos) por tarea
    /**
     * Maximo de runs abiertos a la vez por hilo de fase 2. Con mas runs (repositorios de varios GB) se fusiona
     * por niveles: grupos de maxVias pasan a un run intermedio hasta que quedan maxVias o menos. Asi cada hilo
     * abre como mucho maxVias descriptores en lugar de uno por tramo. Solo la E2E lo baja para forzar varias
     * pasadas en un repositorio chico.
     */
    static int maxVias = 64;

    static final class Resultado {
        long activos;
        int tramos, runs;
        long msFase1, msFase2, msTotal;
    }

    private static final class Tramo {
        final int indice, num;
        final long desde, hasta;

        Tramo(int indice, int num, long desde, long hasta) {
            this.indice = indice;
            this.num = num;
            this.desde = desde;
            this.hasta = hasta;
        }
    }

    static Resultado construir(Path dir, int hilos, boolean detalle) throws Exception {
        Metadata.Catalogo cat = Metadata.leer(dir);
        long generacion = Metadata.generacionActual(dir, cat);
        Path tmp = dir.resolve(DIR_RUNS);
        borrarDirectorio(tmp);
        Files.createDirectories(tmp);
        final int nCampos = Formato.CAMPOS.length;

        // ---------- FASE 1: particionar los datos y generar runs ordenados ----------
        long t0 = System.nanoTime();
        List<Tramo> tramos = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) {
            CabeceraArchivo cab = CabeceraArchivo.leer(Metadata.rutaDatos(dir, a.num));
            for (long d = 0; d < cab.totalRegistros; d += RANURAS_POR_TAREA) {
                tramos.add(new Tramo(tramos.size(), a.num, d, Math.min(cab.totalRegistros, d + RANURAS_POR_TAREA)));
            }
        }
        final Path[][] runs = new Path[nCampos][tramos.size()];
        final long[] activos = new long[1];
        List<PoolHilos.Tarea> fase1 = new ArrayList<>();
        for (Tramo t : tramos) {
            fase1.add(() -> {
                long ti = System.nanoTime();
                long n = recorrerTramo(dir, tmp, t, runs);
                synchronized (activos) { // seccion critica: contador compartido
                    activos[0] += n;
                }
                if (detalle) {
                    Consola.hilo("INDEX fase 1  %s ranuras [%,d, %,d): %,d activos -> 5 runs, %,d ms",
                            Metadata.nombreDatos(t.num), t.desde, t.hasta, n, (System.nanoTime() - ti) / 1_000_000);
                }
            });
        }
        PoolHilos.ejecutar("index", hilos, fase1);
        long t1 = System.nanoTime();

        // ---------- FASE 2: un hilo por indice, cada uno escribe su columna ----------
        final long n = activos[0];
        Path destino = dir.resolve(Metadata.INDICE + ".tmp");
        try (RandomAccessFile raf = new RandomAccessFile(destino.toFile(), "rw")) {
            raf.setLength(0);
            raf.setLength(Formato.TAM_CAB_INDICE + nCampos * n * Formato.TAM_ENTRADA);
        }
        final long[] escritas = new long[nCampos];
        List<PoolHilos.Tarea> fase2 = new ArrayList<>();
        List<String> nombres = new ArrayList<>();
        int runsPorCampo = 0;
        for (int c = 0; c < nCampos; c++) {
            final int campo = c;
            final List<Path> propios = new ArrayList<>();
            for (Path p : runs[c]) {
                if (p != null) propios.add(p);
            }
            runsPorCampo = propios.size();
            final long inicio = Formato.TAM_CAB_INDICE + campo * n * Formato.TAM_ENTRADA;
            nombres.add("indice-" + Formato.CAMPOS[c]);
            fase2.add(() -> {
                long ti = System.nanoTime();
                List<Path> finales = reducir(propios, tmp, Formato.CAMPOS[campo]);
                escritas[campo] = fusionar(finales, destino, inicio, false);
                if (detalle) {
                    Consola.hilo("INDEX fase 2  columna %-9s: fusion de %d runs -> %,d entradas, %,d ms",
                            Formato.CAMPOS[campo], propios.size(), escritas[campo],
                                    (System.nanoTime() - ti) / 1_000_000);
                }
            });
        }
        if (hilos <= 1) {
            PoolHilos.ejecutar("fusion", 1, fase2);
        } else {
            PoolHilos.ejecutarFuncional(nombres, fase2);
        }
        for (int c = 0; c < nCampos; c++) {
            if (escritas[c] != n) {
                throw new IOException("La columna " + Formato.CAMPOS[c] + " tiene " + escritas[c]
                        + " entradas y se esperaban " + n);
            }
        }
        byte[] cab = new byte[Formato.TAM_CAB_INDICE];
        Bytes.putInt(cab, 0, Formato.MAGIC_INDICE);
        Bytes.putInt(cab, 4, Formato.VERSION);
        Bytes.putInt(cab, 8, nCampos);
        Bytes.putInt(cab, 12, Formato.ANCHO_RANURA);
        Bytes.putLong(cab, 16, n);
        Bytes.putLong(cab, 24, generacion);
        try (RandomAccessFile raf = new RandomAccessFile(destino.toFile(), "rw")) {
            raf.seek(0);
            raf.write(cab);
            raf.getFD().sync();
        }
        Metadata.mover(destino, Metadata.rutaIndice(dir));
        long t2 = System.nanoTime();

        borrarDirectorio(tmp);
        Metadata.actualizar(dir, cat.archivos.size(), "INDEX (" + hilos + " hilos)");

        Resultado r = new Resultado();
        r.activos = n;
        r.tramos = tramos.size();
        r.runs = runsPorCampo;
        r.msFase1 = (t1 - t0) / 1_000_000;
        r.msFase2 = (t2 - t1) / 1_000_000;
        r.msTotal = (t2 - t0) / 1_000_000;
        return r;
    }

    // =====================================================================
    // FASE 1
    // =====================================================================

    /** Fase 1 para un tramo de ranuras. Devuelve la cantidad de registros activos. */
    private static long recorrerTramo(Path dir, Path tmp, Tramo t, Path[][] runs) throws IOException {
        Path ruta = Metadata.rutaDatos(dir, t.num);
        CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
        int cap = (int) (t.hasta - t.desde);
        final int nCampos = Formato.CAMPOS.length;
        long[][] claves = new long[nCampos][cap];
        long[] ubic = new long[cap];
        int n = 0;
        try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab, t.desde, t.hasta)) {
            byte[] b = in.buf;
            while (in.siguiente()) {
                if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue; // eliminados no se indexan
                for (int c = 0; c < nCampos; c++) claves[c][n] = Formato.clave(b, in.pos, c);
                ubic[n] = Formato.ubicacion(t.num, in.offset);
                n++;
            }
        }
        if (n == 0) return 0;
        long[] v = new long[n], tk = new long[n], tv = new long[n];
        for (int c = 0; c < nCampos; c++) {
            System.arraycopy(ubic, 0, v, 0, n);
            Ordenamiento.ordenar(claves[c], v, n, tk, tv);
            Path destino = tmp.resolve(String.format("%s_t%05d.run", Formato.CAMPOS[c], t.indice));
            try (EscritorBloques out = new EscritorBloques(destino, 0)) {
                for (int i = 0; i < n; i++) out.escribirEntrada(claves[c][i], v[i]);
            }
            runs[c][t.indice] = destino; // cada tarea escribe solo su propia casilla
        }
        return n;
    }

    // =====================================================================
    // FASE 2
    // =====================================================================

    /** Lector secuencial de un run: entradas de 16 bytes leidas por bloques. */
    private static final class LectorRun implements Closeable {
        final RandomAccessFile raf;
        final byte[] buf;
        int pos = 0, fin = 0;
        long porLeer; // bytes que aun no se cargaron
        long clave, valor;

        LectorRun(Path ruta, int tamBuffer) throws IOException {
            raf = new RandomAccessFile(ruta.toFile(), "r");
            porLeer = raf.length();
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
     * Escribe la columna a partir de 'inicio' dentro del archivo de indice.
     */
    /** Fusiona por niveles hasta que quedan maxVias runs o menos; borra los runs ya fusionados. */
    private static List<Path> reducir(List<Path> runs, Path tmp, String campo) throws IOException {
        for (int nivel = 0; runs.size() > maxVias; nivel++) {
            List<Path> siguiente = new ArrayList<>();
            for (int g = 0; g < runs.size(); g += maxVias) {
                List<Path> grupo = runs.subList(g, Math.min(runs.size(), g + maxVias));
                if (grupo.size() == 1) {
                    siguiente.add(grupo.get(0));
                    continue;
                }
                Path intermedio = tmp.resolve(String.format("%s_n%d_g%05d.run", campo, nivel, g / maxVias));
                fusionar(grupo, intermedio, 0, true);
                for (Path p : grupo) Files.delete(p);
                siguiente.add(intermedio);
            }
            runs = siguiente;
        }
        return runs;
    }

    private static long fusionar(List<Path> rutas, Path destino, long inicio, boolean vaciar) throws IOException {
        int k = rutas.size();
        // buffer por run: hasta 64 KB, sin pasar de ~32 MB en total por hilo
        int tamBuffer = Math.max(4096, Math.min(1 << 16, (32 << 20) / Math.max(1, k))) & ~(Formato.TAM_ENTRADA - 1);
        LectorRun[] lectores = new LectorRun[k];
        long[] hk = new long[k], hv = new long[k];
        int[] hs = new int[k];
        int tam = 0;
        long entradas = 0;
        try (EscritorBloques out = new EscritorBloques(destino, inicio, vaciar)) {
            for (int i = 0; i < k; i++) {
                lectores[i] = new LectorRun(rutas.get(i), tamBuffer);
                if (!lectores[i].siguiente()) continue;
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
