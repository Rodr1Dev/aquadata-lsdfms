package lsdfms;

import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.Set;

/**
 * AquaData LSDFMS - bitacora de monitoreo de calidad del agua del rio Rimac.
 * Punto de entrada: linea de comandos, menu o servidor web.
 *
 *   java -cp out lsdfms.Main                    (menu interactivo)
 *   java -cp out lsdfms.Main demo               (recorrido completo)
 *   java -cp out lsdfms.Main servidor-web       (API + interfaz web)
 *   java -cp out lsdfms.Main <comando> [--opcion valor ...]
 */
public final class Main {
    private static final int NUCLEOS = Runtime.getRuntime().availableProcessors();
    /** Tope de hilos por operacion: cada hilo de INDEX reserva arreglos de su tramo, asi que no puede crecer sin limite. */
    static final int MAX_HILOS = Math.max(16, 4 * NUCLEOS);

    public static void main(String[] args) {
        try {
            if (args.length == 0) {
                menu();
            } else {
                ejecutar(args[0].toLowerCase(), opciones(args));
            }
        } catch (Exception e) {
            System.out.println("ERROR: " + (e.getMessage() != null ? e.getMessage() : e.toString()));
            System.exit(1);
        }
    }

    private static Map<String, String> opciones(String[] args) {
        Map<String, String> o = new HashMap<>();
        for (int i = 1; i < args.length; i++) {
            if (!args[i].startsWith("--")) throw new IllegalArgumentException("Opcion invalida: " + args[i]);
            String clave = args[i].substring(2);
            String valor = (i + 1 < args.length && !args[i + 1].startsWith("--")) ? args[++i] : "true";
            o.put(clave, valor);
        }
        return o;
    }

    private static int entero(Map<String, String> o, String clave, int defecto) {
        return o.containsKey(clave) ? Integer.parseInt(o.get(clave)) : defecto;
    }

    /** Carpeta de datos: --dir, o la variable AQUADATA_DIR, o ./datos. */
    static Path directorio(Map<String, String> o) {
        String env = System.getenv("AQUADATA_DIR");
        return Paths.get(o.getOrDefault("dir", env != null && !env.isBlank() ? env : "datos"));
    }

    /** Comandos que escriben en el repositorio: toman el bloqueo entre procesos (servidor-web lo toma al iniciar). */
    private static final Set<String> ESCRITURA = Set.of("generar", "index", "pack", "recuperar", "eliminar", "purgar",
            "benchmark", "demo");

    private static void ejecutar(String comando, Map<String, String> o) throws Exception {
        Path dir = directorio(o);
        int hilos = comando.equals("benchmark") ? NUCLEOS : validarHilos(entero(o, "hilos", NUCLEOS));
        FileChannel bloqueo = ESCRITURA.contains(comando) ? Metadata.bloquear(dir) : null;
        try {
            ejecutar(comando, o, dir, hilos);
        } finally {
            if (bloqueo != null) bloqueo.close();
        }
    }

    private static void ejecutar(String comando, Map<String, String> o, Path dir, int hilos) throws Exception {
        switch (comando) {
            case "generar":
                Generador.generar(dir, entero(o, "archivos", 8), entero(o, "mb", 64) * 1024L * 1024L, hilos,
                        Long.parseLong(o.getOrDefault("semilla", "2026")));
                break;
            case "index":
                index(dir, hilos);
                break;
            case "pack":
                pack(dir, hilos, o.get("fallo"));
                break;
            case "recuperar":
                for (String l : Recuperador.recuperar(dir)) Consola.log("RECUPERAR: %s", l);
                break;
            case "buscar":
                buscar(dir, o);
                break;
            case "leer":
                leer(dir, entero(o, "archivo", 1), Long.parseLong(o.getOrDefault("pos", "1")));
                break;
            case "eliminar":
                if (!o.containsKey("id")) throw new IllegalArgumentException("Use --id N");
                long[] e = Eliminador.eliminarPorId(dir, Long.parseLong(o.get("id")), hilos, false);
                Consola.log("ELIMINAR: %d registro(s) marcados como eliminados (eliminacion logica); indice"
                        + " reconstruido sin ellos en %,d ms", e[0], e[1]);
                break;
            case "purgar":
                purgar(dir, hilos, o);
                break;
            case "meta":
                Metadata.imprimir(dir, o.containsKey("esquema"));
                break;
            case "verificar":
                if (!Verificador.verificar(dir, hilos, entero(o, "paso", 2000))) System.exit(2);
                break;
            case "servidor":
                servidor(dir, entero(o, "clientes", 8), entero(o, "consultas", 120), hilos,
                        Long.parseLong(o.getOrDefault("semilla", "2026")));
                break;
            case "servidor-web":
                ServidorWeb.iniciar(dir, o);
                break;
            case "e2e-web":
                if (!PruebaWeb.ejecutar(dir, entero(o, "archivos", 4), entero(o, "mb", 8), hilos,
                        Paths.get(o.getOrDefault("salida", "resultados/e2e_web.txt")),
                        Paths.get(o.getOrDefault("web", "web")))) {
                    System.exit(2);
                }
                break;
            case "e2e":
                if (!PruebaE2E.ejecutar(dir, entero(o, "archivos", 5), entero(o, "mb", 16),
                        entero(o, "clientes", 8), entero(o, "consultas", 120), hilos,
                        Long.parseLong(o.getOrDefault("semilla", "2026")),
                        Paths.get(o.getOrDefault("salida", "resultados/e2e_aquadata.txt")))) {
                    System.exit(2);
                }
                break;
            case "benchmark":
                if (!Benchmark.ejecutar(dir, parsear(o.getOrDefault("hilos", listaHilos())),
                        Math.max(1, entero(o, "repeticiones", 3)), Paths.get(o.getOrDefault("csv", "resultados/benchmark.csv")))) {
                    System.exit(2);
                }
                break;
            case "demo":
                demo(dir, entero(o, "archivos", 8), entero(o, "mb", 64), hilos);
                break;
            default:
                ayuda();
        }
    }

    /** 1,2,4,... hasta la cantidad de nucleos. */
    static String listaHilos() {
        StringBuilder sb = new StringBuilder("1");
        for (int h = 2; h <= NUCLEOS; h *= 2) sb.append(',').append(h);
        return sb.toString();
    }

    static int[] parsear(String lista) {
        String[] p = lista.split(",");
        int[] r = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            if (p[i].isBlank()) throw new IllegalArgumentException("Lista de hilos vacia o mal formada: '" + lista + "'");
            r[i] = validarHilos(Integer.parseInt(p[i].trim()));
        }
        return r;
    }

    static int validarHilos(int hilos) {
        if (hilos < 1 || hilos > MAX_HILOS) {
            throw new IllegalArgumentException("hilos debe estar entre 1 y " + MAX_HILOS + " (se recibio " + hilos + ")");
        }
        return hilos;
    }

    // ------------------------------------------------------------------ operaciones

    private static void index(Path dir, int hilos) throws Exception {
        Consola.log("INDEX() con %d hilos para los tramos de datos y un hilo por indice", hilos);
        Indexador.Resultado r = Indexador.construir(dir, hilos, true);
        Consola.log("INDEX terminado: %,d registros x 5 columnas en %,d ms (fase 1, %d tramos: %,d ms;"
                + " fase 2, un hilo por indice: %,d ms)", r.activos, r.msTotal, r.tramos, r.msFase1, r.msFase2);
    }

    private static void pack(Path dir, int hilos, String fallo) throws Exception {
        if (fallo != null && !fallo.equals("pre") && !fallo.equals("mid")) {
            throw new IllegalArgumentException("--fallo admite pre o mid");
        }
        Consola.log("PACK() con %d hilos%s", hilos, fallo != null ? " (con fallo simulado '" + fallo + "')" : "");
        Compactador.Resultado r = Compactador.compactar(dir, hilos, false, true, fallo);
        Consola.log("PACK terminado: %,d registros eliminados fisicamente, %s recuperados (%s -> %s) en %,d ms",
                r.registrosAntes - r.registrosDespues, Consola.mb(r.bytesAntes - r.bytesDespues),
                Consola.mb(r.bytesAntes), Consola.mb(r.bytesDespues), r.ms);
        Consola.log("Los registros cambiaron de posicion: se reindexa en paralelo.");
        index(dir, hilos);
    }

    private static void purgar(Path dir, int hilos, Map<String, String> o) throws Exception {
        String criterio = o.get("criterio");
        String valor = o.get("valor");
        for (String c : Eliminador.CRITERIOS) {
            if (criterio == null && o.containsKey(c)) {
                criterio = c;
                valor = o.get(c);
            }
        }
        if (criterio == null || valor == null) {
            throw new IllegalArgumentException("Use --parametro P | --estacion E | --nivel N | --antes YYYY-MM-DD");
        }
        int cri = Eliminador.criterio(criterio);
        long v = cri == 3 ? Dominio.parseFecha(valor, false) : Long.parseLong(valor);
        Consola.log("PURGAR (eliminacion logica masiva) %s=%s con %d hilos", criterio, valor, hilos);
        long t0 = System.nanoTime();
        long[] t = Eliminador.purgar(dir, hilos, cri, v, true);
        Consola.log("PURGAR terminado: %,d registros marcados (%s de ranuras por recuperar con PACK) en %,d ms,"
                + " incluida la reindexacion (%,d ms)", t[0], Consola.mb(t[2]), (System.nanoTime() - t0) / 1_000_000,
                t[3]);
    }

    private static void servidor(Path dir, int clientes, int consultas, int hilos, long semilla) throws Exception {
        Consola.log("SERVIDOR DE CONSULTAS CONCURRENTES: %d clientes x %d consultas, %d hilos (cola sincronizada)",
                clientes, consultas, hilos);
        ServidorConsultas.Resultado r = ServidorConsultas.ejecutar(dir, clientes, consultas, hilos, semilla);
        for (String l : ServidorConsultas.resumen(r).split("\\R")) Consola.log("%s", l);
        if (!r.correcto()) System.exit(2);
    }

    private static void buscar(Path dir, Map<String, String> o) throws Exception {
        if (o.containsKey("id")) {
            o.put("campo", "id");
            o.put("clave", o.get("id"));
        }
        int campo = Formato.campo(o.getOrDefault("campo", "id"));
        long desde, hasta;
        if (campo == Formato.CAMPO_FECHA) {
            if (!o.containsKey("desde")) throw new IllegalArgumentException("Use --desde FECHA [--hasta FECHA]");
            desde = Dominio.parseFecha(o.get("desde"), false);
            hasta = Dominio.parseFecha(o.getOrDefault("hasta", o.get("desde")), true);
        } else {
            if (!o.containsKey("clave")) throw new IllegalArgumentException("Use --campo C --clave N (o --id N)");
            desde = hasta = Long.parseLong(o.get("clave"));
        }
        consultar(dir, campo, desde, hasta, entero(o, "max", 8));
    }

    static void consultar(Path dir, int campo, long desde, long hasta, int max) throws Exception {
        try (Indice idx = Indice.abrir(dir, campo)) {
            long t0 = System.nanoTime();
            long total = idx.contar(desde, hasta);
            int sondeosConteo = idx.sondeos;
            ListaLong u = idx.ubicaciones(desde, hasta, 0, max);
            long us = (System.nanoTime() - t0) / 1000;
            String que = campo == Formato.CAMPO_FECHA
                    ? Registro.FECHA.format(java.time.Instant.ofEpochMilli(desde)) + " .. "
                    + Registro.FECHA.format(java.time.Instant.ofEpochMilli(hasta))
                    : String.valueOf(desde);
            Consola.log("BUSCAR %s=%s: %,d coincidencias en la columna de %,d entradas (log2 = %.1f), %d + %d lecturas"
                    + " del indice, %,d us", Formato.CAMPOS[campo], que, total, idx.entradas,
                    Math.log(Math.max(1, idx.entradas)) / Math.log(2), sondeosConteo, idx.sondeos, us);
            for (int i = 0; i < u.n; i++) {
                Consola.log("  -> %s offset %,d", Metadata.nombreDatos(Formato.archivoDe(u.datos[i])),
                        Formato.offsetDe(u.datos[i]));
                Consola.log("     %s", Registro.decodificar(Metadata.leerRegistro(dir, u.datos[i]), 0).describir());
            }
            if (total > u.n) Consola.log("  ... (%,d coincidencias mas)", total - u.n);
        }
    }

    private static void leer(Path dir, int archivo, long pos) throws Exception {
        long u = Metadata.ubicacionPorPosicion(dir, archivo, pos);
        Consola.log("LEER %s registro #%,d: seek(%d + (%d - 1) x %d) = offset %,d", Metadata.nombreDatos(archivo), pos,
                Formato.TAM_CABECERA, pos, Formato.ANCHO_RANURA, Formato.offsetDe(u));
        Consola.log("  %s", Registro.decodificar(Metadata.leerRegistro(dir, u), 0).describir());
    }

    // ------------------------------------------------------------------ demo

    private static void titulo(String t) {
        Consola.log("%n==================== %s ====================", t);
    }

    /** Recorrido completo: generar -> index -> consultas -> purgar -> benchmark -> pack -> verificar -> servidor. */
    private static void demo(Path dir, int archivos, int mb, int hilos) throws Exception {
        titulo("1. GENERAR LA BITACORA DE MONITOREO DEL RIO RIMAC");
        Generador.generar(dir, archivos, mb * 1024L * 1024L, hilos, 2026);

        titulo("2. INDEX() PARALELO (datos particionados + un hilo por indice)");
        index(dir, hilos);

        titulo("3. REPOSITORIO DE METADATA");
        Metadata.imprimir(dir, true);

        CabeceraArchivo cab = CabeceraArchivo.leer(Metadata.rutaDatos(dir, 1));
        long idMuestra = cab.idMin + cab.totalRegistros / 2;
        long dia = Generador.INICIO + 86_400_000L;

        titulo("4. ACCESO DIRECTO (por posicion y por indice, tiempo logaritmico)");
        leer(dir, 1, 3);
        consultar(dir, Formato.CAMPO_ID, idMuestra, idMuestra, 1);
        consultar(dir, Formato.CAMPO_ESTACION, 110, 110, 3);
        consultar(dir, Formato.CAMPO_PARAMETRO, 7, 7, 3);
        consultar(dir, Formato.CAMPO_FECHA, dia, dia + Generador.INTERVALO_MS - 1, 4);
        consultar(dir, Formato.CAMPO_CUENCA, 3, 3, 2);

        titulo("5. ELIMINACION LOGICA: baja de la estacion RJ-03 Tamboraque (sensor descalibrado)");
        Map<String, String> p = new HashMap<>();
        p.put("estacion", "103");
        purgar(dir, hilos, p);
        Consola.log("%nLos registros siguen fisicamente en disco, solo estan marcados:");
        leer(dir, 1, 3 + 12);
        Metadata.imprimir(dir, false);

        titulo("6. BENCHMARK: 1 hilo vs N hilos (y equivalencia del indice)");
        // CSV propio: la demo usa otro repositorio y no debe pisar el benchmark de referencia.
        boolean ok = Benchmark.ejecutar(dir, parsear(listaHilos()), 3, Paths.get("resultados/demo_benchmark.csv"));

        titulo("7. PACK() PARALELO + REINDEXACION PARALELA");
        pack(dir, hilos, null);

        titulo("8. VERIFICACION DE CONSISTENCIA METADATA <-> DATOS <-> INDICE");
        ok &= Verificador.verificar(dir, hilos, 2000);

        titulo("9. CONSULTAS DESPUES DE COMPACTAR");
        consultar(dir, Formato.CAMPO_ID, idMuestra, idMuestra, 1);
        consultar(dir, Formato.CAMPO_ESTACION, 103, 103, 3);

        titulo("10. SERVIDOR DE CONSULTAS CONCURRENTES (cola sincronizada)");
        ServidorConsultas.Resultado srv = ServidorConsultas.ejecutar(dir, 6, 40, hilos, 2026);
        for (String l : ServidorConsultas.resumen(srv).split("\\R")) Consola.log("%s", l);
        ok &= srv.correcto();

        Consola.log("");
        Metadata.imprimir(dir, false);
        Consola.log("%nDEMO %s", ok ? "COMPLETADA CORRECTAMENTE" : "CON ERRORES");
        if (!ok) System.exit(2);
    }

    // ------------------------------------------------------------------ menu

    private static void menu() {
        Scanner sc = new Scanner(System.in);
        Map<String, String> base = new HashMap<>();
        while (true) {
            System.out.println();
            System.out.println("===== AquaData LSDFMS - Calidad del agua del rio Rimac =====");
            System.out.println(" 1. Generar bitacora           8. Verificar consistencia");
            System.out.println(" 2. INDEX() paralelo           9. Benchmark 1..N hilos");
            System.out.println(" 3. Ver metadata              10. Recuperar tras un corte");
            System.out.println(" 4. Buscar por id             11. Demo completa");
            System.out.println(" 5. Mediciones de estacion    12. Servidor de consultas concurrentes");
            System.out.println(" 6. Purgar (baja logica)      13. Prueba E2E completa");
            System.out.println(" 7. PACK() + reindexacion     14. Leer registro por posicion");
            System.out.println(" 0. Salir");
            System.out.print("Opcion: ");
            if (!sc.hasNextLine()) return;
            String op = sc.nextLine().trim();
            Map<String, String> o = new HashMap<>(base);
            try {
                switch (op) {
                    case "1":
                        o.put("archivos", leer(sc, "Cantidad de archivos", "8"));
                        o.put("mb", leer(sc, "MB por archivo", "64"));
                        ejecutar("generar", o);
                        break;
                    case "2":
                        o.put("hilos", leer(sc, "Hilos", String.valueOf(NUCLEOS)));
                        ejecutar("index", o);
                        break;
                    case "3":
                        o.put("esquema", "true");
                        ejecutar("meta", o);
                        break;
                    case "4":
                        o.put("id", leer(sc, "id", "10000000013"));
                        ejecutar("buscar", o);
                        break;
                    case "5":
                        o.put("campo", "estacion");
                        o.put("clave", leer(sc, "Estacion (101..112)", "110"));
                        ejecutar("buscar", o);
                        break;
                    case "6":
                        o.put("criterio", leer(sc, "Criterio (parametro/estacion/nivel/antes)", "estacion"));
                        o.put("valor", leer(sc, "Valor", "103"));
                        ejecutar("purgar", o);
                        break;
                    case "7":
                        o.put("hilos", leer(sc, "Hilos", String.valueOf(NUCLEOS)));
                        ejecutar("pack", o);
                        break;
                    case "8":
                        ejecutar("verificar", o);
                        break;
                    case "9":
                        ejecutar("benchmark", o);
                        break;
                    case "10":
                        ejecutar("recuperar", o);
                        break;
                    case "11":
                        ejecutar("demo", o);
                        break;
                    case "12":
                        o.put("clientes", leer(sc, "Clientes", "8"));
                        o.put("consultas", leer(sc, "Consultas por cliente", "120"));
                        ejecutar("servidor", o);
                        break;
                    case "13":
                        ejecutar("e2e", o);
                        break;
                    case "14":
                        o.put("archivo", leer(sc, "Archivo", "1"));
                        o.put("pos", leer(sc, "Posicion", "1"));
                        ejecutar("leer", o);
                        break;
                    case "0":
                        return;
                    default:
                        System.out.println("Opcion no valida.");
                }
            } catch (Exception e) {
                System.out.println("ERROR: " + (e.getMessage() != null ? e.getMessage() : e.toString()));
            }
        }
    }

    private static String leer(Scanner sc, String etiqueta, String defecto) {
        System.out.print(etiqueta + " [" + defecto + "]: ");
        String s = sc.hasNextLine() ? sc.nextLine().trim() : "";
        return s.isEmpty() ? defecto : s;
    }

    private static void ayuda() {
        List<String> lineas = List.of(
            "Uso: java -cp out lsdfms.Main <comando> [opciones]   (sin argumentos abre el menu)",
            "  generar   --archivos 8 --mb 64 [--hilos N] [--semilla 2026]  genera F001..Fn",
            "  index     [--hilos N]                     INDEX(): tramos en paralelo + un hilo por indice",
            "  buscar    --id N | --campo estacion|parametro|cuenca --clave N | --campo fecha --desde F [--hasta F]",
            "  leer      --archivo K --pos I             acceso directo por posicion (seek)",
            "  eliminar  --id N                          eliminacion logica puntual",
            "  purgar    --parametro P | --estacion E | --nivel N | --antes F   eliminacion logica masiva",
            "  pack      [--hilos N] [--fallo pre|mid]   PACK(): compacta y reindexa en paralelo",
            "  recuperar                                 completa o revierte un PACK interrumpido",
            "  verificar [--paso 2000]                   comprueba metadata <-> datos <-> indice",
            "  servidor  [--clientes 8] [--consultas 120]  servidor de consultas concurrentes",
            "  servidor-web [--puerto 8080] [--host 0.0.0.0]  API HTTP + interfaz web",
            "  e2e       [--archivos 5 --mb 16]          prueba extremo a extremo -> resultados/e2e_aquadata.txt",
            "  e2e-web   [--archivos 4 --mb 8]           E2E por HTTP contra la API -> resultados/e2e_web.txt",
            "  benchmark [--hilos 1,2,4,8] [--repeticiones 3]  speedup y equivalencia serial/paralelo",
            "  meta      [--esquema]                     muestra el repositorio de metadata",
            "  demo      [--archivos 8 --mb 64]          recorrido completo",
            "Opcion comun: --dir datos   (carpeta del LSDFMS; tambien AQUADATA_DIR)");
        lineas.forEach(System.out::println);
    }
}
