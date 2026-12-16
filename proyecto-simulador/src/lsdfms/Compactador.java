package lsdfms;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * PACK(): compactacion paralela del LSDFMS.
 *
 * Cada hilo toma un archivo Fk, lo recorre y copia a un archivo nuevo
 * (Fk.dat.tmp) unicamente los registros ACTIVOS; los marcados como
 * eliminados no se copian, es decir, se eliminan fisicamente. Al final el
 * archivo nuevo reemplaza al original y su "generacion" aumenta en 1.
 *
 * Como los registros cambian de posicion, los indices anteriores quedan
 * invalidados: se borran y se reconstruyen con INDEX() (reindexacion paralela).
 *
 * Con simular=true hace todo el trabajo pero descarta el resultado
 * (sirve para medir tiempos con distinta cantidad de hilos).
 */
final class Compactador {
    private Compactador() {}

    static final class Resultado {
        long registrosAntes, registrosDespues, bytesAntes, bytesDespues, ms;
    }

    static Resultado compactar(Path dir, int hilos, boolean simular, boolean detalle) throws Exception {
        Metadata.Catalogo cat = Metadata.leer(dir);
        final Resultado res = new Resultado();
        long t0 = System.nanoTime();
        List<PoolHilos.Tarea> tareas = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) {
            final int num = a.num;
            tareas.add(() -> {
                long ti = System.nanoTime();
                long[] r = compactarArchivo(dir, num, simular);
                synchronized (res) {
                    res.registrosAntes += r[0];
                    res.registrosDespues += r[1];
                    res.bytesAntes += r[2];
                    res.bytesDespues += r[3];
                }
                if (detalle) {
                    Consola.hilo("PACK %s: %,d -> %,d registros, %s -> %s, %,d ms", Metadata.nombreDatos(num), r[0],
                            r[1], Consola.mb(r[2]), Consola.mb(r[3]), (System.nanoTime() - ti) / 1_000_000);
                }
            });
        }
        PoolHilos.ejecutar("pack", hilos, tareas);
        res.ms = (System.nanoTime() - t0) / 1_000_000;

        if (!simular) {
            // Las posiciones cambiaron: los indices viejos ya no sirven.
            for (int c = 0; c < Formato.CAMPOS.length; c++) Metadata.borrarIndices(dir, c);
            Metadata.actualizar(dir, cat.archivos.size(), "PACK (" + hilos + " hilos)");
        }
        return res;
    }

    /** Devuelve {registrosAntes, registrosDespues, bytesAntes, bytesDespues}. */
    private static long[] compactarArchivo(Path dir, int num, boolean simular) throws IOException {
        Path original = Metadata.rutaDatos(dir, num);
        Path nuevo = dir.resolve(original.getFileName() + ".tmp");
        CabeceraArchivo cab = CabeceraArchivo.leer(original);
        CabeceraArchivo cabNueva = new CabeceraArchivo();
        cabNueva.numArchivo = num;
        cabNueva.generacion = cab.generacion + 1;
        cabNueva.idMin = Long.MAX_VALUE;
        long leidos = 0, copiados = 0;

        try (LectorSecuencial in = new LectorSecuencial(original, "r", cab.finDatos);
             EscritorBloques out = new EscritorBloques(nuevo, Formato.TAM_CABECERA)) {
            byte[] b = in.buf;
            while (in.siguiente()) {
                leidos++;
                if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue; // eliminacion fisica
                out.escribir(b, in.pos, in.len);
                long id = Bytes.getLong(b, in.pos + Formato.OFF_ID);
                if (id < cabNueva.idMin) cabNueva.idMin = id;
                if (id > cabNueva.idMax) cabNueva.idMax = id;
                copiados++;
            }
            if (copiados == 0) cabNueva.idMin = 0;
            cabNueva.totalRegistros = copiados;
            cabNueva.finDatos = out.posicion();
            out.escribirEn(0, cabNueva.codificar());
        }

        if (simular) {
            Files.delete(nuevo);
        } else {
            Files.move(nuevo, original, StandardCopyOption.REPLACE_EXISTING);
        }
        return new long[] {leidos, copiados, cab.finDatos, cabNueva.finDatos};
    }
}
