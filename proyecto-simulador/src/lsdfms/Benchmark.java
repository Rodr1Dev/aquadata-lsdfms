package lsdfms;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Mide INDEX() y PACK() con distinta cantidad de hilos sobre los mismos
 * datos y calcula speedup = T(1) / T(n) y eficiencia = speedup / n.
 * Cada configuracion se repite y se toma el mejor tiempo (reduce el ruido
 * del sistema operativo). PACK se ejecuta en modo simulacion para no
 * alterar los datos entre medidas.
 *
 * Equivalencia: tras cada configuracion se calcula el SHA-256 de indice.idx;
 * debe ser identico al de la corrida serial (1 hilo), porque las columnas
 * estan ordenadas por (clave, ubicacion) y no dependen del reparto de tareas.
 */
final class Benchmark {
    private Benchmark() {}

    static boolean ejecutar(Path dir, int[] hilos, int repeticiones, Path csv) throws Exception {
        Metadata.Catalogo cat = Metadata.leer(dir);
        String almacenamiento = almacenamiento(dir);
        Consola.log("BENCHMARK sobre %s (%,d registros, %d archivos, sistema de archivos %s). Nucleos logicos: %d."
                + " Mejor de %d corridas.", Consola.mb(cat.tamanoDatos()), cat.totalRegistros(), cat.archivos.size(),
                almacenamiento, Runtime.getRuntime().availableProcessors(), repeticiones);
        Consola.log("  Calentamiento (carga los archivos en la cache del sistema operativo)...");
        Indexador.construir(dir, hilos[hilos.length - 1], false);
        Compactador.compactar(dir, hilos[hilos.length - 1], true, false);

        long[] tIndex = new long[hilos.length], tF1 = new long[hilos.length], tF2 = new long[hilos.length];
        long[] tPack = new long[hilos.length];
        String[] hash = new String[hilos.length];
        for (int i = 0; i < hilos.length; i++) {
            tIndex[i] = tF1[i] = tF2[i] = tPack[i] = Long.MAX_VALUE;
            for (int rep = 0; rep < repeticiones; rep++) {
                Indexador.Resultado ri = Indexador.construir(dir, hilos[i], false);
                Compactador.Resultado rp = Compactador.compactar(dir, hilos[i], true, false);
                if (ri.msTotal < tIndex[i]) {
                    tIndex[i] = ri.msTotal;
                    tF1[i] = ri.msFase1;
                    tF2[i] = ri.msFase2;
                }
                tPack[i] = Math.min(tPack[i], rp.ms);
            }
            hash[i] = sha256(Metadata.rutaIndice(dir));
            Consola.log("  %2d hilo(s): INDEX %,7d ms (fase 1 datos: %,d ms, fase 2 un hilo por indice: %,d ms)"
                    + "   PACK %,7d ms   sha256 %s",
                    hilos[i], tIndex[i], tF1[i], tF2[i], tPack[i], hash[i].substring(0, 16));
        }

        boolean equivalentes = true;
        Consola.log("%n  %-6s | %10s %8s %10s | %10s %8s %10s | %s", "HILOS", "INDEX ms", "SPEEDUP", "EFICIENCIA",
                "PACK ms", "SPEEDUP", "EFICIENCIA", "INDICE = SERIAL");
        Files.createDirectories(csv.toAbsolutePath().getParent());
        // Se escribe a un temporal y se mueve: la API puede leer el CSV mientras el benchmark corre.
        Path tmp = csv.resolveSibling(csv.getFileName() + ".tmp");
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(tmp, StandardCharsets.UTF_8))) {
            w.println("hilos,index_ms,index_fase1_ms,index_fase2_ms,index_speedup,index_eficiencia,"
                    + "pack_ms,pack_speedup,pack_eficiencia,indice_sha256,igual_a_serial,almacenamiento");
            for (int i = 0; i < hilos.length; i++) {
                double si = (double) tIndex[0] / Math.max(1, tIndex[i]);
                double sp = (double) tPack[0] / Math.max(1, tPack[i]);
                double rel = (double) hilos[i] / hilos[0];
                boolean igual = hash[i].equals(hash[0]);
                equivalentes &= igual;
                Consola.log("  %-6d | %,10d %8.2f %9.0f%% | %,10d %8.2f %9.0f%% | %s", hilos[i], tIndex[i], si,
                        100 * si / rel, tPack[i], sp, 100 * sp / rel, igual ? "SI" : "NO");
                w.println(String.format(Locale.US, "%d,%d,%d,%d,%.3f,%.3f,%d,%.3f,%.3f,%s,%s,%s", hilos[i], tIndex[i],
                        tF1[i], tF2[i], si, si / rel, tPack[i], sp, sp / rel, hash[i], igual, almacenamiento));
            }
        }
        Metadata.mover(tmp, csv);
        Consola.log("  Equivalencia serial/paralelo del indice: %s", equivalentes ? "CORRECTA" : "DIFERENTE");
        Consola.log("  Resultados guardados en %s", csv);
        return equivalentes;
    }

    /**
     * Tipo de sistema de archivos donde estan los datos (ext4, tmpfs, NTFS...).
     * Se guarda junto a los tiempos porque en disco la escritura final de
     * INDEX y PACK puede dominar y ocultar el speedup de la CPU.
     */
    static String almacenamiento(Path dir) {
        try {
            return Files.getFileStore(dir.toAbsolutePath()).type();
        } catch (IOException e) {
            return "desconocido";
        }
    }

    static String sha256(Path ruta) throws IOException {
        try (InputStream in = Files.newInputStream(ruta)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest()) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 no disponible en la JVM", e);
        }
    }
}
