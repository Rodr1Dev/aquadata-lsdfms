package lsdfms;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Repositorio de metadata del LSDFMS (archivo binario metadata.cat).
 * Describe: el esquema de los registros, la lista de archivos F1..Fn con
 * sus estadisticas y los indices existentes. Todas las operaciones
 * consultan este catalogo para saber que archivos componen el sistema.
 */
final class Metadata {
    private Metadata() {}

    static final String ARCHIVO = "metadata.cat";

    /** Esquema: tipo de registro, campo, tipo de dato, descripcion. */
    static final String[][] ESQUEMA = {
        {"(comun)", "longitud", "int32", "Longitud total del registro en bytes (delimita el registro)"},
        {"(comun)", "tipo", "byte", "1=PROCESO 2=TURNO 3=EVENTO"},
        {"(comun)", "marca", "byte", "0=activo 1=eliminado logicamente (lo retira PACK)"},
        {"(comun)", "id", "int64", "Clave unica del registro (indice primario)"},
        {"(comun)", "pid", "int64", "Proceso al que pertenece (indice secundario)"},
        {"(comun)", "timestamp", "int64", "Instante del hecho en ms"},
        {"PROCESO", "memoriaKb", "int32", "Memoria asignada al proceso"},
        {"PROCESO", "prioridad", "byte", "Prioridad 1..3"},
        {"PROCESO", "cuotaMs", "int32", "Cuota de CPU por turno"},
        {"PROCESO", "tiempoTotalMs", "int32", "Tiempo de CPU solicitado"},
        {"PROCESO", "cpuMs", "int32", "Tiempo de CPU realmente consumido"},
        {"PROCESO", "turnos", "int32", "Cantidad de turnos recibidos"},
        {"PROCESO", "estadoFinal", "byte", "3=CANCEL 4=FINISH"},
        {"PROCESO", "usuario", "cadena variable", "Cuenta del usuario (2 bytes de longitud + UTF-8)"},
        {"PROCESO", "nombre", "cadena variable", "Programa ejecutado"},
        {"PROCESO", "comando", "cadena variable", "Linea de comando completa"},
        {"TURNO", "numTurno", "int32", "Numero de turno del proceso"},
        {"TURNO", "duracionMs", "int32", "CPU usada en el turno"},
        {"TURNO", "restanteMs", "int32", "CPU que le falta al proceso"},
        {"TURNO", "estadoPosterior", "byte", "Estado tras el turno (READY/WAIT/CANCEL/FINISH)"},
        {"EVENTO", "tipoEvento", "byte", "1=ADMITIDO 2=WAIT 3=REACTIVADO 4=CANCEL 5=FINISH"},
        {"EVENTO", "mensaje", "cadena variable", "Detalle del evento"},
    };

    static final class InfoArchivo {
        int num;
        String nombre;
        long tamano, total, eliminados, bytesEliminados, idMin, idMax;
        int generacion;
    }

    static final class InfoIndice {
        String campo, archivo;
        int particiones;
        long entradas, tamano, generacion;
    }

    static final class Catalogo {
        long fecha;
        String operacion;
        List<String[]> esquema = new ArrayList<>();
        List<InfoArchivo> archivos = new ArrayList<>();
        List<InfoIndice> indices = new ArrayList<>();

        long totalRegistros() {
            long s = 0;
            for (InfoArchivo a : archivos) s += a.total;
            return s;
        }

        long totalEliminados() {
            long s = 0;
            for (InfoArchivo a : archivos) s += a.eliminados;
            return s;
        }

        long tamanoDatos() {
            long s = 0;
            for (InfoArchivo a : archivos) s += a.tamano;
            return s;
        }
    }

    static String nombreDatos(int num) {
        return String.format("F%03d.dat", num);
    }

    static Path rutaDatos(Path dir, int num) {
        return dir.resolve(nombreDatos(num));
    }

    /** Archivo de la particion 'part' (0, 1, 2...) del indice de un campo. */
    static Path rutaIndice(Path dir, int campo, int part) {
        return dir.resolve(String.format("indice_%s_p%02d.idx", Formato.CAMPOS[campo], part + 1));
    }

    /** Cantidad de particiones que existen en disco para el indice de un campo. */
    static int particionesIndice(Path dir, int campo) {
        int p = 0;
        while (Files.exists(rutaIndice(dir, campo, p))) p++;
        return p;
    }

    static void borrarIndices(Path dir, int campo) throws IOException {
        for (int p = particionesIndice(dir, campo) - 1; p >= 0; p--) Files.delete(rutaIndice(dir, campo, p));
    }

    /**
     * Reconstruye el catalogo leyendo las cabeceras de los archivos de datos
     * y de los indices, y lo graba en metadata.cat.
     * numArchivos <= 0 significa "los mismos que ya figuran en el catalogo".
     */
    static synchronized Catalogo actualizar(Path dir, int numArchivos, String operacion) throws IOException {
        if (numArchivos <= 0) numArchivos = leer(dir).archivos.size();
        Catalogo c = new Catalogo();
        c.fecha = System.currentTimeMillis();
        c.operacion = operacion;
        for (String[] f : ESQUEMA) c.esquema.add(f);
        for (int n = 1; n <= numArchivos; n++) {
            Path ruta = rutaDatos(dir, n);
            CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
            InfoArchivo a = new InfoArchivo();
            a.num = n;
            a.nombre = nombreDatos(n);
            a.tamano = Files.size(ruta);
            a.total = cab.totalRegistros;
            a.eliminados = cab.eliminados;
            a.bytesEliminados = cab.bytesEliminados;
            a.generacion = cab.generacion;
            a.idMin = cab.idMin;
            a.idMax = cab.idMax;
            c.archivos.add(a);
        }
        for (int campo = 0; campo < Formato.CAMPOS.length; campo++) {
            int partes = particionesIndice(dir, campo);
            if (partes == 0) continue;
            InfoIndice i = new InfoIndice();
            i.campo = Formato.CAMPOS[campo];
            i.archivo = "indice_" + i.campo + "_pNN.idx";
            i.particiones = partes;
            for (int p = 0; p < partes; p++) {
                try (RandomAccessFile raf = new RandomAccessFile(rutaIndice(dir, campo, p).toFile(), "r")) {
                    byte[] b = new byte[Formato.TAM_CAB_INDICE];
                    raf.readFully(b);
                    i.entradas += Bytes.getLong(b, 16);
                    i.generacion = Bytes.getLong(b, 24);
                    i.tamano += raf.length();
                }
            }
            c.indices.add(i);
        }
        grabar(dir, c);
        return c;
    }

    private static void grabar(Path dir, Catalogo c) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(bytes);
        d.writeInt(Formato.MAGIC_META);
        d.writeInt(Formato.VERSION);
        d.writeLong(c.fecha);
        d.writeUTF(c.operacion);
        d.writeInt(c.esquema.size());
        for (String[] f : c.esquema) {
            for (String s : f) d.writeUTF(s);
        }
        d.writeInt(c.archivos.size());
        for (InfoArchivo a : c.archivos) {
            d.writeInt(a.num);
            d.writeUTF(a.nombre);
            d.writeLong(a.tamano);
            d.writeLong(a.total);
            d.writeLong(a.eliminados);
            d.writeLong(a.bytesEliminados);
            d.writeInt(a.generacion);
            d.writeLong(a.idMin);
            d.writeLong(a.idMax);
        }
        d.writeInt(c.indices.size());
        for (InfoIndice i : c.indices) {
            d.writeUTF(i.campo);
            d.writeUTF(i.archivo);
            d.writeInt(i.particiones);
            d.writeLong(i.entradas);
            d.writeLong(i.tamano);
            d.writeLong(i.generacion);
        }
        d.flush();
        try (RandomAccessFile raf = new RandomAccessFile(dir.resolve(ARCHIVO).toFile(), "rw")) {
            raf.setLength(0);
            raf.write(bytes.toByteArray());
        }
    }

    static Catalogo leer(Path dir) throws IOException {
        Path ruta = dir.resolve(ARCHIVO);
        if (!Files.exists(ruta)) {
            throw new IOException("No existe el repositorio de metadata en '" + dir
                    + "'. Ejecute primero el comando 'generar'.");
        }
        byte[] todo;
        try (RandomAccessFile raf = new RandomAccessFile(ruta.toFile(), "r")) {
            todo = new byte[(int) raf.length()];
            raf.readFully(todo);
        }
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(todo));
        if (d.readInt() != Formato.MAGIC_META) throw new IOException("metadata.cat invalido");
        d.readInt();
        Catalogo c = new Catalogo();
        c.fecha = d.readLong();
        c.operacion = d.readUTF();
        int nEsq = d.readInt();
        for (int i = 0; i < nEsq; i++) {
            c.esquema.add(new String[] {d.readUTF(), d.readUTF(), d.readUTF(), d.readUTF()});
        }
        int nArch = d.readInt();
        for (int i = 0; i < nArch; i++) {
            InfoArchivo a = new InfoArchivo();
            a.num = d.readInt();
            a.nombre = d.readUTF();
            a.tamano = d.readLong();
            a.total = d.readLong();
            a.eliminados = d.readLong();
            a.bytesEliminados = d.readLong();
            a.generacion = d.readInt();
            a.idMin = d.readLong();
            a.idMax = d.readLong();
            c.archivos.add(a);
        }
        int nInd = d.readInt();
        for (int i = 0; i < nInd; i++) {
            InfoIndice x = new InfoIndice();
            x.campo = d.readUTF();
            x.archivo = d.readUTF();
            x.particiones = d.readInt();
            x.entradas = d.readLong();
            x.tamano = d.readLong();
            x.generacion = d.readLong();
            c.indices.add(x);
        }
        return c;
    }

    /** Suma de las generaciones de todos los archivos: cambia cada vez que PACK mueve registros. */
    static long generacionActual(Path dir, Catalogo c) throws IOException {
        long g = 0;
        for (InfoArchivo a : c.archivos) g += CabeceraArchivo.leer(rutaDatos(dir, a.num)).generacion;
        return g;
    }

    /** Acceso directo: lee el registro ubicado en (archivo, offset). */
    static byte[] leerRegistro(Path dir, long ubicacion) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(rutaDatos(dir, Formato.archivoDe(ubicacion)).toFile(), "r")) {
            raf.seek(Formato.offsetDe(ubicacion));
            int len = raf.readInt();
            if (len < Formato.OFF_CARGA || len > Formato.MAX_REGISTRO) {
                throw new IOException("La referencia no apunta al inicio de un registro");
            }
            byte[] b = new byte[len];
            Bytes.putInt(b, 0, len);
            raf.readFully(b, 4, len - 4);
            return b;
        }
    }

    static void imprimir(Path dir, boolean conEsquema) throws IOException {
        Catalogo c = leer(dir);
        DateTimeFormatter f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.ofHours(-5));
        Consola.log("=== REPOSITORIO DE METADATA (%s) ===", dir.resolve(ARCHIVO));
        Consola.log("Actualizado : %s   Ultima operacion: %s", f.format(Instant.ofEpochMilli(c.fecha)), c.operacion);
        if (conEsquema) {
            Consola.log("%nEsquema de registros:");
            Consola.log("  %-8s %-16s %-16s %s", "REGISTRO", "CAMPO", "TIPO", "DESCRIPCION");
            for (String[] e : c.esquema) Consola.log("  %-8s %-16s %-16s %s", e[0], e[1], e[2], e[3]);
        }
        Consola.log("%nArchivos de datos (acceso directo, registros de longitud variable):");
        Consola.log("  %-9s %12s %12s %11s %12s %4s %14s %14s", "ARCHIVO", "TAMANO", "REGISTROS",
                "ELIMINADOS", "BYTES ELIM.", "GEN", "ID MIN", "ID MAX");
        for (InfoArchivo a : c.archivos) {
            Consola.log("  %-9s %12s %,12d %,11d %12s %4d %14d %14d", a.nombre, Consola.mb(a.tamano), a.total,
                    a.eliminados, Consola.mb(a.bytesEliminados), a.generacion, a.idMin, a.idMax);
        }
        Consola.log("  %-9s %12s %,12d %,11d", "TOTAL", Consola.mb(c.tamanoDatos()), c.totalRegistros(),
                c.totalEliminados());
        Consola.log("%nIndices:");
        if (c.indices.isEmpty()) Consola.log("  (ninguno: ejecute 'index')");
        for (InfoIndice i : c.indices) {
            Consola.log("  %-20s campo=%-4s particiones=%d entradas=%,d tamano=%s generacion=%d", i.archivo,
                    i.campo, i.particiones, i.entradas, Consola.mb(i.tamano), i.generacion);
        }
    }
}
