package lsdfms;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Eliminacion LOGICA en AquaData: solo cambia el byte "marca" del registro (0 -> 1).
 * El registro sigue ocupando espacio hasta que se ejecute PACK().
 *
 *  - eliminarPorId / eliminarPorEstacion: usan el indice y acceso directo.
 *  - purgar: eliminacion masiva en paralelo segun un criterio de dominio
 *    (parametro, estacion, nivel de alerta o fecha anterior a retencion).
 */
final class Eliminador {
    private Eliminador() {}

    static final class Criterio {
        enum Tipo { PARAMETRO, ESTACION, NIVEL, ANTES }

        final Tipo tipo;
        final long valor;
        final String etiqueta;

        private Criterio(Tipo tipo, long valor, String etiqueta) {
            this.tipo = tipo;
            this.valor = valor;
            this.etiqueta = etiqueta;
        }

        static Criterio crear(String tipo, String valorTexto) {
            if (tipo == null || valorTexto == null) throw new IllegalArgumentException("Criterio incompleto");
            String t = tipo.trim().toLowerCase();
            try {
                switch (t) {
                    case "parametro": {
                        int p = Integer.parseInt(valorTexto.trim());
                        if (p < 1 || p > 11) throw new IllegalArgumentException("Parametro fuera de rango (1..11)");
                        return new Criterio(Tipo.PARAMETRO, p, "parametro=" + p + " (" + Dominio.nombreParametro(p) + ")");
                    }
                    case "estacion": {
                        long e = Long.parseLong(valorTexto.trim());
                        return new Criterio(Tipo.ESTACION, e, "estacion=" + e + " (" + Dominio.nombreEstacion((int) e) + ")");
                    }
                    case "nivel": {
                        int n = Integer.parseInt(valorTexto.trim());
                        if (n < 0 || n > 3) throw new IllegalArgumentException("Nivel fuera de rango (0..3)");
                        return new Criterio(Tipo.NIVEL, n, "nivel=" + n + " (" + Dominio.nombreNivel(n) + ")");
                    }
                    case "antes": {
                        long ms = Fechas.parseInstante(valorTexto);
                        return new Criterio(Tipo.ANTES, ms, "anteriores a " + Fechas.formatear(ms));
                    }
                    default:
                        throw new IllegalArgumentException("Criterio desconocido: " + tipo
                                + " (use parametro, estacion, nivel o antes)");
                }
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Valor invalido para criterio " + t + ": " + valorTexto);
            }
        }

        boolean coincide(byte[] b, int p) {
            switch (tipo) {
                case PARAMETRO:
                    return Bytes.getInt(b, p + Formato.OFF_PARAMETRO) == valor;
                case ESTACION:
                    return Bytes.getLong(b, p + Formato.OFF_ESTACION) == valor;
                case NIVEL: {
                    byte t = b[p + Formato.OFF_TIPO];
                    return (t == Formato.TIPO_MEDICION || t == Formato.TIPO_ALERTA)
                            && Registro.nivelDe(b, p) == valor;
                }
                case ANTES:
                    return Bytes.getLong(b, p + Formato.OFF_TS) < valor;
                default:
                    return false;
            }
        }

        String descripcion() {
            return etiqueta;
        }
    }

    static final class Resultado {
        long marcados;
        long bytes;
        int archivosAfectados;
        String criterio;
    }

    /** Marca los registros de las ubicaciones dadas. Devuelve cuantos se marcaron. */
    private static int marcar(Path dir, ListaLong ubicaciones) throws IOException {
        if (ubicaciones.n == 0) return 0;
        ubicaciones.ordenar(); // ordena por archivo (bits altos) y luego por offset
        int marcados = 0;
        int i = 0;
        while (i < ubicaciones.n) {
            int num = Formato.archivoDe(ubicaciones.datos[i]);
            Path ruta = Metadata.rutaDatos(dir, num);
            long marcadosArchivo = 0, bytesArchivo = 0;
            try (RandomAccessFile raf = new RandomAccessFile(ruta.toFile(), "rw")) {
                while (i < ubicaciones.n && Formato.archivoDe(ubicaciones.datos[i]) == num) {
                    long u = ubicaciones.datos[i++];
                    long off = Formato.offsetDe(u);
                    if (off < Formato.TAM_CABECERA || off + Formato.OFF_CARGA > raf.length()) {
                        throw new IOException("Referencia fuera de rango en " + Metadata.nombreDatos(num) + " offset " + off);
                    }
                    raf.seek(off);
                    int len = raf.readInt();
                    if (len < Formato.OFF_CARGA || len > Formato.MAX_REGISTRO || off + len > raf.length()) {
                        throw new IOException("La referencia no apunta a un registro valido en " + Metadata.nombreDatos(num)
                                + " offset " + off);
                    }
                    raf.seek(off + Formato.OFF_MARCA);
                    if (raf.read() == Formato.ELIMINADO) continue;
                    raf.seek(off + Formato.OFF_MARCA);
                    raf.write(Formato.ELIMINADO);
                    marcados++;
                    marcadosArchivo++;
                    bytesArchivo += len;
                }
                if (marcadosArchivo > 0) {
                    CabeceraArchivo cab = CabeceraArchivo.leer(raf);
                    cab.eliminados += marcadosArchivo;
                    cab.bytesEliminados += bytesArchivo;
                    cab.escribir(raf);
                }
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

    static int eliminarPorEstacion(Path dir, long estacion) throws IOException {
        ListaLong u;
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ESTACION)) {
            u = idx.buscarTodos(estacion);
        }
        return marcar(dir, u);
    }

    /**
     * Purga paralela por criterio de dominio. Una tarea por archivo:
     * recorre secuencialmente el archivo con LectorSecuencial en modo rw y marca
     * en el buffer los registros activos que cumplen el criterio (se regraban en
     * su misma posicion); al final actualiza la cabecera local.
     */
    static Resultado purgar(Path dir, int hilos, Criterio criterio, boolean detalle) throws Exception {
        Metadata.Catalogo cat = Metadata.leer(dir);
        final Resultado res = new Resultado();
        res.criterio = criterio.descripcion();
        long t0 = System.nanoTime();
        List<PoolHilos.Tarea> tareas = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) {
            final int num = a.num;
            tareas.add(() -> {
                Path ruta = Metadata.rutaDatos(dir, num);
                CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
                long marcados = 0, bytes = 0;
                try (LectorSecuencial in = new LectorSecuencial(ruta, "rw", cab.finDatos)) {
                    byte[] b = in.buf;
                    while (in.siguiente()) {
                        if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                        Formato.validarComun(b, in.pos, in.len);
                        if (!criterio.coincide(b, in.pos)) continue;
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
                synchronized (res) {
                    res.marcados += marcados;
                    res.bytes += bytes;
                    if (marcados > 0) res.archivosAfectados++;
                }
                if (detalle) {
                    Consola.hilo("PURGA %s: %,d registros marcados (%s)", Metadata.nombreDatos(num),
                            marcados, Consola.mb(bytes));
                }
            });
        }
        PoolHilos.ejecutar("purga", hilos, tareas);
        Metadata.actualizar(dir, cat.archivos.size(), "PURGAR (" + hilos + " hilos)");
        Consola.log("PURGAR terminado: %,d registros marcados logicamente en %d archivo(s) (%s) en %,d ms [%s]",
                res.marcados, res.archivosAfectados, Consola.mb(res.bytes), (System.nanoTime() - t0) / 1_000_000,
                criterio.descripcion());
        return res;
    }
}
