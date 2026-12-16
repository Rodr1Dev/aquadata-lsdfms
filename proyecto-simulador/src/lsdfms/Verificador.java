package lsdfms;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Comprueba (en paralelo) que los indices son consistentes con los datos:
 *  1. La cantidad de entradas de cada indice = cantidad de registros activos.
 *  2. Para 1 de cada 'paso' registros activos, la busqueda binaria por id
 *     devuelve exactamente el archivo y offset donde el registro esta.
 *  3. Lo mismo para el indice por pid (la ubicacion aparece entre las del pid).
 */
final class Verificador {
    private Verificador() {}

    static boolean verificar(Path dir, int hilos, int paso) throws Exception {
        Metadata.Catalogo cat = Metadata.leer(dir);
        final long[] cuenta = new long[3]; // activos, muestras, errores
        long t0 = System.nanoTime();
        List<PoolHilos.Tarea> tareas = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) {
            final int num = a.num;
            tareas.add(() -> {
                Path ruta = Metadata.rutaDatos(dir, num);
                CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
                long activos = 0, muestras = 0, errores = 0;
                try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos);
                     Indice porId = Indice.abrir(dir, Formato.CAMPO_ID);
                     Indice porPid = Indice.abrir(dir, Formato.CAMPO_PID)) {
                    byte[] b = in.buf;
                    while (in.siguiente()) {
                        if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                        activos++;
                        if (activos % paso != 0) continue;
                        muestras++;
                        long esperado = Formato.ubicacion(num, in.offset);
                        if (porId.buscar(Bytes.getLong(b, in.pos + Formato.OFF_ID)) != esperado) errores++;
                        ListaLong delPid = porPid.buscarTodos(Bytes.getLong(b, in.pos + Formato.OFF_PID));
                        boolean esta = false;
                        for (int i = 0; i < delPid.n && !esta; i++) esta = delPid.datos[i] == esperado;
                        if (!esta) errores++;
                    }
                }
                synchronized (cuenta) {
                    cuenta[0] += activos;
                    cuenta[1] += muestras;
                    cuenta[2] += errores;
                }
                Consola.hilo("VERIFICAR %s: %,d activos, %,d muestras, %d errores", Metadata.nombreDatos(num),
                        activos, muestras, errores);
            });
        }
        PoolHilos.ejecutar("verif", hilos, tareas);

        boolean ok = cuenta[2] == 0;
        for (int c = 0; c < Formato.CAMPOS.length; c++) {
            try (Indice idx = Indice.abrir(dir, c)) {
                boolean igual = idx.entradas == cuenta[0];
                Consola.log("  Indice por %-3s: %,d entradas vs %,d registros activos -> %s", Formato.CAMPOS[c],
                        idx.entradas, cuenta[0], igual ? "OK" : "ERROR");
                ok &= igual;
            }
        }
        Consola.log("VERIFICAR: %s (%,d referencias comprobadas, %d errores, %,d ms)",
                ok ? "CORRECTO" : "INCONSISTENTE", cuenta[1] * 2, cuenta[2], (System.nanoTime() - t0) / 1_000_000);
        return ok;
    }
}
