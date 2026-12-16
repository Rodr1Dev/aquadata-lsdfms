package lsdfms;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Comprueba en paralelo la consistencia del repositorio AquaData:
 *  1. Catalogo <-> archivos fisicos (cantidad, tamano, generacion, totales, eliminados).
 *  2. La cantidad de entradas de cada uno de los 5 indices = cantidad de registros activos.
 *  3. Muestra de registros activos: la tupla (clave, ubicacion) existe en cada indice
 *     mediante busqueda binaria compuesta O(log n).
 *  4. Muestra de entradas de cada indice: apuntan a un registro activo cuya clave
 *     para ese campo coincide con la clave indexada.
 */
final class Verificador {
    private Verificador() {}

    static boolean verificar(Path dir, int hilos, int paso) throws Exception {
        if (hilos < 1) throw new IllegalArgumentException("La cantidad de hilos debe ser >= 1");
        final int pasoFinal = Math.max(1, paso);
        Metadata.Catalogo cat = Metadata.leer(dir);
        List<Integer> fisicos = Metadata.descubrirArchivos(dir);
        long t0 = System.nanoTime();

        long erroresCatalogo = 0;
        if (fisicos.size() != cat.archivos.size()) {
            Consola.log("  CATALOGO: hay %d archivo(s) fisico(s) y el catalogo lista %d -> ERROR",
                    fisicos.size(), cat.archivos.size());
            erroresCatalogo++;
        }
        for (Metadata.InfoArchivo a : cat.archivos) {
            Path ruta = Metadata.rutaDatos(dir, a.num);
            if (!Files.exists(ruta)) {
                Consola.log("  CATALOGO: falta %s listado en metadata.cat -> ERROR", a.nombre);
                erroresCatalogo++;
                continue;
            }
            try {
                CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
                long tam = Files.size(ruta);
                if (cab.generacion != a.generacion || cab.totalRegistros != a.total || cab.eliminados != a.eliminados
                        || tam != a.tamano || cab.finDatos > tam) {
                    Consola.log("  CATALOGO: %s no coincide con su cabecera fisica -> ERROR", a.nombre);
                    erroresCatalogo++;
                }
            } catch (IOException e) {
                Consola.log("  CATALOGO: %s invalido (%s) -> ERROR", a.nombre, e.getMessage());
                erroresCatalogo++;
            }
        }

        final long[] cuenta = new long[4]; // activos, muestras, errores, campos comprobados
        final int nCampos = Formato.CAMPOS.length;
        List<PoolHilos.Tarea> tareas = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) {
            final int num = a.num;
            tareas.add(() -> {
                Path ruta = Metadata.rutaDatos(dir, num);
                CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
                long activos = 0, muestras = 0, errores = 0;
                Indice[] indices = new Indice[nCampos];
                try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
                    for (int c = 0; c < nCampos; c++) indices[c] = Indice.abrir(dir, c);
                    byte[] b = in.buf;
                    long[] claves = new long[nCampos];
                    while (in.siguiente()) {
                        if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                        Formato.validarComun(b, in.pos, in.len);
                        activos++;
                        if (activos % pasoFinal != 0) continue;
                        muestras++;
                        long esperado = Formato.ubicacion(num, in.offset);
                        Formato.claves(b, in.pos, claves);
                        for (int c = 0; c < nCampos; c++) {
                            if (!indices[c].contiene(claves[c], esperado)) errores++;
                        }
                    }
                } finally {
                    for (Indice idx : indices) {
                        if (idx != null) idx.close();
                    }
                }
                synchronized (cuenta) {
                    cuenta[0] += activos;
                    cuenta[1] += muestras;
                    cuenta[2] += errores;
                    cuenta[3] += muestras * nCampos;
                }
                Consola.hilo("VERIFICAR %s: %,d activos, %,d muestras x %d campos, %d errores",
                        Metadata.nombreDatos(num), activos, muestras, nCampos, errores);
            });
        }
        PoolHilos.ejecutar("verif", hilos, tareas);

        // Verificacion indice -> datos sobre muestras de entradas de cada campo
        long erroresIndice = 0, muestrasIndice = 0;
        for (int c = 0; c < nCampos; c++) {
            try (Indice idx = Indice.abrir(dir, c)) {
                boolean igual = idx.entradas == cuenta[0];
                Consola.log("  Indice por %-9s: %,d entradas vs %,d registros activos -> %s", Formato.CAMPOS[c],
                        idx.entradas, cuenta[0], igual ? "OK" : "ERROR");
                if (!igual) erroresIndice++;
                long[] r = verificarMuestrasIndice(dir, c, idx.entradas);
                erroresIndice += r[0];
                muestrasIndice += r[1];
            } catch (IOException e) {
                Consola.log("  Indice por %-9s: %s -> ERROR", Formato.CAMPOS[c], e.getMessage());
                erroresIndice++;
            }
        }

        long errores = cuenta[2] + erroresCatalogo + erroresIndice;
        boolean ok = errores == 0;
        Consola.log("VERIFICAR: %s (%,d muestras de registros x %d campos = %,d referencias comprobadas, %,d entradas de indice comprobadas, %d errores, %,d ms)",
                ok ? "CORRECTO" : "INCONSISTENTE", cuenta[1], nCampos, cuenta[3], muestrasIndice, errores,
                (System.nanoTime() - t0) / 1_000_000);
        return ok;
    }

    /** Devuelve {errores, muestras} leyendo entradas equiespaciadas de las particiones del indice. */
    private static long[] verificarMuestrasIndice(Path dir, int campo, long entradas) throws IOException {
        long errores = 0, muestras = 0;
        int partes = Metadata.particionesIndice(dir, campo);
        long paso = Math.max(1, entradas / 400);
        long global = 0;
        byte[] entrada = new byte[Formato.TAM_ENTRADA];
        for (int p = 0; p < partes; p++) {
            Path ruta = Metadata.rutaIndice(dir, campo, p);
            try (RandomAccessFile raf = new RandomAccessFile(ruta.toFile(), "r")) {
                byte[] cab = new byte[Formato.TAM_CAB_INDICE];
                raf.readFully(cab);
                long n = Bytes.getLong(cab, 16);
                for (long i = 0; i < n; i++, global++) {
                    if (global % paso != 0) continue;
                    raf.seek(Formato.TAM_CAB_INDICE + i * Formato.TAM_ENTRADA);
                    raf.readFully(entrada);
                    long clave = Bytes.getLong(entrada, 0);
                    long ubic = Bytes.getLong(entrada, 8);
                    muestras++;
                    try {
                        byte[] reg = Metadata.leerRegistro(dir, ubic);
                        if (reg[Formato.OFF_MARCA] != Formato.ACTIVO) {
                            errores++;
                        } else if (Formato.clave(reg, 0, campo) != clave) {
                            errores++;
                        }
                    } catch (IOException e) {
                        errores++;
                    }
                }
            }
        }
        return new long[] {errores, muestras};
    }
}
