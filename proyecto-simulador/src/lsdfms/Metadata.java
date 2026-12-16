package lsdfms;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Repositorio de metadata del LSDFMS (archivo binario metadata.cat, version 2).
 * Describe: el esquema de los registros AquaData, la lista de archivos F1..Fn con
 * sus estadisticas y los indices existentes. Todas las operaciones consultan este
 * catalogo para saber que archivos componen el sistema.
 *
 * La escritura es atomica (metadata.cat.tmp -> reemplazo) y el catalogo puede
 * reconstruirse desde las cabeceras fisicas si falta o esta corrupto.
 */
final class Metadata {
    private Metadata() {}

    static final String ARCHIVO = "metadata.cat";
    private static final Pattern ARCHIVO_DATOS = Pattern.compile("F(\\d{3,})\\.dat");

    /** Esquema: tipo de registro, campo, tipo de dato, descripcion. */
    static final String[][] ESQUEMA = {
        {"(comun)", "longitud", "int32", "Longitud total del registro en bytes (delimita el registro)"},
        {"(comun)", "tipo", "byte", "1=MEDICION 2=ESTACION 3=ALERTA"},
        {"(comun)", "marca", "byte", "0=activo 1=eliminado logicamente (lo retira PACK)"},
        {"(comun)", "id", "int64", "Clave unica del registro (indice primario)"},
        {"(comun)", "estacion", "int64", "Codigo de la estacion de muestreo (indice secundario)"},
        {"(comun)", "timestamp", "int64", "Instante del hecho en ms epoch UTC (indice fecha)"},
        {"(comun)", "parametro", "int32", "Codigo del parametro medido; 0=catalogo de estaciones"},
        {"(comun)", "cuenca", "int32", "1=Cuenca Alta 2=Cuenca Media 3=Cuenca Baja"},
        {"MEDICION", "valor", "float64", "Valor medido del parametro"},
        {"MEDICION", "nivel", "byte", "0=OPTIMO 1=VIGILANCIA 2=ALERTA 3=EMERGENCIA"},
        {"MEDICION", "unidad", "cadena variable", "Unidad de medida (2 bytes de longitud + UTF-8)"},
        {"MEDICION", "metodo", "cadena variable", "Metodo o tecnica de analisis"},
        {"MEDICION", "observacion", "cadena variable", "Detalle de la campana y visita"},
        {"ESTACION", "altitud", "int32", "Altitud referencial en msnm"},
        {"ESTACION", "latitud", "int32", "Latitud x 1,000,000 (grados)"},
        {"ESTACION", "longitud", "int32", "Longitud x 1,000,000 (grados)"},
        {"ESTACION", "nombre", "cadena variable", "Nombre del punto de muestreo"},
        {"ESTACION", "distrito", "cadena variable", "Distrito del punto de muestreo"},
        {"ESTACION", "descripcion", "cadena variable", "Descripcion del entorno del punto"},
        {"ALERTA", "nivel", "byte", "1=VIGILANCIA 2=ALERTA 3=EMERGENCIA"},
        {"ALERTA", "mensaje", "cadena variable", "Detalle de la alerta operativa"},
        {"ALERTA", "accion", "cadena variable", "Accion recomendada"},
    };

    static final class InfoArchivo {
        int num;
        String nombre;
        long tamano, total, eliminados, bytesEliminados, idMin, idMax;
        int generacion;

        long activos() {
            return Math.max(0, total - eliminados);
        }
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

        long totalActivos() {
            long s = 0;
            for (InfoArchivo a : archivos) s += a.activos();
            return s;
        }

        long tamanoDatos() {
            long s = 0;
            for (InfoArchivo a : archivos) s += a.tamano;
            return s;
        }

        long tamanoIndices() {
            long s = 0;
            for (InfoIndice i : indices) s += i.tamano;
            return s;
        }

        InfoIndice indice(String campo) {
            for (InfoIndice i : indices) if (i.campo.equals(campo)) return i;
            return null;
        }

        InfoArchivo archivo(int num) {
            for (InfoArchivo a : archivos) if (a.num == num) return a;
            return null;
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

    static void borrarTodosLosIndices(Path dir) throws IOException {
        for (int c = 0; c < Formato.CAMPOS.length; c++) borrarIndices(dir, c);
    }

    /** Numeros de archivos Fnnn.dat presentes fisicamente, ordenados. */
    static List<Integer> descubrirArchivos(Path dir) throws IOException {
        List<Integer> nums = new ArrayList<>();
        if (!Files.isDirectory(dir)) return nums;
        try (var lista = Files.list(dir)) {
            for (Path p : (Iterable<Path>) lista::iterator) {
                Matcher m = ARCHIVO_DATOS.matcher(p.getFileName().toString());
                if (m.matches()) nums.add(Integer.parseInt(m.group(1)));
            }
        }
        Collections.sort(nums);
        return nums;
    }

    /**
     * Reconstruye el catalogo leyendo las cabeceras de los archivos de datos
     * y de los indices, y lo graba en metadata.cat.
     * numArchivos <= 0 significa "los archivos Fnnn.dat presentes en el directorio".
     */
    static synchronized Catalogo actualizar(Path dir, int numArchivos, String operacion) throws IOException {
        List<Integer> nums;
        if (numArchivos <= 0) {
            nums = descubrirArchivos(dir);
        } else {
            nums = new ArrayList<>();
            for (int n = 1; n <= numArchivos; n++) nums.add(n);
        }
        Catalogo c = new Catalogo();
        c.fecha = System.currentTimeMillis();
        c.operacion = operacion;
        for (String[] f : ESQUEMA) c.esquema.add(f);
        for (int n : nums) {
            Path ruta = rutaDatos(dir, n);
            if (!Files.exists(ruta)) continue;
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
                Path rp = rutaIndice(dir, campo, p);
                try (RandomAccessFile raf = new RandomAccessFile(rp.toFile(), "r")) {
                    if (raf.length() < Formato.TAM_CAB_INDICE) {
                        throw new IOException("Particion de indice truncada: " + rp.getFileName());
                    }
                    byte[] b = new byte[Formato.TAM_CAB_INDICE];
                    raf.readFully(b);
                    if (Bytes.getInt(b, 0) != Formato.MAGIC_INDICE) {
                        throw new IOException("Particion de indice invalida: " + rp.getFileName());
                    }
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

        Files.createDirectories(dir);
        Path destino = dir.resolve(ARCHIVO);
        Path tmp = dir.resolve(ARCHIVO + ".tmp");
        try (RandomAccessFile raf = new RandomAccessFile(tmp.toFile(), "rw")) {
            raf.setLength(0);
            raf.write(bytes.toByteArray());
            raf.getFD().sync();
        }
        moverAtomico(tmp, destino);
    }

    private static void moverAtomico(Path origen, Path destino) throws IOException {
        try {
            Files.move(origen, destino, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(origen, destino, StandardCopyOption.REPLACE_EXISTING);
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
            if (raf.length() > (16 << 20)) throw new IOException("metadata.cat demasiado grande o corrupto");
            todo = new byte[(int) raf.length()];
            raf.readFully(todo);
        }
        try {
            DataInputStream d = new DataInputStream(new ByteArrayInputStream(todo));
            if (d.readInt() != Formato.MAGIC_META) throw new IOException("metadata.cat invalido (magic)");
            int version = d.readInt();
            if (version != Formato.VERSION) throw new IOException("metadata.cat con version no soportada: " + version);
            Catalogo c = new Catalogo();
            c.fecha = d.readLong();
            c.operacion = d.readUTF();
            int nEsq = d.readInt();
            if (nEsq < 0 || nEsq > 1000) throw new IOException("metadata.cat corrupto (esquema)");
            for (int i = 0; i < nEsq; i++) {
                c.esquema.add(new String[] {d.readUTF(), d.readUTF(), d.readUTF(), d.readUTF()});
            }
            int nArch = d.readInt();
            if (nArch < 0 || nArch > 100000) throw new IOException("metadata.cat corrupto (archivos)");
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
            if (nInd < 0 || nInd > 1000) throw new IOException("metadata.cat corrupto (indices)");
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
        } catch (java.io.EOFException | java.io.UTFDataFormatException e) {
            throw new IOException("metadata.cat truncado o corrupto: " + e.getMessage(), e);
        }
    }

    /**
     * Lee el catalogo; si falta o esta corrupto pero existen archivos de datos,
     * lo reconstruye desde las cabeceras fisicas.
     */
    static Catalogo leerORecuperar(Path dir) throws IOException {
        try {
            return leer(dir);
        } catch (IOException e) {
            List<Integer> nums = descubrirArchivos(dir);
            if (nums.isEmpty()) throw e;
            Consola.log("Aviso: %s; se reconstruye el catalogo desde los archivos fisicos.", e.getMessage());
            return actualizar(dir, 0, "RECONSTRUCCION DE CATALOGO");
        }
    }

    /** Suma de las generaciones de todos los archivos: cambia cada vez que PACK mueve registros. */
    static long generacionActual(Path dir, Catalogo c) throws IOException {
        long g = 0;
        for (InfoArchivo a : c.archivos) g += CabeceraArchivo.leer(rutaDatos(dir, a.num)).generacion;
        return g;
    }

    /** Acceso directo: lee el registro ubicado en (archivo, offset). */
    static byte[] leerRegistro(Path dir, long ubicacion) throws IOException {
        int num = Formato.archivoDe(ubicacion);
        long off = Formato.offsetDe(ubicacion);
        if (num <= 0) throw new IOException("Referencia invalida: numero de archivo " + num);
        Path ruta = rutaDatos(dir, num);
        if (!Files.exists(ruta)) throw new IOException("No existe el archivo de datos " + ruta.getFileName());
        try (RandomAccessFile raf = new RandomAccessFile(ruta.toFile(), "r")) {
            if (off < Formato.TAM_CABECERA || off + 4 > raf.length()) {
                throw new IOException("La referencia apunta fuera del archivo " + ruta.getFileName() + " (offset " + off + ")");
            }
            raf.seek(off);
            int len = raf.readInt();
            if (len < Formato.OFF_CARGA || len > Formato.MAX_REGISTRO || off + len > raf.length()) {
                throw new IOException("La referencia no apunta al inicio de un registro valido");
            }
            byte[] b = new byte[len];
            Bytes.putInt(b, 0, len);
            raf.readFully(b, 4, len - 4);
            return b;
        }
    }

    static void imprimir(Path dir, boolean conEsquema) throws IOException {
        Catalogo c = leerORecuperar(dir);
        DateTimeFormatter f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.ofHours(-5));
        Consola.log("=== REPOSITORIO DE METADATA (%s) ===", dir.resolve(ARCHIVO));
        Consola.log("Actualizado : %s   Ultima operacion: %s", f.format(Instant.ofEpochMilli(c.fecha)), c.operacion);
        if (conEsquema) {
            Consola.log("%nEsquema de registros (AquaData v2):");
            Consola.log("  %-10s %-16s %-16s %s", "REGISTRO", "CAMPO", "TIPO", "DESCRIPCION");
            for (String[] e : c.esquema) Consola.log("  %-10s %-16s %-16s %s", e[0], e[1], e[2], e[3]);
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
            Consola.log("  %-20s campo=%-10s particiones=%d entradas=%,d tamano=%s generacion=%d", i.archivo,
                    i.campo, i.particiones, i.entradas, Consola.mb(i.tamano), i.generacion);
        }
    }
}
