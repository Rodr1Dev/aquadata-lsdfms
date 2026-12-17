package lsdfms;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Repositorio de metadata del LSDFMS (archivo binario metadata.cat).
 * Describe: el esquema de los registros, la lista de archivos F1..Fn con
 * sus estadisticas (incluido el relleno de las ranuras) y el indice. Todas
 * las operaciones consultan este catalogo para saber que archivos componen
 * el sistema. Se graba de forma atomica y se reconstruye desde las cabeceras
 * fisicas si falta o esta corrupto.
 */
final class Metadata {
    private Metadata() {}

    static final String ARCHIVO = "metadata.cat";

    /** Esquema: tipo de registro, campo, tipo de dato, descripcion. */
    static final String[][] ESQUEMA = {
        {"(ranura)", "relleno", "bytes", "Cada registro ocupa una ranura de W bytes (W = máximo del esquema)"},
        {"(común)", "longitud", "int32", "Longitud real del registro en bytes (delimita el registro en su ranura)"},
        {"(común)", "tipo", "byte", "1=MEDICION 2=ESTACION 3=ALERTA"},
        {"(común)", "marca", "byte", "0=activo 1=eliminado lógicamente (lo retira PACK)"},
        {"(común)", "id", "int64", "Clave única del registro (índice id)"},
        {"(común)", "estacion", "int64", "Código de la estación 101..112 (índice estacion)"},
        {"(común)", "timestamp", "int64", "Instante de la medición en ms UTC (índice fecha)"},
        {"(común)", "parametro", "int32", "0=ficha de estación, 1..11 parámetro medido (índice parametro)"},
        {"(común)", "cuenca", "int32", "1=Alta 2=Media 3=Baja (índice cuenca)"},
        {"MEDICION", "valor", "float64", "Valor medido en la unidad del parámetro"},
        {"MEDICION", "nivel", "byte", "0=ÓPTIMO 1=VIGILANCIA 2=ALERTA 3=EMERGENCIA"},
        {"MEDICION", "unidad", "cadena variable", "Unidad (2 bytes de longitud + UTF-8, máx. 12)"},
        {"MEDICION", "metodo", "cadena variable", "Sonda en línea o laboratorio (máx. 40)"},
        {"MEDICION", "observacion", "cadena variable", "Nota de campo o cadena de custodia (máx. 120)"},
        {"ESTACION", "altitud", "int32", "Metros sobre el nivel del mar"},
        {"ESTACION", "latitud", "int32", "Grados × 10⁶"},
        {"ESTACION", "longitud", "int32", "Grados × 10⁶"},
        {"ESTACION", "nombre", "cadena variable", "Nombre del punto de muestreo (máx. 40)"},
        {"ESTACION", "distrito", "cadena variable", "Distrito (máx. 32)"},
        {"ESTACION", "descripcion", "cadena variable", "Contexto del punto (máx. 120)"},
        {"ALERTA", "nivel", "byte", "2=ALERTA 3=EMERGENCIA"},
        {"ALERTA", "mensaje", "cadena variable", "Parámetro, valor y umbral superado (máx. 120)"},
        {"ALERTA", "accion", "cadena variable", "Acción operativa sugerida (máx. 80)"},
    };

    static final class InfoArchivo {
        int num;
        String nombre;
        long tamano, total, eliminados, bytesUtiles, bytesEliminados, idMin, idMax;
        int generacion, ancho;

        long activos() {
            return total - eliminados;
        }

        long relleno() {
            return total * ancho - bytesUtiles;
        }
    }

    static final class InfoIndice {
        String campo, archivo;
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

        /** Espacio ocupado por ranuras de registros eliminados logicamente (lo recupera PACK). */
        long bytesEliminados() {
            long s = 0;
            for (InfoArchivo a : archivos) s += a.eliminados * a.ancho;
            return s;
        }

        long relleno() {
            long s = 0;
            for (InfoArchivo a : archivos) s += a.relleno();
            return s;
        }

        long tamanoIndice() {
            return indices.isEmpty() ? 0 : Formato.TAM_CAB_INDICE + indices.size() * indices.get(0).tamano;
        }
    }

    static String nombreDatos(int num) {
        return String.format("F%03d.dat", num);
    }

    static Path rutaDatos(Path dir, int num) {
        return dir.resolve(nombreDatos(num));
    }

    static final String INDICE = "indice.idx";

    /** Unico archivo de indice: una columna por campo (ver Formato). */
    static Path rutaIndice(Path dir) {
        return dir.resolve(INDICE);
    }

    static final String BLOQUEO = ".lsdfms.lock";

    /**
     * Bloqueo exclusivo del repositorio entre procesos (FileLock del sistema operativo). Lo toman las operaciones
     * de escritura de la consola y el servidor web durante toda su vida; el candado de Operaciones solo coordina
     * hilos dentro de una JVM. Cerrar el canal libera el bloqueo, y el sistema lo libera si el proceso muere.
     */
    static FileChannel bloquear(Path dir) throws IOException {
        Files.createDirectories(dir);
        FileChannel canal = FileChannel.open(dir.resolve(BLOQUEO), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock bloqueo;
        try {
            bloqueo = canal.tryLock();
        } catch (OverlappingFileLockException e) {
            bloqueo = null;
        }
        if (bloqueo == null) {
            canal.close();
            throw new IOException("Otro proceso esta usando el repositorio " + dir
                    + " (el servidor web u otra operacion de consola). Espere a que termine o detenga el servidor.");
        }
        return canal;
    }

    static boolean existeIndice(Path dir) {
        return Files.exists(rutaIndice(dir));
    }

    static void borrarIndice(Path dir) throws IOException {
        Files.deleteIfExists(rutaIndice(dir));
    }

    /**
     * Rehace el catalogo leyendo las cabeceras de los archivos de datos y del
     * indice, y lo graba en metadata.cat de forma atomica.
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
            if (cab.numArchivo != n) {
                throw new IOException(nombreDatos(n) + ": la cabecera declara el archivo " + cab.numArchivo);
            }
            InfoArchivo a = new InfoArchivo();
            a.num = n;
            a.nombre = nombreDatos(n);
            a.tamano = Files.size(ruta);
            a.total = cab.totalRegistros;
            a.eliminados = cab.eliminados;
            a.bytesUtiles = cab.bytesUtiles;
            a.bytesEliminados = cab.bytesEliminados;
            a.generacion = cab.generacion;
            a.ancho = cab.ancho;
            a.idMin = cab.idMin;
            a.idMax = cab.idMax;
            c.archivos.add(a);
        }
        if (existeIndice(dir)) {
            try (RandomAccessFile raf = new RandomAccessFile(rutaIndice(dir).toFile(), "r")) {
                byte[] b = new byte[Formato.TAM_CAB_INDICE];
                raf.readFully(b);
                if (Bytes.getInt(b, 0) == Formato.MAGIC_INDICE) {
                    long entradas = Bytes.getLong(b, 16);
                    for (int campo = 0; campo < Formato.CAMPOS.length; campo++) {
                        InfoIndice i = new InfoIndice();
                        i.campo = Formato.CAMPOS[campo];
                        i.archivo = INDICE;
                        i.entradas = entradas;
                        i.tamano = entradas * Formato.TAM_ENTRADA;
                        i.generacion = Bytes.getLong(b, 24);
                        c.indices.add(i);
                    }
                }
            }
        }
        grabar(dir, c);
        return c;
    }

    /**
     * Recuperacion del catalogo: si metadata.cat falta o esta corrupto se
     * reconstruye a partir de las cabeceras fisicas F001.dat, F002.dat, ...
     */
    static Catalogo reconstruir(Path dir) throws IOException {
        int n = 0;
        while (Files.exists(rutaDatos(dir, n + 1))) n++;
        if (n == 0) throw new IOException("No hay archivos de datos en '" + dir + "' para reconstruir el catalogo");
        return actualizar(dir, n, "RECONSTRUIR CATALOGO");
    }

    private static final int FIN_CATALOGO = 0x454E4421; // "END!": detecta escrituras incompletas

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
            d.writeLong(a.bytesUtiles);
            d.writeLong(a.bytesEliminados);
            d.writeInt(a.generacion);
            d.writeInt(a.ancho);
            d.writeLong(a.idMin);
            d.writeLong(a.idMax);
        }
        d.writeInt(c.indices.size());
        for (InfoIndice i : c.indices) {
            d.writeUTF(i.campo);
            d.writeUTF(i.archivo);
            d.writeLong(i.entradas);
            d.writeLong(i.tamano);
            d.writeLong(i.generacion);
        }
        d.writeInt(FIN_CATALOGO);
        d.flush();
        // Escritura atomica: un corte a mitad deja intacto el catalogo anterior.
        Path tmp = dir.resolve(ARCHIVO + ".tmp");
        try (RandomAccessFile raf = new RandomAccessFile(tmp.toFile(), "rw")) {
            raf.setLength(0);
            raf.write(bytes.toByteArray());
            raf.getFD().sync();
        }
        mover(tmp, dir.resolve(ARCHIVO));
    }

    /** Reemplazo atomico cuando el sistema de archivos lo permite. */
    static void mover(Path origen, Path destino) throws IOException {
        try {
            Files.move(origen, destino, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(origen, destino, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static Catalogo leer(Path dir) throws IOException {
        Path ruta = dir.resolve(ARCHIVO);
        if (!Files.exists(ruta)) {
            throw new IOException("No existe el repositorio de metadata en '" + dir
                    + "'. Ejecute 'generar' (o 'recuperar' si ya hay archivos de datos).");
        }
        byte[] todo = Files.readAllBytes(ruta);
        try {
            DataInputStream d = new DataInputStream(new ByteArrayInputStream(todo));
            if (d.readInt() != Formato.MAGIC_META) throw new IOException("magic invalido");
            int version = d.readInt();
            if (version != Formato.VERSION) throw new IOException("version " + version + " no soportada");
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
                a.bytesUtiles = d.readLong();
                a.bytesEliminados = d.readLong();
                a.generacion = d.readInt();
                a.ancho = d.readInt();
                a.idMin = d.readLong();
                a.idMax = d.readLong();
                c.archivos.add(a);
            }
            int nInd = d.readInt();
            for (int i = 0; i < nInd; i++) {
                InfoIndice x = new InfoIndice();
                x.campo = d.readUTF();
                x.archivo = d.readUTF();
                x.entradas = d.readLong();
                x.tamano = d.readLong();
                x.generacion = d.readLong();
                c.indices.add(x);
            }
            if (d.readInt() != FIN_CATALOGO) throw new IOException("falta la marca de fin");
            return c;
        } catch (IOException e) {
            String motivo = e instanceof java.io.EOFException ? "archivo incompleto" : e.getMessage();
            throw new IOException("metadata.cat corrupto (" + motivo + "). Ejecute 'recuperar'.", e);
        }
    }

    /** Suma de las generaciones de todos los archivos: cambia cada vez que PACK mueve registros. */
    static long generacionActual(Path dir, Catalogo c) throws IOException {
        long g = 0;
        for (InfoArchivo a : c.archivos) g += CabeceraArchivo.leer(rutaDatos(dir, a.num)).generacion;
        return g;
    }

    /**
     * Acceso directo: lee el registro de la ranura ubicada en (archivo, offset).
     * Rechaza referencias que no caen en el inicio de una ranura ocupada.
     */
    static byte[] leerRegistro(Path dir, long ubicacion) throws IOException {
        int num = Formato.archivoDe(ubicacion);
        long off = Formato.offsetDe(ubicacion);
        Path ruta = rutaDatos(dir, num);
        if (!Files.exists(ruta)) {
            throw new IOException("La referencia apunta a un archivo inexistente: " + nombreDatos(num));
        }
        try (RandomAccessFile raf = new RandomAccessFile(ruta.toFile(), "r")) {
            CabeceraArchivo cab = CabeceraArchivo.leer(raf);
            if (off < Formato.TAM_CABECERA || off >= cab.finDatos || (off - Formato.TAM_CABECERA) % cab.ancho != 0) {
                throw new IOException("La referencia " + nombreDatos(num) + "@" + off
                        + " no corresponde al inicio de una ranura");
            }
            byte[] ranura = new byte[cab.ancho];
            raf.seek(off);
            raf.readFully(ranura);
            String error = Formato.validar(ranura, 0, cab.ancho);
            if (error != null) {
                throw new IOException(nombreDatos(num) + "@" + off + ": registro invalido (" + error + ")");
            }
            return Arrays.copyOf(ranura, Bytes.getInt(ranura, 0));
        }
    }

    /** Acceso directo por posicion: ranura numero 'pos' (desde 1) del archivo, como en Demo_RAF2. */
    static long ubicacionPorPosicion(Path dir, int num, long pos) throws IOException {
        CabeceraArchivo cab = CabeceraArchivo.leer(rutaDatos(dir, num));
        if (pos < 1 || pos > cab.totalRegistros) {
            throw new IOException("Posicion " + pos + " fuera de rango (1.." + cab.totalRegistros + ")");
        }
        return Formato.ubicacion(num, cab.offsetRanura(pos - 1));
    }

    static void imprimir(Path dir, boolean conEsquema) throws IOException {
        Catalogo c = leer(dir);
        DateTimeFormatter f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.ofHours(-5));
        Consola.log("=== REPOSITORIO DE METADATA (%s) ===", dir.resolve(ARCHIVO));
        Consola.log("Actualizado : %s   Ultima operacion: %s", f.format(Instant.ofEpochMilli(c.fecha)), c.operacion);
        if (conEsquema) {
            Consola.log("%nEsquema de registros:");
            Consola.log("  %-9s %-12s %-16s %s", "REGISTRO", "CAMPO", "TIPO", "DESCRIPCION");
            for (String[] e : c.esquema) Consola.log("  %-9s %-12s %-16s %s", e[0], e[1], e[2], e[3]);
        }
        Consola.log("%nArchivos de datos (acceso directo; ranuras de ancho fijo con registros de longitud variable):");
        Consola.log("  %-9s %11s %11s %10s %6s %11s %11s %4s %13s %13s", "ARCHIVO", "TAMANO", "REGISTROS",
                "ELIMINADOS", "RANURA", "RELLENO", "ELIMINADO", "GEN", "ID MIN", "ID MAX");
        for (InfoArchivo a : c.archivos) {
            Consola.log("  %-9s %11s %,11d %,10d %6d %11s %11s %4d %13d %13d", a.nombre, Consola.mb(a.tamano), a.total,
                    a.eliminados, a.ancho, Consola.mb(a.relleno()), Consola.mb(a.eliminados * a.ancho), a.generacion,
                    a.idMin, a.idMax);
        }
        Consola.log("  %-9s %11s %,11d %,10d %6s %11s %11s", "TOTAL", Consola.mb(c.tamanoDatos()), c.totalRegistros(),
                c.totalEliminados(), "", Consola.mb(c.relleno()), Consola.mb(c.bytesEliminados()));
        Consola.log("%nIndice (%s, una columna por campo):", INDICE);
        String problema = Indice.problema(dir);
        if (c.indices.isEmpty() || !existeIndice(dir)) {
            Consola.log("  (no existe: ejecute 'index')");
            return;
        }
        if (problema != null) Consola.log("  NO VIGENTE: %s", problema);
        for (InfoIndice i : c.indices) {
            Consola.log("  columna %-10s entradas=%,d tamano=%s generacion=%d", i.campo, i.entradas,
                    Consola.mb(i.tamano), i.generacion);
        }
    }
}
