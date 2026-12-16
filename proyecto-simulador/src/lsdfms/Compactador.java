package lsdfms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * PACK(): compactacion paralela y recuperable del LSDFMS.
 *
 * FASE A (paralela, un hilo por archivo): cada hilo recorre su Fk y copia a
 *   Fk.dat.tmp unicamente las ranuras de registros ACTIVOS; las de registros
 *   marcados no se copian, es decir, se eliminan fisicamente. Escribe la
 *   cabecera nueva (generacion + 1) y valida el temporal. Los originales no
 *   se tocan: si algo falla aqui, basta borrar los .tmp.
 * CONFIRMACION: se escribe pack.journal con los archivos y las generaciones
 *   esperadas. Desde ese punto la operacion se completa siempre hacia adelante.
 * COMMIT: cada .tmp reemplaza a su original (move atomico). Si el proceso se
 *   corta aqui, Recuperador lee el journal y termina los reemplazos.
 * FINAL: se borra el indice (las posiciones cambiaron), se actualiza la
 *   metadata y se elimina el journal. El coordinador reindexa con INDEX().
 *
 * Con simular=true hace la fase A y descarta el resultado (sirve para medir
 * tiempos con distinta cantidad de hilos sin alterar los datos).
 */
final class Compactador {
    private Compactador() {}

    static final String JOURNAL = "pack.journal";

    static final class Resultado {
        long registrosAntes, registrosDespues, bytesAntes, bytesDespues, ms;
    }

    static Resultado compactar(Path dir, int hilos, boolean simular, boolean detalle) throws Exception {
        return compactar(dir, hilos, simular, detalle, null);
    }

    /** fallo = "pre" (tras la fase A) o "mid" (tras reemplazar el primer archivo) corta el proceso en seco. */
    static Resultado compactar(Path dir, int hilos, boolean simular, boolean detalle, String fallo) throws Exception {
        if (Files.exists(dir.resolve(JOURNAL))) {
            throw new IOException("Hay un PACK interrumpido (" + JOURNAL + "). Ejecute 'recuperar' primero.");
        }
        Metadata.Catalogo cat = Metadata.leer(dir);
        final Resultado res = new Resultado();
        final int[] generaciones = new int[cat.archivos.size() + 1];
        long t0 = System.nanoTime();
        List<PoolHilos.Tarea> tareas = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) {
            final int num = a.num;
            tareas.add(() -> {
                long ti = System.nanoTime();
                long[] r = compactarArchivo(dir, num, generaciones);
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
        try {
            PoolHilos.ejecutar("pack", hilos, tareas);
        } catch (Exception e) {
            borrarTemporales(dir, cat);
            throw e;
        }
        if (simular) {
            borrarTemporales(dir, cat);
            res.ms = (System.nanoTime() - t0) / 1_000_000;
            return res;
        }
        if ("pre".equals(fallo)) cortar("FALLO SIMULADO 'pre': fase A terminada, journal no escrito");

        escribirJournal(dir, cat, generaciones);
        boolean primero = true;
        for (Metadata.InfoArchivo a : cat.archivos) {
            Path original = Metadata.rutaDatos(dir, a.num);
            Metadata.mover(temporal(original), original);
            if (primero && "mid".equals(fallo)) cortar("FALLO SIMULADO 'mid': " + a.nombre + " reemplazado, resto pendiente");
            primero = false;
        }
        finalizar(dir, cat.archivos.size(), "PACK (" + hilos + " hilos)");
        res.ms = (System.nanoTime() - t0) / 1_000_000;
        return res;
    }

    static Path temporal(Path original) {
        return original.resolveSibling(original.getFileName() + ".tmp");
    }

    /** Termina el proceso sin limpieza, como un corte de energia: solo para pruebas de recuperacion. */
    private static void cortar(String motivo) {
        Consola.log("%s", motivo);
        System.out.flush();
        Runtime.getRuntime().halt(3);
    }

    private static void borrarTemporales(Path dir, Metadata.Catalogo cat) throws IOException {
        for (Metadata.InfoArchivo a : cat.archivos) Files.deleteIfExists(temporal(Metadata.rutaDatos(dir, a.num)));
    }

    private static void escribirJournal(Path dir, Metadata.Catalogo cat, int[] generaciones) throws IOException {
        StringBuilder sb = new StringBuilder("PACK AquaData v2\n");
        for (Metadata.InfoArchivo a : cat.archivos) sb.append(a.nombre).append(' ').append(generaciones[a.num]).append('\n');
        Path tmp = dir.resolve(JOURNAL + ".tmp");
        Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8));
        Metadata.mover(tmp, dir.resolve(JOURNAL));
    }

    static void finalizar(Path dir, int archivos, String operacion) throws IOException {
        Metadata.borrarIndice(dir); // las posiciones cambiaron: el indice ya no sirve
        Metadata.actualizar(dir, archivos, operacion);
        Files.deleteIfExists(dir.resolve(JOURNAL));
    }

    /** Fase A para un archivo. Devuelve {registrosAntes, registrosDespues, bytesAntes, bytesDespues}. */
    private static long[] compactarArchivo(Path dir, int num, int[] generaciones) throws IOException {
        Path original = Metadata.rutaDatos(dir, num);
        Path nuevo = temporal(original);
        CabeceraArchivo cab = CabeceraArchivo.leer(original);
        CabeceraArchivo cabNueva = new CabeceraArchivo();
        cabNueva.numArchivo = num;
        cabNueva.generacion = cab.generacion + 1;
        cabNueva.ancho = cab.ancho;
        cabNueva.idMin = Long.MAX_VALUE;
        long leidos = 0, copiados = 0;

        try (LectorSecuencial in = new LectorSecuencial(original, "r", cab);
             EscritorBloques out = new EscritorBloques(nuevo, Formato.TAM_CABECERA)) {
            byte[] b = in.buf;
            while (in.siguiente()) {
                leidos++;
                if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue; // eliminacion fisica
                out.escribirRanura(b, in.pos, in.len, cab.ancho);
                long id = Bytes.getLong(b, in.pos + Formato.OFF_ID);
                if (id < cabNueva.idMin) cabNueva.idMin = id;
                if (id > cabNueva.idMax) cabNueva.idMax = id;
                cabNueva.bytesUtiles += in.len;
                copiados++;
            }
            if (copiados == 0) cabNueva.idMin = 0;
            cabNueva.totalRegistros = copiados;
            cabNueva.finDatos = out.posicion();
            out.escribirEn(0, cabNueva.codificar());
            out.raf.getFD().sync();
        }
        if (leidos != cab.totalRegistros || copiados != cab.totalRegistros - cab.eliminados) {
            throw new IOException(original.getFileName() + ": se leyeron " + leidos + " registros y se copiaron "
                    + copiados + "; la cabecera declara " + cab.totalRegistros + " con " + cab.eliminados + " eliminados");
        }
        CabeceraArchivo control = CabeceraArchivo.leer(nuevo); // valida magic, version, fin de datos y tamano
        if (control.generacion != cabNueva.generacion || control.totalRegistros != copiados || control.eliminados != 0) {
            throw new IOException(nuevo.getFileName() + ": la validacion del temporal fallo");
        }
        synchronized (generaciones) {
            generaciones[num] = cabNueva.generacion;
        }
        return new long[] {leidos, copiados, cab.finDatos, cabNueva.finDatos};
    }
}
