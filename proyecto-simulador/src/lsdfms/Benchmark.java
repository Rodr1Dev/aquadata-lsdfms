package lsdfms;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Mide INDEX() y PACK() con distinta cantidad de hilos sobre los mismos
 * datos y calcula speedup = T(1) / T(n) y eficiencia = speedup / n.
 * Cada configuracion se repite y se toma el mejor tiempo (reduce el ruido
 * del sistema operativo). PACK se ejecuta en modo simulacion para no
 * alterar los datos entre medidas.
 */
final class Benchmark {
    private Benchmark() {}

    static void ejecutar(Path dir, int[] hilos, int repeticiones, Path csv) throws Exception {
        Metadata.Catalogo cat = Metadata.leer(dir);
        Consola.log("BENCHMARK sobre %s (%,d registros, %d archivos). Nucleos logicos: %d. Mejor de %d corridas.",
                Consola.mb(cat.tamanoDatos()), cat.totalRegistros(), cat.archivos.size(),
                Runtime.getRuntime().availableProcessors(), repeticiones);
        Consola.log("  Calentamiento (carga los archivos en la cache del sistema operativo)...");
        Indexador.construir(dir, hilos[hilos.length - 1], false);
        Compactador.compactar(dir, hilos[hilos.length - 1], true, false);

        long[] tIndex = new long[hilos.length], tF1 = new long[hilos.length], tF2 = new long[hilos.length];
        long[] tPack = new long[hilos.length];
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
            Consola.log("  %2d hilo(s): INDEX %,7d ms (fase 1: %,d ms, fase 2: %,d ms)   PACK %,7d ms", hilos[i],
                    tIndex[i], tF1[i], tF2[i], tPack[i]);
        }

        Consola.log("%n  %-6s | %10s %8s %10s | %10s %8s %10s", "HILOS", "INDEX ms", "SPEEDUP", "EFICIENCIA",
                "PACK ms", "SPEEDUP", "EFICIENCIA");
        Files.createDirectories(csv.toAbsolutePath().getParent());
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(csv, StandardCharsets.UTF_8))) {
            w.println("hilos,index_ms,index_fase1_ms,index_fase2_ms,index_speedup,index_eficiencia,"
                    + "pack_ms,pack_speedup,pack_eficiencia");
            for (int i = 0; i < hilos.length; i++) {
                double si = (double) tIndex[0] / Math.max(1, tIndex[i]);
                double sp = (double) tPack[0] / Math.max(1, tPack[i]);
                double rel = (double) hilos[i] / hilos[0];
                Consola.log("  %-6d | %,10d %8.2f %9.0f%% | %,10d %8.2f %9.0f%%", hilos[i], tIndex[i], si,
                        100 * si / rel, tPack[i], sp, 100 * sp / rel);
                w.println(String.format(Locale.US, "%d,%d,%d,%d,%.3f,%.3f,%d,%.3f,%.3f", hilos[i], tIndex[i], tF1[i],
                        tF2[i], si, si / rel, tPack[i], sp, sp / rel));
            }
        }
        Consola.log("  Resultados guardados en %s", csv);
    }
}
