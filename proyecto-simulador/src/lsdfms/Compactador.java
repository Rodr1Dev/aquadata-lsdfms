package lsdfms;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * PACK(): compactacion paralela y recuperable del LSDFMS AquaData.
 *
 * FASE A (paralela, un hilo por archivo): recorre Fk.dat y copia solo los
 *   registros ACTIVOS a Fk.dat.tmp; escribe la cabecera nueva con
 *   generacion+1, eliminados=0 y valida el temporal (cabecera, generacion,
 *   tamano, total). Los archivos originales no se tocan.
 *
 * PUNTO DE CONFIRMACION: se escribe el journal pack.journal con la lista de
 *   archivos y las generaciones esperadas.
 *
 * COMMIT: reemplaza atomicamente cada Fk.dat.tmp por Fk.dat. Si el proceso
 *   falla a mitad, Recuperador lee el journal y completa los reemplazos
 *   pendientes (roll-forward) usando los .tmp ya validados.
 *
 * FINALIZACION: borra los indices obsoletos, actualiza metadata.cat y elimina
 *   el journal. El coordinador ejecuta luego INDEX() para reconstruir los 5 indices.
 *
 * Con simular=true hace todo el trabajo pero descarta los temporales (sirve
 * para medir tiempos con distinta cantidad de hilos sin alterar el repositorio).
 * fallo="pre" simula un fallo antes del journal; fallo="mid" falla tras
 * reemplazar el primer archivo (solo para pruebas E2E de recuperacion).
 */
final class Compactador {
    private Compactador() {}

    static final String JOURNAL = "pack.journal";

    static final class Resultado {
        long registrosAntes, registrosDespues, bytesAntes, bytesDespues, ms, msFaseA, msCommit;
    }

    static Resultado compactar(Path dir, int hilos, boolean simular, boolean detalle) throws Exception {
        return compactar(dir, hilos, simular, detalle, null);
    }

    static Resultado compactar(Path dir, int hilos, boolean simular, boolean detalle, String fallo) throws Exception {
        if (hilos < 1) throw new IllegalArgumentException("La cantidad de hilos debe ser >= 1");
        if (Files.exists(dir.resolve(JOURNAL))) {
            throw new IOException("Existe un PACK sin recuperar (" + JOURNAL + "). Ejecute primero 'recuperar'.");
        }
        Metadata.Catalogo cat = Metadata.leer(dir);
        if (cat.archivos.isEmpty()) throw new IOException("El repositorio no tiene archivos de datos. Ejecute 'generar'.");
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
        res.msFaseA = (System.nanoTime() - t0) / 1_000_000;
        if (simular) {
            res.ms = res.msFaseA;
            res.msCommit = 0;
            return res;
        }

        if ("pre".equalsIgnoreCase(fallo)) {
            throw new IOException("Fallo simulado de PACK antes del punto de confirmacion: los originales no se modificaron;"
                    + " los temporales .tmp quedaron huerfanos (ejecute 'recuperar').");
        }

        // Punto de confirmacion: journal atomico con los archivos y generaciones esperadas.
        long tCommit = System.nanoTime();
        StringBuilder journal = new StringBuilder();
        journal.append("AQUADATA-PACK-JOURNAL v1").append('\n');
        for (Metadata.InfoArchivo a : cat.archivos) {
            CabeceraArchivo cab = CabeceraArchivo.leer(Metadata.rutaDatos(dir, a.num));
            journal.append(a.num).append(' ').append(cab.generacion).append(' ').append(cab.generacion + 1).append('\n');
        }
        Path jtmp = dir.resolve(JOURNAL + ".tmp");
        Files.writeString(jtmp, journal.toString(), StandardCharsets.UTF_8);
        moverAtomico(jtmp, dir.resolve(JOURNAL));

        boolean primerReemplazo = true;
        for (Metadata.InfoArchivo a : cat.archivos) {
            if (detalle) {
                Consola.log("PACK commit %s: reemplazando archivo compactado...", Metadata.nombreDatos(a.num));
            }
            Path original = Metadata.rutaDatos(dir, a.num);
            Path tmp = tmpDe(original);
            if (!Files.exists(tmp)) {
                throw new IOException("Falta el temporal de PACK para " + Metadata.nombreDatos(a.num));
            }
            CabeceraArchivo cabTmp = CabeceraArchivo.leer(tmp);
            if (cabTmp.numArchivo != a.num) {
                throw new IOException("Temporal de PACK con numero de archivo invalido: " + Metadata.nombreDatos(a.num));
            }
            moverAtomico(tmp, original);
            if (primerReemplazo && "mid".equalsIgnoreCase(fallo)) {
                throw new IOException("Fallo simulado de PACK despues de reemplazar " + Metadata.nombreDatos(a.num)
                        + ": journal y temporales restantes presentes; ejecute 'recuperar'.");
            }
            primerReemplazo = false;
        }

        // Los indices anteriores quedan obsoletos por el cambio de generacion.
        Metadata.borrarTodosLosIndices(dir);
        Files.deleteIfExists(dir.resolve(JOURNAL));
        Files.deleteIfExists(dir.resolve(JOURNAL + ".tmp"));
        Metadata.actualizar(dir, cat.archivos.size(), "PACK (" + hilos + " hilos)");
        res.msCommit = (System.nanoTime() - tCommit) / 1_000_000;
        res.ms = (System.nanoTime() - t0) / 1_000_000;
        return res;
    }

    static Path tmpDe(Path original) {
        return original.resolveSibling(original.getFileName() + ".tmp");
    }

    static void moverAtomico(Path origen, Path destino) throws IOException {
        try {
            Files.move(origen, destino, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(origen, destino, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Compacta un archivo. Devuelve {registrosAntes, registrosDespues, bytesAntes, bytesDespues}.
     * Valida el temporal antes de darlo por bueno; si simular=true lo borra.
     */
    private static long[] compactarArchivo(Path dir, int num, boolean simular) throws IOException {
        Path original = Metadata.rutaDatos(dir, num);
        if (!Files.exists(original)) throw new IOException("No existe el archivo de datos " + Metadata.nombreDatos(num));
        Path nuevo = tmpDe(original);
        CabeceraArchivo cab = CabeceraArchivo.leer(original);
        long tamanoOriginal = Files.size(original);
        if (cab.finDatos > tamanoOriginal) {
            throw new IOException("Archivo truncado: " + Metadata.nombreDatos(num) + " (finDatos " + cab.finDatos
                    + " > tamano " + tamanoOriginal + ")");
        }
        CabeceraArchivo cabNueva = new CabeceraArchivo();
        cabNueva.numArchivo = num;
        cabNueva.generacion = cab.generacion + 1;
        cabNueva.idMin = Long.MAX_VALUE;
        cabNueva.idMax = Long.MIN_VALUE;
        long leidos = 0, copiados = 0;

        try (LectorSecuencial in = new LectorSecuencial(original, "r", cab.finDatos);
             EscritorBloques out = new EscritorBloques(nuevo, Formato.TAM_CABECERA)) {
            byte[] b = in.buf;
            while (in.siguiente()) {
                leidos++;
                Formato.validarComun(b, in.pos, in.len);
                if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue; // eliminacion fisica
                out.escribir(b, in.pos, in.len);
                long id = Bytes.getLong(b, in.pos + Formato.OFF_ID);
                if (id < cabNueva.idMin) cabNueva.idMin = id;
                if (id > cabNueva.idMax) cabNueva.idMax = id;
                copiados++;
            }
            if (copiados == 0) {
                cabNueva.idMin = 0;
                cabNueva.idMax = 0;
            }
            cabNueva.totalRegistros = copiados;
            cabNueva.eliminados = 0;
            cabNueva.bytesEliminados = 0;
            cabNueva.finDatos = out.posicion();
            out.escribirEn(0, cabNueva.codificar());
        }

        // Validacion del temporal antes de la fase de commit
        try {
            CabeceraArchivo check = CabeceraArchivo.leer(nuevo);
            long tamanoNuevo = Files.size(nuevo);
            if (check.numArchivo != num || check.generacion != cab.generacion + 1
                    || check.totalRegistros != copiados || check.eliminados != 0
                    || check.finDatos != tamanoNuevo || check.finDatos < Formato.TAM_CABECERA) {
                throw new IOException("Temporal de PACK invalido para " + Metadata.nombreDatos(num)
                        + ": cabecera/tamano no coinciden con lo copiado");
            }
        } catch (IOException e) {
            Files.deleteIfExists(nuevo);
            throw e;
        }

        if (simular) {
            Files.delete(nuevo);
        }
        return new long[] {leidos, copiados, tamanoOriginal, cabNueva.finDatos};
    }
}
