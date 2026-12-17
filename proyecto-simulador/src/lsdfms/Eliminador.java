package lsdfms;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Eliminacion LOGICA: solo cambia el byte "marca" del registro (0 -> 1).
 * El registro sigue ocupando su ranura hasta que se ejecute PACK().
 *
 *  - eliminarPorId: usa el indice y acceso directo.
 *  - purgar: eliminacion masiva en paralelo (un hilo por archivo) segun una
 *    regla de negocio del monitoreo. Nunca elimina las fichas ESTACION: son
 *    el catalogo de puntos de muestreo de cada lote.
 *
 * Contrato con el indice: el indice solo contiene registros activos. Por eso
 * ambas operaciones terminan reindexando; las posiciones no cambian (eso lo
 * hace PACK), solo desaparecen las entradas de los registros marcados. Si el
 * proceso se corta antes de reindexar, Indice.abrir detecta que las entradas
 * ya no coinciden con los activos y exige 'index'.
 */
final class Eliminador {
    private Eliminador() {}

    static final String[] CRITERIOS = {"parametro", "estacion", "nivel", "antes"};

    /** Marca los registros de las ubicaciones dadas. Devuelve cuantos se marcaron. */
    private static int marcar(Path dir, ListaLong ubicaciones) throws IOException {
        int marcados = 0;
        for (int i = 0; i < ubicaciones.n; i++) {
            long u = ubicaciones.datos[i];
            byte[] reg = Metadata.leerRegistro(dir, u); // valida la referencia antes de escribir
            if (reg[Formato.OFF_MARCA] == Formato.ELIMINADO) continue;
            Path ruta = Metadata.rutaDatos(dir, Formato.archivoDe(u));
            try (RandomAccessFile raf = new RandomAccessFile(ruta.toFile(), "rw")) {
                raf.seek(Formato.offsetDe(u) + Formato.OFF_MARCA);
                raf.write(Formato.ELIMINADO);
                raf.getFD().sync(); // la marca antes que la cabecera (ver Recuperador.reconciliar)
                CabeceraArchivo cab = CabeceraArchivo.leer(raf);
                cab.eliminados++;
                cab.bytesEliminados += reg.length;
                cab.escribir(raf);
                raf.getFD().sync();
                marcados++;
            }
        }
        if (marcados > 0) Metadata.actualizar(dir, 0, "ELIMINAR");
        return marcados;
    }

    /** Marca el registro con ese id y reindexa. Devuelve {marcados, ms de reindexacion}. */
    static long[] eliminarPorId(Path dir, long id, int hilos, boolean detalle) throws Exception {
        ListaLong u = new ListaLong();
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
            long ubic = idx.buscar(id);
            if (ubic >= 0) u.agregar(ubic);
        }
        int marcados = marcar(dir, u);
        long ms = marcados > 0 ? Indexador.construir(dir, hilos, detalle).msTotal : 0;
        return new long[] {marcados, ms};
    }

    static int criterio(String nombre) {
        for (int i = 0; i < CRITERIOS.length; i++) {
            if (CRITERIOS[i].equalsIgnoreCase(nombre)) return i;
        }
        throw new IllegalArgumentException("Criterio de purga desconocido: " + nombre
                + " (use parametro, estacion, nivel o antes)");
    }

    private static boolean cumple(byte[] b, int p, int criterio, long valor) {
        byte tipo = b[p + Formato.OFF_TIPO];
        if (tipo == Formato.TIPO_ESTACION) return false;
        switch (criterio) {
            case 0: return Bytes.getInt(b, p + Formato.OFF_PARAMETRO) == valor;
            case 1: return Bytes.getLong(b, p + Formato.OFF_ESTACION) == valor;
            case 2: return b[p + (tipo == Formato.TIPO_MEDICION ? Formato.OFF_M_NIVEL : Formato.OFF_A_NIVEL)] == valor;
            default: return Bytes.getLong(b, p + Formato.OFF_TS) < valor;
        }
    }

    /**
     * Purga paralela: cada hilo recorre un archivo, marca los registros que
     * cumplen el criterio (la marca se regraba en su posicion) y actualiza la
     * cabecera de ese archivo. Ningun archivo es tocado por dos hilos.
     * Al final reindexa. Devuelve {registros marcados, bytes utiles marcados,
     * bytes de ranura marcados, ms de reindexacion}.
     */
    static long[] purgar(Path dir, int hilos, int criterio, long valor, boolean detalle) throws Exception {
        Metadata.Catalogo cat = Metadata.leer(dir);
        final long[] totales = new long[4];
        List<PoolHilos.Tarea> tareas = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) {
            final int num = a.num;
            tareas.add(() -> {
                Path ruta = Metadata.rutaDatos(dir, num);
                CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
                long marcados = 0, bytes = 0;
                try (LectorSecuencial in = new LectorSecuencial(ruta, "rw", cab)) {
                    byte[] b = in.buf;
                    while (in.siguiente()) {
                        if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                        if (!cumple(b, in.pos, criterio, valor)) continue;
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
                        raf.getFD().sync();
                    }
                }
                synchronized (totales) {
                    totales[0] += marcados;
                    totales[1] += bytes;
                    totales[2] += marcados * cab.ancho;
                }
                if (detalle) {
                    Consola.hilo("PURGA %s: %,d registros marcados (%s de ranuras)", Metadata.nombreDatos(num),
                            marcados, Consola.mb(marcados * cab.ancho));
                }
            });
        }
        PoolHilos.ejecutar("purga", hilos, tareas);
        Metadata.actualizar(dir, cat.archivos.size(), "PURGAR " + CRITERIOS[criterio] + " (" + hilos + " hilos)");
        if (totales[0] > 0) totales[3] = Indexador.construir(dir, hilos, detalle).msTotal;
        return totales;
    }
}
