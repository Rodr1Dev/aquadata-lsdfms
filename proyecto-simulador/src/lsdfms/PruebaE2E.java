package lsdfms;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Prueba E2E (extremo a extremo) de AquaData LSDFMS con un escenario medio-duro
 * sobre archivos binarios reales:
 *
 *   1. generar varios lotes con registros de 3 tipos y longitudes distintas;
 *   2. acceso directo por posicion y rechazo de entradas invalidas (offset
 *      desalineado, posicion fuera de rango, archivo truncado);
 *   3. INDEX() serial y paralelo: el indice debe ser identico (SHA-256) y sus
 *      conteos deben coincidir con un recorrido secuencial independiente;
 *   4. catalogo: se borra y luego se corrompe metadata.cat y se reconstruye;
 *   5. purga logica por estacion y por parametro, baja de un id, purga
 *      cortada entre marcas y cabecera, e indice borrado: el indice se
 *      reconstruye sin los eliminados y VERIFICAR pasa antes de PACK;
 *   6. PACK cortado en seco en otra JVM (antes y despues del punto de
 *      confirmacion) y recuperacion; ningun registro activo se pierde
 *      (huella SHA-256 del contenido activo antes = despues);
 *   7. reindexacion, verificacion y consultas por los 5 campos;
 *   8. servidor de consultas concurrentes con respuestas verificadas en disco;
 *   9. robustez: bloqueo del repositorio entre procesos, parametros invalidos,
 *      registro corrupto y carpeta de benchmark peligrosa.
 *
 * Escribe el artefacto repetible resultados/e2e_aquadata.txt; el codigo de
 * salida es 0 solo si todas las comprobaciones pasan.
 */
final class PruebaE2E {
    private PruebaE2E() {}

    private static StringBuilder out;
    private static int fallos;

    /** Recorrido secuencial independiente del indice: la "verdad" contra la que se compara. */
    static final class Censo {
        long activos, eliminados;
        final long[] porEstacion = new long[113];
        final long[] porParametro = new long[Dominio.PARAMETROS.length];
        final long[] porCuenca = new long[4];
        long enRango;
        String huella;
    }

    static boolean ejecutar(Path dir, int archivos, int mb, int clientes, int consultas, int hilos, long semilla,
            Path salida) throws Exception {
        out = new StringBuilder();
        fallos = 0;
        String ahora = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        cabecera(ahora, dir, archivos, mb, clientes, consultas, hilos, semilla);
        try {
            escenario(dir, archivos, mb, clientes, consultas, hilos, semilla);
        } catch (Exception e) {
            fallos++;
            linea("EXCEPCION DURANTE LA PRUEBA: %s", e.toString());
            Consola.log("ERROR EN E2E: %s", e.toString());
        }
        boolean ok = fallos == 0;
        pie(ok, salida);
        Files.createDirectories(salida.toAbsolutePath().getParent());
        Files.writeString(salida, out.toString(), StandardCharsets.UTF_8);
        Consola.log("Artefacto E2E escrito en %s", salida.toAbsolutePath());
        return ok;
    }

    private static void escenario(Path dir, int archivos, int mb, int clientes, int consultas, int hilos, long semilla)
            throws Exception {
        long rondas = Generador.rondasPorArchivo(mb * 1024L * 1024L);
        long rangoDesde = Generador.INICIO + rondas * Generador.INTERVALO_MS + 86_400_000L;
        long rangoHasta = rangoDesde + 6 * 3_600_000L - 1;

        // ------------------------------------------------------------ 1. generar
        long t0 = System.nanoTime();
        Generador.generar(dir, archivos, mb * 1024L * 1024L, hilos, semilla);
        Metadata.Catalogo cat = Metadata.leer(dir);
        titulo("PASO 1. GENERAR LA BITACORA DEL RIO RIMAC");
        dato("Archivos", "%,d (ranura W = %d bytes)", cat.archivos.size(), Formato.ANCHO_RANURA);
        dato("Registros", "%,d", cat.totalRegistros());
        dato("Tamano en disco", "%s (relleno de ranuras: %s, %.1f %%)", Consola.mb(cat.tamanoDatos()),
                Consola.mb(cat.relleno()), 100.0 * cat.relleno() / cat.tamanoDatos());
        dato("Tiempo", "%,d ms", ms(t0));
        Censo inicial = censo(dir, rangoDesde, rangoHasta);
        comprobar(inicial.activos == cat.totalRegistros(), "catalogo = recorrido secuencial (%,d registros)",
                inicial.activos);
        long tipos = inicial.porParametro[0];
        comprobar(tipos == 12L * archivos, "cada lote trae la ficha de las 12 estaciones (%d fichas)", tipos);
        comprobar(cat.relleno() > 0, "existe desperdicio por relleno de ranuras (registros de longitud variable)");

        // ------------------------------------------------------- 2. acceso directo
        titulo("PASO 2. ACCESO DIRECTO Y ENTRADAS INVALIDAS");
        boolean posiciones = true;
        for (Metadata.InfoArchivo a : cat.archivos) {
            for (long pos : new long[] {1, a.total / 2, a.total}) {
                byte[] reg = Metadata.leerRegistro(dir, Metadata.ubicacionPorPosicion(dir, a.num, pos));
                posiciones &= Bytes.getLong(reg, Formato.OFF_ID) == a.idMin + pos - 1;
            }
        }
        comprobar(posiciones,
                "seek(cabecera + (i-1) x W) devuelve el registro i en cada lote (primero, medio, ultimo)");
        comprobar(falla(() -> Metadata.leerRegistro(dir, Formato.ubicacion(1, Formato.TAM_CABECERA + 7))),
                "referencia desalineada rechazada");
        comprobar(falla(() -> Metadata.ubicacionPorPosicion(dir, 1, cat.archivos.get(0).total + 1)),
                "posicion fuera de rango rechazada");
        Path truncado = dir.resolveSibling(dir.getFileName() + "_truncado");
        Files.createDirectories(truncado);
        Path copia = truncado.resolve("F001.dat");
        Files.copy(Metadata.rutaDatos(dir, 1), copia, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try (RandomAccessFile raf = new RandomAccessFile(copia.toFile(), "rw")) {
            raf.setLength(raf.length() - 100);
        }
        comprobar(falla(() -> CabeceraArchivo.leer(copia)), "archivo truncado detectado al abrirlo");
        Files.delete(copia);
        Files.delete(truncado);

        // ------------------------------------------------------------ 3. INDEX
        titulo("PASO 3. INDEX() SERIAL Y PARALELO");
        Indexador.Resultado serial = Indexador.construir(dir, 1, false);
        String hashSerial = Benchmark.sha256(Metadata.rutaIndice(dir));
        Indexador.Resultado par = Indexador.construir(dir, hilos, true);
        String hashParalelo = Benchmark.sha256(Metadata.rutaIndice(dir));
        dato("Serial (1 hilo)", "%,d ms", serial.msTotal);
        dato("Paralelo", "%,d ms con %d hilos de datos (%d tramos) + 5 hilos funcionales -> speedup %.2f", par.msTotal,
                hilos, par.tramos, (double) serial.msTotal / Math.max(1, par.msTotal));
        dato("SHA-256 indice", "%s", hashParalelo);
        comprobar(hashSerial.equals(hashParalelo), "indice paralelo identico al serial");
        int vias = Indexador.maxVias;
        Indexador.maxVias = 2; // fuerza la fusion por niveles que en produccion solo aparece con varios GB
        try {
            Indexador.construir(dir, hilos, false);
        } finally {
            Indexador.maxVias = vias;
        }
        comprobar(hashSerial.equals(Benchmark.sha256(Metadata.rutaIndice(dir))),
                "fusion por niveles (2 runs abiertos por hilo) produce el mismo indice");
        comprobar(par.activos == inicial.activos, "5 columnas de %,d entradas", par.activos);
        compararConteos(dir, inicial, rangoDesde, rangoHasta);
        comprobar(consultasPorId(dir, cat),
                "50 ids conocidos encontrados por busqueda binaria y 2 ids inexistentes no");

        // ---------------------------------------------------------- 4. catalogo
        titulo("PASO 4. CATALOGO DE METADATOS TRAS REINICIO");
        Files.delete(dir.resolve(Metadata.ARCHIVO));
        List<String> acc = Recuperador.recuperar(dir);
        Metadata.Catalogo reconstruido = Metadata.leer(dir);
        comprobar(iguales(cat, reconstruido), "metadata.cat borrado y reconstruido desde las cabeceras (%s)",
                acc.get(0));
        byte[] bytes = Files.readAllBytes(dir.resolve(Metadata.ARCHIVO));
        Files.write(dir.resolve(Metadata.ARCHIVO), java.util.Arrays.copyOf(bytes, bytes.length / 2));
        comprobar(falla(() -> Metadata.leer(dir)), "metadata.cat corrupto detectado");
        Recuperador.recuperar(dir);
        long vigentes;
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
            vigentes = idx.entradas;
        }
        comprobar(iguales(cat, Metadata.leer(dir)) && vigentes == par.activos,
                "catalogo recuperado y el indice sigue vigente");

        // ------------------------------------------------------------ 5. purga
        titulo("PASO 5. ELIMINACION LOGICA (baja de RJ-03 y de las mediciones de Plomo)");
        long[] p1 = Eliminador.purgar(dir, hilos, Eliminador.criterio("estacion"), 103, true);
        long[] p2 = Eliminador.purgar(dir, hilos, Eliminador.criterio("parametro"), 7, true);
        long esperadoEst = inicial.porEstacion[103] - archivos; // la ficha de la estacion no se purga
        dato("Marcados estacion 103", "%,d (reindexacion %,d ms)", p1[0], p1[3]);
        dato("Marcados Plomo (Pb)", "%,d sin contar los ya marcados de RJ-03 (reindexacion %,d ms)", p2[0], p2[3]);
        comprobar(p1[0] == esperadoEst, "estacion 103: %,d marcados = %,d esperados", p1[0], esperadoEst);
        comprobar(consultaExcluyeEliminados(dir, archivos),
                "tras la purga el indice ya no contiene a los eliminados (estacion=103 solo devuelve sus %d fichas)",
                archivos);

        long idBaja = cat.archivos.get(cat.archivos.size() - 1).idMin + 20;
        long[] baja = Eliminador.eliminarPorId(dir, idBaja, hilos, false);
        long tras;
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
            tras = idx.buscar(idBaja);
        }
        comprobar(baja[0] == 1 && tras < 0 && Eliminador.eliminarPorId(dir, idBaja, hilos, false)[0] == 0,
                "ELIMINAR id %d: marcado, ya no se encuentra por indice y una segunda baja no marca nada", idBaja);

        // Purga cortada: la marca llego al disco pero la cabecera y el catalogo no (se escribe solo el byte).
        long idCorte = cat.archivos.get(0).idMin + 30;
        long ubicCorte;
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
            ubicCorte = idx.buscar(idCorte);
        }
        try (RandomAccessFile raf = new RandomAccessFile(Metadata.rutaDatos(dir, 1).toFile(), "rw")) {
            raf.seek(Formato.offsetDe(ubicCorte) + Formato.OFF_MARCA);
            raf.write(Formato.ELIMINADO);
        }
        List<String> corte = Recuperador.recuperar(dir);
        for (String l : corte) linea("    recuperar: %s", l);
        boolean corregida = corte.stream().anyMatch(l -> l.contains("cabecera corregida"));
        boolean retirado = corte.stream().anyMatch(l -> l.startsWith("Indice no utilizable eliminado"));
        comprobar(corregida && retirado && !Metadata.existeIndice(dir),
                "purga cortada entre marcas y cabecera: recuperar corrige la cabecera y retira el indice desfasado");
        Indexador.construir(dir, hilos, false);

        Files.delete(Metadata.rutaIndice(dir));
        String problema = Indice.problema(dir);
        List<String> sinIndice = Recuperador.recuperar(dir);
        comprobar(problema != null && sinIndice.contains("No hay indice: ejecute INDEX"),
                "indice.idx borrado: el estado lo reporta (%s) y recuperar no lo da por vigente", problema);
        Indexador.construir(dir, hilos, false);

        Censo purgado = censo(dir, rangoDesde, rangoHasta);
        comprobar(purgado.porParametro[7] == 0 && purgado.porEstacion[103] == archivos,
                "no quedan mediciones de Pb ni de RJ-03 activas (solo sus fichas)");
        comprobar(purgado.eliminados == p1[0] + p2[0] + 2 && Metadata.leer(dir).totalEliminados() == purgado.eliminados,
                "cabeceras y catalogo registran %,d eliminados logicos (purgas + baja + corte)", purgado.eliminados);
        compararConteos(dir, purgado, rangoDesde, rangoHasta);
        Verificador.Resultado intermedio = Verificador.ejecutar(dir, hilos, 500);
        comprobar(intermedio.ok, "VERIFICAR entre la purga y PACK: %,d referencias, %d errores",
                intermedio.referencias, intermedio.errores);

        // ------------------------------------------------- 6. PACK con fallos
        titulo("PASO 6. PACK() INTERRUMPIDO Y RECUPERACION");
        int codigo = procesoHijo(dir, hilos, "pre");
        boolean huerfanos = Files.exists(Compactador.temporal(Metadata.rutaDatos(dir, 1)));
        comprobar(codigo == 3 && huerfanos,
                "corte antes del journal: JVM terminada (codigo %d) con temporales huerfanos",
                codigo);
        for (String l : Recuperador.recuperar(dir)) linea("    recuperar: %s", l);
        Censo trasPre = censo(dir, rangoDesde, rangoHasta);
        comprobar(trasPre.huella.equals(purgado.huella) && trasPre.eliminados == purgado.eliminados,
                "originales intactos: mismos activos y mismos eliminados");

        codigo = procesoHijo(dir, hilos, "mid");
        boolean journal = Files.exists(dir.resolve(Compactador.JOURNAL));
        comprobar(codigo == 3 && journal,
                "corte tras reemplazar F001: JVM terminada (codigo %d) con journal pendiente", codigo);
        comprobar(falla(() -> Compactador.compactar(dir, hilos, false, false)),
                "un nuevo PACK se niega mientras haya journal");
        for (String l : Recuperador.recuperar(dir)) linea("    recuperar: %s", l);
        Censo trasPack = censo(dir, rangoDesde, rangoHasta);
        Metadata.Catalogo compacto = Metadata.leer(dir);
        dato("Antes / despues", "%,d -> %,d registros, %s -> %s", purgado.activos + purgado.eliminados,
                compacto.totalRegistros(), Consola.mb(cat.tamanoDatos()), Consola.mb(compacto.tamanoDatos()));
        comprobar(trasPack.eliminados == 0 && compacto.totalEliminados() == 0,
                "roll-forward completo: 0 eliminados en disco");
        comprobar(trasPack.huella.equals(purgado.huella),
                "ningun registro activo se perdio ni cambio (huella %s)", trasPack.huella.substring(0, 16));
        comprobar(compacto.tamanoDatos() == cat.tamanoDatos() - purgado.eliminados * Formato.ANCHO_RANURA,
                "espacio recuperado = ranuras eliminadas (%s)", Consola.mb(purgado.eliminados * Formato.ANCHO_RANURA));
        comprobar(!Metadata.existeIndice(dir) && Recuperador.coincide(dir, compacto),
                "indice obsoleto retirado y catalogo coherente");

        // ---------------------------------------------- 7. reindexar y verificar
        titulo("PASO 7. REINDEXACION, VERIFICACION Y CONSULTAS");
        Indexador.Resultado re = Indexador.construir(dir, hilos, true);
        dato("Reindexacion", "%,d registros en %,d ms", re.activos, re.msTotal);
        compararConteos(dir, trasPack, rangoDesde, rangoHasta);
        Verificador.Resultado v = Verificador.ejecutar(dir, hilos, 500);
        for (String l : v.detalle) linea("    %s", l);
        comprobar(v.ok, "verificador: %,d referencias comprobadas, %d errores", v.referencias, v.errores);
        String hashFinal = Benchmark.sha256(Metadata.rutaIndice(dir));
        Indexador.construir(dir, 1, false);
        comprobar(hashFinal.equals(Benchmark.sha256(Metadata.rutaIndice(dir))),
                "tras PACK, el indice paralelo sigue identico al serial");

        // --------------------------------------------------------- 8. servidor
        titulo("PASO 8. SERVIDOR DE CONSULTAS CONCURRENTES (despues de PACK)");
        t0 = System.nanoTime();
        ServidorConsultas.Resultado srv = ServidorConsultas.ejecutar(dir, clientes, consultas, hilos, semilla);
        for (String l : ServidorConsultas.resumen(srv).split("\\R")) linea("%s", l);
        dato("Tiempo de la corrida", "%,d ms", ms(t0));
        comprobar(srv.correcto(), "respuestas verificadas contra los registros en disco");

        // --------------------------------------------------------- 9. robustez
        titulo("PASO 9. ROBUSTEZ: PROCESOS CONCURRENTES Y ENTRADAS INVALIDAS");
        int salida;
        String mensaje;
        java.nio.channels.FileChannel bloqueo = Metadata.bloquear(dir);
        try {
            String[] r = procesoHijo(dir, "index", "--hilos", String.valueOf(hilos));
            salida = Integer.parseInt(r[0]);
            mensaje = r[1];
        } finally {
            bloqueo.close();
        }
        comprobar(salida != 0 && mensaje.contains("Otro proceso"),
                "con el repositorio bloqueado, INDEX en otra JVM se niega (codigo %d)", salida);
        comprobar(falla(() -> ServidorConsultas.ejecutar(dir, 2, 3, 0, semilla))
                && falla(() -> ServidorConsultas.ejecutar(dir, 0, 3, 2, semilla)),
                "servidor de consultas con 0 hilos o 0 clientes: error inmediato, sin bloquearse");
        comprobar(falla(() -> Main.validarHilos(0)) && falla(() -> Main.validarHilos(Main.MAX_HILOS + 1)),
                "hilos fuera de [1, %d] rechazados", Main.MAX_HILOS);
        Path bench = dir.resolveSibling(dir.getFileName() + "_bench");
        comprobar(falla(() -> ServidorWeb.validarDirBenchmark(dir, dir))
                && falla(() -> ServidorWeb.validarDirBenchmark(dir.resolve("copia"), dir))
                && falla(() -> ServidorWeb.validarDirBenchmark(dir.toAbsolutePath().getParent(), dir))
                && !falla(() -> ServidorWeb.validarDirBenchmark(bench, dir)),
                "AQUADATA_BENCH_DIR igual, dentro o por encima del repositorio rechazada; carpeta hermana aceptada");
        Path danado = dir.resolveSibling(dir.getFileName() + "_danado");
        Indexador.borrarDirectorio(danado);
        Files.createDirectories(danado);
        Files.copy(Metadata.rutaDatos(dir, 1), Metadata.rutaDatos(danado, 1));
        Files.copy(dir.resolve(Metadata.ARCHIVO), danado.resolve(Metadata.ARCHIVO));
        try (RandomAccessFile raf = new RandomAccessFile(Metadata.rutaDatos(danado, 1).toFile(), "rw")) {
            raf.seek(Formato.TAM_CABECERA + 40L * Formato.ANCHO_RANURA);
            raf.writeInt(Integer.MAX_VALUE); // longitud de registro imposible
        }
        comprobar(falla(() -> Recuperador.recuperar(danado)),
                "registro corrupto: recuperar no declara coherente el repositorio");
        Indexador.borrarDirectorio(danado);

        titulo("EVIDENCIA");
        dato("SHA-256 indice.idx", "%s", hashFinal);
        dato("Huella contenido activo", "%s", trasPack.huella);
        dato("Registros activos", "%,d", trasPack.activos);
    }

    // ------------------------------------------------------------------ comprobaciones

    /** Recorre todos los archivos sin usar el indice. */
    static Censo censo(Path dir, long desde, long hasta) throws Exception {
        Censo c = new Censo();
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        for (Metadata.InfoArchivo a : Metadata.leer(dir).archivos) {
            Path ruta = Metadata.rutaDatos(dir, a.num);
            try (LectorSecuencial in = new LectorSecuencial(ruta, "r", CabeceraArchivo.leer(ruta))) {
                byte[] b = in.buf;
                while (in.siguiente()) {
                    if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) {
                        c.eliminados++;
                        continue;
                    }
                    c.activos++;
                    c.porEstacion[(int) Bytes.getLong(b, in.pos + Formato.OFF_ESTACION)]++;
                    c.porParametro[Bytes.getInt(b, in.pos + Formato.OFF_PARAMETRO)]++;
                    c.porCuenca[Bytes.getInt(b, in.pos + Formato.OFF_CUENCA)]++;
                    long ts = Bytes.getLong(b, in.pos + Formato.OFF_TS);
                    if (ts >= desde && ts <= hasta) c.enRango++;
                    md.update(b, in.pos, in.len);
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(String.format("%02x", x));
        c.huella = sb.toString();
        return c;
    }

    private static void compararConteos(Path dir, Censo c, long desde, long hasta) throws IOException {
        boolean ok = true;
        try (Indice est = Indice.abrir(dir, Formato.CAMPO_ESTACION);
             Indice par = Indice.abrir(dir, Formato.CAMPO_PARAMETRO);
             Indice cue = Indice.abrir(dir, Formato.CAMPO_CUENCA);
             Indice fec = Indice.abrir(dir, Formato.CAMPO_FECHA)) {
            for (Dominio.Estacion e : Dominio.ESTACIONES) ok &= est.contar(e.codigo,
                    e.codigo) == c.porEstacion[e.codigo];
            for (int p = 0; p < Dominio.PARAMETROS.length; p++) ok &= par.contar(p, p) == c.porParametro[p];
            for (int k = 1; k <= 3; k++) ok &= cue.contar(k, k) == c.porCuenca[k];
            long rango = fec.contar(desde, hasta);
            ok &= rango == c.enRango;
            comprobar(ok, "conteos por estacion (12), parametro (12), cuenca (3) y rango de 6 h (%,d) = recorrido secuencial",
                    rango);
        }
    }

    private static boolean consultasPorId(Path dir, Metadata.Catalogo cat) throws IOException {
        java.util.Random rnd = new java.util.Random(7);
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
            for (int i = 0; i < 50; i++) {
                Metadata.InfoArchivo a = cat.archivos.get(rnd.nextInt(cat.archivos.size()));
                long id = a.idMin + (long) (rnd.nextDouble() * a.total);
                long u = idx.buscar(id);
                if (u < 0 || Bytes.getLong(Metadata.leerRegistro(dir, u), Formato.OFF_ID) != id) return false;
                if (idx.sondeos > 64) return false;
            }
            return idx.buscar(-5) < 0 && idx.buscar(cat.archivos.get(cat.archivos.size() - 1).idMax + 1) < 0;
        }
    }

    private static boolean consultaExcluyeEliminados(Path dir, int fichas) throws IOException {
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ESTACION)) {
            ListaLong u = idx.ubicaciones(103, 103, 0, 200);
            int activos = 0;
            for (int i = 0; i < u.n; i++) {
                if (Metadata.leerRegistro(dir, u.datos[i])[Formato.OFF_MARCA] == Formato.ACTIVO) activos++;
            }
            return idx.contar(103, 103) == fichas && u.n == fichas && activos == fichas;
        }
    }

    private static boolean iguales(Metadata.Catalogo a, Metadata.Catalogo b) {
        if (a.archivos.size() != b.archivos.size()) return false;
        for (int i = 0; i < a.archivos.size(); i++) {
            Metadata.InfoArchivo x = a.archivos.get(i), y = b.archivos.get(i);
            if (x.total != y.total || x.eliminados != y.eliminados || x.tamano != y.tamano || x.generacion != y.generacion
                    || x.bytesUtiles != y.bytesUtiles || x.idMin != y.idMin || x.idMax != y.idMax) {
                return false;
            }
        }
        return true;
    }

    /** Lanza "pack --fallo X" en otra JVM y devuelve su codigo de salida. */
    private static int procesoHijo(Path dir, int hilos, String fallo) throws Exception {
        return Integer.parseInt(procesoHijo(dir, "pack", "--hilos", String.valueOf(hilos), "--fallo", fallo)[0]);
    }

    /** Ejecuta un comando de Main en otra JVM. Devuelve {codigo de salida, salida completa}. */
    private static String[] procesoHijo(Path dir, String comando, String... args) throws Exception {
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        List<String> cmd = new java.util.ArrayList<>(List.of(java, "-cp", System.getProperty("java.class.path"),
                "lsdfms.Main", comando, "--dir", dir.toAbsolutePath().toString()));
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        StringBuilder todo = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) {
                todo.append(l).append('\n');
                if (l.startsWith("FALLO") || l.startsWith("PACK()") || l.startsWith("ERROR")) {
                    linea("    [jvm hija] %s", l);
                }
            }
        }
        return new String[] {String.valueOf(p.waitFor()), todo.toString()};
    }

    private interface Accion {
        void ejecutar() throws Exception;
    }

    private static boolean falla(Accion a) {
        try {
            a.ejecutar();
            return false;
        } catch (Exception e) {
            linea("    rechazo esperado: %s", e.getMessage());
            return true;
        }
    }

    private static long ms(long t0) {
        return (System.nanoTime() - t0) / 1_000_000;
    }

    // ------------------------------------------------------------------ artefacto

    private static void comprobar(boolean ok, String formato, Object... args) {
        if (!ok) fallos++;
        linea("  [%s] %s", ok ? "OK" : "FALLO", String.format(Locale.US, formato, args));
    }

    private static void titulo(String t) {
        linea("");
        linea("%s", t);
    }

    private static void dato(String etiqueta, String formato, Object... args) {
        StringBuilder e = new StringBuilder("  ").append(etiqueta).append(' ');
        while (e.length() < 30) e.append('.');
        linea("%s %s", e, String.format(Locale.US, formato, args));
    }

    private static void cabecera(String ahora, Path dir, int archivos, int mb, int clientes, int consultas, int hilos,
            long semilla) {
        linea("==============================================================================");
        linea(" AquaData LSDFMS - PRUEBA E2E (calidad del agua del rio Rimac)");
        linea("==============================================================================");
        linea(" Fecha     : %s", ahora);
        linea(" Entorno   : %s %s, Java %s, %d nucleos logicos", System.getProperty("os.name"),
                System.getProperty("os.arch"), System.getProperty("java.version"),
                        Runtime.getRuntime().availableProcessors());
        linea(" Host      : %s", host());
        linea(" Escenario : %d archivos x %d MB; %d hilos; servidor %d clientes x %d consultas", archivos, mb, hilos,
                clientes, consultas);
        linea(" Semilla   : %d", semilla);
        linea(" Carpeta   : %s", dir);
        linea("------------------------------------------------------------------------------");
    }

    static String host() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            return "desconocido (" + e.getMessage() + ")";
        }
    }

    private static void pie(boolean ok, Path salida) {
        linea("------------------------------------------------------------------------------");
        linea("RESULTADO: %s (%d comprobaciones fallidas)", ok ? "PASS" : "FAIL", fallos);
        linea("  Artefacto ....... %s", salida);
        linea("  Repetible con ... java -cp out lsdfms.Main e2e");
        linea("  Codigo de salida  %d", ok ? 0 : 2);
        linea("==============================================================================");
    }

    /** Imprime en consola y agrega la misma linea al artefacto. */
    private static void linea(String formato, Object... args) {
        String texto = String.format(Locale.US, formato, args);
        Consola.log("%s", texto);
        out.append(texto).append(System.lineSeparator());
    }
}
