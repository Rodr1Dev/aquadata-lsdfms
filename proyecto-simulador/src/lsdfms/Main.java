package lsdfms;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.Scanner;

/**
 * LSDFMS - Bitacora de contabilidad de procesos de un centro de computo
 * de tiempo compartido. Punto de entrada: linea de comandos o menu.
 *
 *   java -cp out lsdfms.Main                    (menu interactivo)
 *   java -cp out lsdfms.Main demo               (recorrido completo)
 *   java -cp out lsdfms.Main <comando> [--opcion valor ...]
 */
public final class Main {
    private static final int NUCLEOS = Runtime.getRuntime().availableProcessors();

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

    private static void ejecutar(String comando, Map<String, String> o) throws Exception {
        Path dir = Paths.get(o.getOrDefault("dir", "datos"));
        int hilos = comando.equals("benchmark") ? NUCLEOS : entero(o, "hilos", NUCLEOS);
        switch (comando) {
            case "generar":
                Generador.generar(dir, entero(o, "archivos", 8), entero(o, "mb", 64) * 1024L * 1024L, hilos,
                        Long.parseLong(o.getOrDefault("semilla", "2026")));
                break;
            case "index":
                index(dir, hilos);
                break;
            case "pack":
                pack(dir, hilos);
                break;
            case "buscar":
                if (o.containsKey("id")) buscarId(dir, Long.parseLong(o.get("id")));
                else if (o.containsKey("pid")) buscarPid(dir, Long.parseLong(o.get("pid")), entero(o, "max", 12));
                else throw new IllegalArgumentException("Use --id N o --pid N");
                break;
            case "eliminar":
                int n;
                if (o.containsKey("id")) n = Eliminador.eliminarPorId(dir, Long.parseLong(o.get("id")));
                else if (o.containsKey("pid")) n = Eliminador.eliminarPorPid(dir, Long.parseLong(o.get("pid")));
                else throw new IllegalArgumentException("Use --id N o --pid N");
                Consola.log("ELIMINAR: %d registro(s) marcados como eliminados (eliminacion logica)", n);
                break;
            case "purgar":
                purgar(dir, hilos, o.get("estado"), o.get("usuario"));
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
            case "e2e":
                if (!PruebaE2E.ejecutar(dir, entero(o, "archivos", 5), entero(o, "mb", 16),
                        entero(o, "clientes", 8), entero(o, "consultas", 120), hilos,
                        Long.parseLong(o.getOrDefault("semilla", "2026")),
                        Paths.get(o.getOrDefault("salida", "resultados/servidor_e2e.txt")))) {
                    System.exit(2);
                }
                break;
            case "benchmark":
                String[] partes = o.getOrDefault("hilos", listaHilos()).split(",");
                int[] lista = new int[partes.length];
                for (int i = 0; i < partes.length; i++) lista[i] = Integer.parseInt(partes[i].trim());
                Benchmark.ejecutar(dir, lista, entero(o, "repeticiones", 3),
                        Paths.get(o.getOrDefault("csv", "resultados/benchmark.csv")));
                break;
            case "demo":
                demo(dir, entero(o, "archivos", 8), entero(o, "mb", 64), hilos);
                break;
            default:
                ayuda();
        }
    }

    /** 1,2,4,... hasta la cantidad de nucleos. */
    private static String listaHilos() {
        StringBuilder sb = new StringBuilder("1");
        for (int h = 2; h <= NUCLEOS; h *= 2) sb.append(',').append(h);
        return sb.toString();
    }

    // ------------------------------------------------------------------ operaciones

    private static void index(Path dir, int hilos) throws Exception {
        Consola.log("INDEX() con %d hilos", hilos);
        Indexador.Resultado r = Indexador.construir(dir, hilos, true);
        Consola.log("INDEX terminado: %,d registros indexados en %,d ms (fase 1: %,d ms, fase 2: %,d ms)",
                r.activos, r.msTotal, r.msFase1, r.msFase2);
    }

    private static void pack(Path dir, int hilos) throws Exception {
        Consola.log("PACK() con %d hilos", hilos);
        Compactador.Resultado r = Compactador.compactar(dir, hilos, false, true);
        Consola.log("PACK terminado: %,d registros eliminados fisicamente, %s recuperados (%s -> %s) en %,d ms",
                r.registrosAntes - r.registrosDespues, Consola.mb(r.bytesAntes - r.bytesDespues),
                Consola.mb(r.bytesAntes), Consola.mb(r.bytesDespues), r.ms);
        Consola.log("Los registros cambiaron de posicion: se reindexa en paralelo.");
        index(dir, hilos);
    }

    private static void purgar(Path dir, int hilos, String estado, String usuario) throws Exception {
        if ((estado == null) == (usuario == null)) {
            throw new IllegalArgumentException("Use --estado CANCEL|FINISH o --usuario NOMBRE");
        }
        Consola.log("PURGAR (eliminacion logica masiva) %s con %d hilos",
                estado != null ? "procesos en estado " + estado.toUpperCase() : "procesos del usuario " + usuario,
                hilos);
        long t0 = System.nanoTime();
        long[] t = Eliminador.purgar(dir, hilos, estado != null ? Formato.codigoEstado(estado) : -1, usuario, true);
        Consola.log("PURGAR terminado: %,d procesos, %,d registros marcados (%s) en %,d ms", t[0], t[1],
                Consola.mb(t[2]), (System.nanoTime() - t0) / 1_000_000);
    }

    private static void servidor(Path dir, int clientes, int consultas, int hilos, long semilla) throws Exception {
        Consola.log("SERVIDOR DE CONSULTAS CONCURRENTES: %d clientes x %d consultas, %d hilos (cola sincronizada)",
                clientes, consultas, hilos);
        ServidorConsultas.Resultado r = ServidorConsultas.ejecutar(dir, clientes, consultas, hilos, semilla);
        for (String l : ServidorConsultas.resumen(r).split("\\R")) Consola.log("%s", l);
        if (!r.correcto()) System.exit(2);
    }

    private static void buscarId(Path dir, long id) throws Exception {
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
            long t0 = System.nanoTime();
            long ubic = idx.buscar(id);
            byte[] reg = ubic >= 0 ? Metadata.leerRegistro(dir, ubic) : null;
            long us = (System.nanoTime() - t0) / 1000;
            Consola.log("BUSCAR id=%d: busqueda binaria con %d lecturas sobre %,d entradas (log2 = %.1f), %,d us", id,
                    idx.sondeos, idx.entradas, Math.log(Math.max(1, idx.entradas)) / Math.log(2), us);
            if (reg == null) {
                Consola.log("  No existe un registro activo con ese id.");
            } else {
                Consola.log("  Referencia del indice -> %s offset %,d", Metadata.nombreDatos(Formato.archivoDe(ubic)),
                        Formato.offsetDe(ubic));
                Consola.log("  %s", Registro.decodificar(reg, 0).describir());
            }
        }
    }

    private static void buscarPid(Path dir, long pid, int max) throws Exception {
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_PID)) {
            long t0 = System.nanoTime();
            ListaLong u = idx.buscarTodos(pid);
            long us = (System.nanoTime() - t0) / 1000;
            Consola.log("BUSCAR pid=%d: %d registros (historial del proceso), %d lecturas del indice sobre %,d entradas, %,d us",
                    pid, u.n, idx.sondeos, idx.entradas, us);
            for (int i = 0; i < u.n; i++) {
                if (i == max - 2 && u.n > max) {
                    Consola.log("  ... (%d registros omitidos) ...", u.n - max + 1);
                    i = u.n - 1; // mostrar siempre el ultimo (resumen PROCESO)
                }
                Consola.log("  %s", Registro.decodificar(Metadata.leerRegistro(dir, u.datos[i]), 0).describir());
            }
        }
    }

    // ------------------------------------------------------------------ demo

    private static void titulo(String t) {
        Consola.log("%n==================== %s ====================", t);
    }

    /** Recorrido completo: generar -> index -> buscar -> purgar -> benchmark -> pack -> verificar -> servidor. */
    private static void demo(Path dir, int archivos, int mb, int hilos) throws Exception {
        titulo("1. GENERAR DATOS DEL CASO REAL");
        Generador.generar(dir, archivos, mb * 1024L * 1024L, hilos, 2026);

        titulo("2. INDEX() PARALELO");
        index(dir, hilos);

        titulo("3. REPOSITORIO DE METADATA");
        Metadata.imprimir(dir, true);

        // Elegir de los datos un proceso finalizado y uno cancelado para las consultas
        long pidFinish = -1, pidCancel = -1, idMuestra = -1;
        CabeceraArchivo cab = CabeceraArchivo.leer(Metadata.rutaDatos(dir, 1));
        try (LectorSecuencial in = new LectorSecuencial(Metadata.rutaDatos(dir, 1), "r", cab.finDatos)) {
            while ((pidFinish < 0 || pidCancel < 0) && in.siguiente()) {
                if (in.buf[in.pos + Formato.OFF_TIPO] != Formato.TIPO_PROCESO) continue;
                long pid = Bytes.getLong(in.buf, in.pos + Formato.OFF_PID);
                if (in.buf[in.pos + Formato.OFF_P_ESTADO] == Formato.FINISH && pidFinish < 0) {
                    pidFinish = pid;
                    idMuestra = Bytes.getLong(in.buf, in.pos + Formato.OFF_ID);
                } else if (in.buf[in.pos + Formato.OFF_P_ESTADO] == Formato.CANCEL && pidCancel < 0) {
                    pidCancel = pid;
                }
            }
        }
        long idLejano = CabeceraArchivo.leer(Metadata.rutaDatos(dir, archivos)).idMax - 7;

        titulo("4. ACCESO DIRECTO POR INDICE (tiempo logaritmico)");
        buscarId(dir, idMuestra);
        buscarId(dir, idLejano);
        buscarPid(dir, pidFinish, 8);

        titulo("5. ELIMINACION LOGICA: purgar procesos CANCEL");
        purgar(dir, hilos, "CANCEL", null);
        Consola.log("%nEl proceso cancelado sigue fisicamente en disco, solo esta marcado:");
        buscarPid(dir, pidCancel, 4);

        titulo("6. BENCHMARK: 1 hilo vs N hilos");
        Benchmark.ejecutar(dir, parsear(listaHilos()), 3, Paths.get("resultados/benchmark.csv"));

        titulo("7. PACK() PARALELO + REINDEXACION PARALELA");
        pack(dir, hilos);

        titulo("8. VERIFICACION DE CONSISTENCIA DATOS <-> INDICES");
        boolean ok = Verificador.verificar(dir, hilos, 2000);

        titulo("9. CONSULTAS DESPUES DE COMPACTAR");
        buscarId(dir, idMuestra);
        Consola.log("");
        buscarPid(dir, pidCancel, 4);
        Consola.log("");

        titulo("10. SERVIDOR DE CONSULTAS CONCURRENTES (cola sincronizada)");
        ServidorConsultas.Resultado srv = ServidorConsultas.ejecutar(dir, 6, 40, hilos, 2026);
        for (String l : ServidorConsultas.resumen(srv).split("\\R")) Consola.log("%s", l);
        ok &= srv.correcto();

        Consola.log("");
        Metadata.imprimir(dir, false);
        Consola.log("%nDEMO %s", ok ? "COMPLETADA CORRECTAMENTE" : "CON ERRORES");
        if (!ok) System.exit(2);
    }

    private static int[] parsear(String lista) {
        String[] p = lista.split(",");
        int[] r = new int[p.length];
        for (int i = 0; i < p.length; i++) r[i] = Integer.parseInt(p[i]);
        return r;
    }

    // ------------------------------------------------------------------ menu

    private static void menu() {
        Scanner sc = new Scanner(System.in);
        Map<String, String> base = new HashMap<>();
        while (true) {
            System.out.println();
            System.out.println("===== LSDFMS - Bitacora de procesos Time Sharing =====");
            System.out.println(" 1. Generar datos            6. Purgar procesos por estado (eliminacion logica)");
            System.out.println(" 2. INDEX() paralelo         7. PACK() paralelo + reindexacion");
            System.out.println(" 3. Ver metadata             8. Verificar indices");
            System.out.println(" 4. Buscar por id            9. Benchmark 1..N hilos");
            System.out.println(" 5. Buscar por pid          10. Eliminar un proceso por pid");
            System.out.println("11. Demo completa           12. Servidor de consultas concurrentes");
            System.out.println("13. Prueba E2E completa      0. Salir");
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
                        o.put("id", leer(sc, "id", "10000000001"));
                        ejecutar("buscar", o);
                        break;
                    case "5":
                        o.put("pid", leer(sc, "pid", "100000001"));
                        ejecutar("buscar", o);
                        break;
                    case "6":
                        o.put("estado", leer(sc, "Estado (CANCEL/FINISH)", "CANCEL"));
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
                        o.put("pid", leer(sc, "pid", "100000001"));
                        ejecutar("eliminar", o);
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
        System.out.println("Uso: java -cp out lsdfms.Main <comando> [opciones]   (sin argumentos abre el menu)");
        System.out.println("  generar   --archivos 8 --mb 64 [--hilos N] [--semilla 2026]   genera F001..Fn");
        System.out.println("  index     [--hilos N]                    INDEX(): construye los indices en paralelo");
        System.out.println("  buscar    --id N | --pid N               acceso directo mediante el indice");
        System.out.println("  eliminar  --id N | --pid N               eliminacion logica puntual");
        System.out.println("  purgar    --estado CANCEL | --usuario U  eliminacion logica masiva en paralelo");
        System.out.println("  pack      [--hilos N]                    PACK(): compacta y reindexa en paralelo");
        System.out.println("  verificar [--paso 2000]                  comprueba datos <-> indices");
        System.out.println("  servidor  [--clientes 8] [--consultas 120]  servidor de consultas concurrentes");
        System.out.println("  e2e       [--archivos 5 --mb 16]         prueba extrema a extremo; escribe");
        System.out.println("                                          resultados/servidor_e2e.txt");
        System.out.println("  benchmark [--hilos 1,2,4,8] [--repeticiones 3]  mide speedup de INDEX y PACK");
        System.out.println("  meta      [--esquema]                    muestra el repositorio de metadata");
        System.out.println("  demo      [--archivos 8 --mb 64]         recorrido completo");
        System.out.println("Opcion comun: --dir datos   (carpeta del LSDFMS)");
    }
}
