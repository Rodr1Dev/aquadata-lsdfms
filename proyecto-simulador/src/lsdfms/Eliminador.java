package lsdfms;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Eliminacion LOGICA: solo cambia el byte "marca" del registro (0 -> 1).
 * El registro sigue ocupando espacio hasta que se ejecute PACK().
 *
 *  - eliminarPorId / eliminarPorPid: usan el indice y acceso directo.
 *  - purgar: eliminacion masiva en paralelo segun una regla del negocio
 *    (procesos con cierto estado final, o de cierto usuario), junto con
 *    todos sus turnos y eventos.
 */
final class Eliminador {
    private Eliminador() {}

    /** Marca los registros de las ubicaciones dadas. Devuelve cuantos se marcaron. */
    private static int marcar(Path dir, ListaLong ubicaciones) throws IOException {
        int marcados = 0;
        for (int i = 0; i < ubicaciones.n; i++) {
            long u = ubicaciones.datos[i];
            Path ruta = Metadata.rutaDatos(dir, Formato.archivoDe(u));
            try (RandomAccessFile raf = new RandomAccessFile(ruta.toFile(), "rw")) {
                long off = Formato.offsetDe(u);
                raf.seek(off);
                int len = raf.readInt();
                raf.seek(off + Formato.OFF_MARCA);
                if (raf.read() == Formato.ELIMINADO) continue;
                raf.seek(off + Formato.OFF_MARCA);
                raf.write(Formato.ELIMINADO);
                CabeceraArchivo cab = CabeceraArchivo.leer(raf);
                cab.eliminados++;
                cab.bytesEliminados += len;
                cab.escribir(raf);
                marcados++;
            }
        }
        if (marcados > 0) Metadata.actualizar(dir, 0, "ELIMINAR");
        return marcados;
    }

    static int eliminarPorId(Path dir, long id) throws IOException {
        ListaLong u = new ListaLong();
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
            long ubic = idx.buscar(id);
            if (ubic >= 0) u.agregar(ubic);
        }
        return marcar(dir, u);
    }

    static int eliminarPorPid(Path dir, long pid) throws IOException {
        ListaLong u;
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_PID)) {
            u = idx.buscarTodos(pid);
        }
        return marcar(dir, u);
    }

    /**
     * Purga paralela. Exactamente uno de los criterios debe venir:
     * estado (>= 0) o usuario (!= null).
     *
     * Pasada 1 (paralela): cada hilo recorre un archivo y junta los pid de
     *   los registros PROCESO que cumplen el criterio.
     * Pasada 2 (paralela): cada hilo recorre un archivo y marca todo registro
     *   cuyo pid este en el conjunto (busqueda binaria en un arreglo ordenado).
     */
    static long[] purgar(Path dir, int hilos, int estado, String usuario, boolean detalle) throws Exception {
        Metadata.Catalogo cat = Metadata.leer(dir);
        final byte[] usuarioBytes = usuario == null ? null : usuario.getBytes(StandardCharsets.UTF_8);
        final ListaLong pids = new ListaLong();

        List<PoolHilos.Tarea> pasada1 = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) {
            final int num = a.num;
            pasada1.add(() -> {
                Path ruta = Metadata.rutaDatos(dir, num);
                CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
                ListaLong propios = new ListaLong();
                try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
                    byte[] b = in.buf;
                    while (in.siguiente()) {
                        int p = in.pos;
                        if (b[p + Formato.OFF_TIPO] != Formato.TIPO_PROCESO) continue;
                        if (b[p + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                        boolean cumple = usuarioBytes != null
                                ? Bytes.cadenaIgual(b, p + Formato.OFF_P_USUARIO, usuarioBytes)
                                : b[p + Formato.OFF_P_ESTADO] == estado;
                        if (cumple) propios.agregar(Bytes.getLong(b, p + Formato.OFF_PID));
                    }
                }
                synchronized (pids) {
                    pids.agregarTodos(propios);
                }
                if (detalle) {
                    Consola.hilo("PURGA pasada 1  %s: %,d procesos a eliminar", Metadata.nombreDatos(num), propios.n);
                }
            });
        }
        PoolHilos.ejecutar("purga", hilos, pasada1);
        pids.ordenar();

        final long[] totales = new long[3]; // procesos, registros marcados, bytes marcados
        totales[0] = pids.n;
        List<PoolHilos.Tarea> pasada2 = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) {
            final int num = a.num;
            pasada2.add(() -> {
                Path ruta = Metadata.rutaDatos(dir, num);
                CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
                long marcados = 0, bytes = 0;
                try (LectorSecuencial in = new LectorSecuencial(ruta, "rw", cab.finDatos)) {
                    byte[] b = in.buf;
                    while (in.siguiente()) {
                        if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                        if (!pids.contiene(Bytes.getLong(b, in.pos + Formato.OFF_PID))) continue;
                        in.marcarActualEliminado();
                        marcados++;
                        bytes += in.len;
                    }
                }
                if (marcados > 0) {
                    try (RandomAccessFile raf = new RandomAccessFile(ruta.toFile(), "rw")) {
                        cab.eliminados += marcados;
                        cab.bytesEliminados += bytes;
                        cab.escribir(raf);
                    }
                }
                synchronized (totales) {
                    totales[1] += marcados;
                    totales[2] += bytes;
                }
                if (detalle) {
                    Consola.hilo("PURGA pasada 2  %s: %,d registros marcados (%s)", Metadata.nombreDatos(num),
                            marcados, Consola.mb(bytes));
                }
            });
        }
        PoolHilos.ejecutar("purga", hilos, pasada2);
        Metadata.actualizar(dir, cat.archivos.size(), "PURGAR (" + hilos + " hilos)");
        return totales;
    }
}
