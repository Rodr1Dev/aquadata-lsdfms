package lsdfms;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Scanner;
import java.util.concurrent.CountDownLatch;

/**
 * AquaData LSDFMS - Gestion de archivos de datos a gran escala aplicada a la
 * calidad del agua del rio Rimac. Punto de entrada: linea de comandos, menu
 * interactivo o servidor web.
 *
 *   java -cp out lsdfms.Main                         (menu interactivo)
 *   java -cp out lsdfms.Main demo                    (recorrido completo)
 *   java -cp out lsdfms.Main servidor-web            (interfaz web + API)
 *   java -cp out lsdfms.Main <comando> [--opcion valor ...]
 */
public final class Main {
    private static final int NUCLEOS = Math.max(1, Runtime.getRuntime().availableProcessors());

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
        Map<String, String> o = new LinkedHashMap<>();
        for (int i = 1; i < args.length; i++) {
            if (!args[i].startsWith("--")) throw new IllegalArgumentException("Opcion invalida: " + args[i]);
            String clave = args[i].substring(2);
            String valor = (i + 1 < args.length && !args[i + 1].startsWith("--")) ? args[++i] : "true";
            o.put(clave, valor);
        }
        return o;
    }

    private static Path dir(Map<String, String> o) {
        return Paths.get(o.getOrDefault("dir", "datos"));
    }

    private static Path resultados(Map<String, String> o) {
        return Paths.get(o.getOrDefault("resultados", "resultados"));
    }

    private static void ejecutar(String comando, Map<String, String> o) throws Exception {
        Path dir = dir(o);
        Path res = resultados(o);
        switch (comando) {
            case "generar": {
                Map<String, String> p = new LinkedHashMap<>();
                p.put("archivos", o.getOrDefault("archivos", "5"));
                p.put("mb", o.getOrDefault("mb", "16"));
                p.put("semilla", o.getOrDefault("semilla", "2026"));
                if (o.containsKey("hilos")) p.put("hilos", o.get("hilos"));
                MotorOperaciones.ejecutarRegistrado(dir, res, "generar", p, NUCLEOS);
                break;
            }
            case "index": {
                Map<String, String> p = new LinkedHashMap<>();
                if (o.containsKey("hilos")) p.put("hilos", o.get("hilos"));
                MotorOperaciones.ejecutarRegistrado(dir, res, "index", p, NUCLEOS);
                break;
            }
            case "pack": {
                Map<String, String> p = new LinkedHashMap<>();
                if (o.containsKey("hilos")) p.put("hilos", o.get("hilos"));
                if (o.containsKey("fallo")) p.put("fallo", o.get("fallo"));
                MotorOperaciones.ejecutarRegistrado(dir, res, "pack", p, NUCLEOS);
                break;
            }
            case "purgar": {
                Map<String, String> p = new LinkedHashMap<>();
                String criterio = null, valor = null;
                for (String c : new String[] {"parametro", "estacion", "nivel", "antes"}) {
                    if (o.containsKey(c)) {
                        if (criterio != null) throw new IllegalArgumentException("Use un solo criterio de purga");
                        criterio = c;
                        valor = o.get(c);
                    }
                }
                if (criterio == null) throw new IllegalArgumentException("Use --parametro P, --estacion E, --nivel N o --antes FECHA");
                p.put("criterio", criterio);
                p.put("valor", valor);
                if (o.containsKey("hilos")) p.put("hilos", o.get("hilos"));
                MotorOperaciones.ejecutarRegistrado(dir, res, "purgar", p, NUCLEOS);
                break;
            }
            case "verificar": {
                Map<String, String> p = new LinkedHashMap<>();
                if (o.containsKey("hilos")) p.put("hilos", o.get("hilos"));
                if (o.containsKey("paso")) p.put("paso", o.get("paso"));
                MotorOperaciones.Resultado r = MotorOperaciones.ejecutarRegistrado(dir, res, "verificar", p, NUCLEOS);
                if (!r.ok) System.exit(2);
                break;
            }
            case "recuperar": {
                Map<String, String> p = new LinkedHashMap<>();
                if (o.containsKey("hilos")) p.put("hilos", o.get("hilos"));
                MotorOperaciones.ejecutarRegistrado(dir, res, "recuperar", p, NUCLEOS);
                break;
            }
            case "benchmark": {
                Map<String, String> p = new LinkedHashMap<>();
                p.put("hilos", o.getOrDefault("hilos", listaHilos()));
                p.put("repeticiones", o.getOrDefault("repeticiones", "3"));
                MotorOperaciones.ejecutarRegistrado(dir, res, "benchmark", p, NUCLEOS);
                break;
            }
            case "buscar":
                buscar(dir, o);
                break;
            case "eliminar": {
                int n;
                if (o.containsKey("id")) n = Eliminador.eliminarPorId(dir, Long.parseLong(o.get("id")));
                else if (o.containsKey("estacion")) n = Eliminador.eliminarPorEstacion(dir, Long.parseLong(o.get("estacion")));
                else throw new IllegalArgumentException("Use --id N o --estacion E");
                Consola.log("ELIMINAR: %d registro(s) marcados como eliminados (eliminacion logica)", n);
                break;
            }
            case "meta":
                Metadata.imprimir(dir, o.containsKey("esquema"));
                break;
            case "servidor": {
                int clientes = MotorOperaciones.entero(o, "clientes", 8);
                int consultas = MotorOperaciones.entero(o, "consultas", 120);
                int hilos = MotorOperaciones.entero(o, "hilos", Math.min(NUCLEOS, 16));
                long semilla = MotorOperaciones.largo(o, "semilla", 2026);
                Consola.log("SERVIDOR DE CONSULTAS CONCURRENTES: %d clientes x %d consultas, %d hilos (cola sincronizada)",
                        clientes, consultas, hilos);
                ServidorConsultas.Resultado r = ServidorConsultas.ejecutar(dir, clientes, consultas, hilos, semilla);
                for (String l : ServidorConsultas.resumen(r).split("\\R")) Consola.log("%s", l);
                if (!r.correcto()) System.exit(2);
                break;
            }
            case "servidor-web": {
                int puerto = MotorOperaciones.entero(o, "puerto", 8080);
                String host = o.getOrDefault("host", "127.0.0.1");
                Path web = Paths.get(o.getOrDefault("web", "web"));
                ServidorWeb.iniciar(dir, res, web, host, puerto);
                Consola.log("Presione Ctrl+C para detener el servidor web.");
                new CountDownLatch(1).await();
                break;
            }
            case "e2e": {
                int archivos = MotorOperaciones.entero(o, "archivos", 5);
                int mb = MotorOperaciones.entero(o, "mb", 16);
                int clientes = MotorOperaciones.entero(o, "clientes", 8);
                int consultas = MotorOperaciones.entero(o, "consultas", 120);
                int hilos = MotorOperaciones.entero(o, "hilos", NUCLEOS);
                long semilla = MotorOperaciones.largo(o, "semilla", 2026);
                Path salida = Paths.get(o.getOrDefault("salida", "resultados/e2e_aquadata.txt"));
                boolean ok = PruebaE2E.ejecutar(dir, archivos, mb, clientes, consultas, hilos, semilla, salida);
                if (!ok) System.exit(2);
                break;
            }
            case "demo":
                demo(dir, res, o);
                break;
            case "ayuda":
            case "help":
            default:
                ayuda();
        }
    }

    /** 1, 2, 4, ... hasta la cantidad de nucleos (maximo 16). */
    private static String listaHilos() {
        StringBuilder sb = new StringBuilder("1");
        for (int h = 2; h <= Math.min(16, NUCLEOS); h *= 2) sb.append(',').append(h);
        return sb.toString();
    }

    // ------------------------------------------------------------------ busqueda CLI

    private static void buscar(Path dir, Map<String, String> o) throws Exception {
        int limite = MotorOperaciones.entero(o, "limite", 10);
        if (limite < 1) throw new IllegalArgumentException("limite debe ser >= 1");
        if (o.containsKey("id")) {
            long clave = Long.parseLong(o.get("id"));
            try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
                long t0 = System.nanoTime();
                long ubic = idx.buscar(clave);
                long us = (System.nanoTime() - t0) / 1000;
                Consola.log("BUSCAR id=%d: busqueda binaria con %d lecturas sobre %,d entradas (log2 = %.1f), %,d us",
                        clave, idx.sondeos, idx.entradas, Math.log(Math.max(2, idx.entradas)) / Math.log(2), us);
                if (ubic < 0) {
                    Consola.log("  No existe un registro activo con ese id.");
                    return;
                }
                byte[] reg = Metadata.leerRegistro(dir, ubic);
                if (reg[Formato.OFF_MARCA] != Formato.ACTIVO) {
                    Consola.log("  El registro esta marcado como ELIMINADO LOGICAMENTE (pendiente de PACK).");
                }
                Consola.log("  Referencia del indice -> %s offset %,d", Metadata.nombreDatos(Formato.archivoDe(ubic)),
                        Formato.offsetDe(ubic));
                Consola.log("  %s", Registro.decodificar(reg, 0).describir());
            }
            return;
        }
        int campo = -1;
        long clave = 0;
        for (int c = 1; c < Formato.CAMPOS.length; c++) {
            if (o.containsKey(Formato.CAMPOS[c])) {
                campo = c;
                if (c != Formato.CAMPO_FECHA) clave = Long.parseLong(o.get(Formato.CAMPOS[c]));
                break;
            }
        }
        if (campo < 0) {
            throw new IllegalArgumentException("Use --id N, --estacion E, --parametro P, --cuenca C o --fecha [--desde .. --hasta ..]");
        }
        try (Indice idx = Indice.abrir(dir, campo)) {
            long t0 = System.nanoTime();
            if (campo == Formato.CAMPO_FECHA) {
                long desde = o.containsKey("desde") ? Fechas.parseInstante(o.get("desde")) : 0L;
                long hasta = o.containsKey("hasta") ? Fechas.parseFin(o.get("hasta")) : Long.MAX_VALUE;
                Indice.ResultadoRango rr = idx.buscarRango(desde, hasta, limite);
                long us = (System.nanoTime() - t0) / 1000;
                int mostrados = 0, omitidos = 0;
                for (int i = 0; i < rr.ubicaciones.n; i++) {
                    byte[] reg = Metadata.leerRegistro(dir, rr.ubicaciones.datos[i]);
                    if (reg[Formato.OFF_MARCA] != Formato.ACTIVO) {
                        omitidos++;
                        continue;
                    }
                    Consola.log("  %s", Registro.decodificar(reg, 0).describir());
                    mostrados++;
                }
                Consola.log("BUSCAR fecha=[%s .. %s]: %d resultado(s) activo(s)%s, %d lecturas del indice sobre %,d entradas, %,d us",
                        desde == 0 ? "inicio" : Fechas.formatear(desde),
                        hasta == Long.MAX_VALUE ? "fin" : Fechas.formatear(hasta), mostrados,
                        (omitidos > 0 ? " (" + omitidos + " eliminado(s) omitido(s))" : ""), idx.sondeos, idx.entradas, us);
            } else {
                Indice.ResultadoClave rc = idx.buscarConLimite(clave, limite);
                long us = (System.nanoTime() - t0) / 1000;
                int mostrados = 0, omitidos = 0;
                for (int i = 0; i < rc.ubicaciones.n; i++) {
                    byte[] reg = Metadata.leerRegistro(dir, rc.ubicaciones.datos[i]);
                    if (reg[Formato.OFF_MARCA] != Formato.ACTIVO) {
                        omitidos++;
                        continue;
                    }
                    Consola.log("  %s", Registro.decodificar(reg, 0).describir());
                    mostrados++;
                }
                Consola.log("BUSCAR %s=%d: total %,d coincidencia(s) en indice, %d mostrada(s)%s, %d lecturas sobre %,d entradas, %,d us",
                        Formato.CAMPOS[campo], clave, rc.total, mostrados,
                        (omitidos > 0 ? " (" + omitidos + " eliminado(s) omitido(s))" : ""), idx.sondeos, idx.entradas, us);
            }
        }
    }

    // ------------------------------------------------------------------ demo

    private static void titulo(String t) {
        Consola.log("%n==================== %s ====================", t);
    }

    /** Recorrido completo: generar -> index -> meta -> buscar -> purgar -> pack -> verificar -> servidor. */
    private static void demo(Path dir, Path res, Map<String, String> o) throws Exception {
        String archivos = o.getOrDefault("archivos", "5");
        String mb = o.getOrDefault("mb", "16");
        String hilos = o.getOrDefault("hilos", String.valueOf(NUCLEOS));

        titulo("1. GENERAR DATOS DEL CASO REAL (AquaData - calidad de agua Rimac)");
        Map<String, String> p = new LinkedHashMap<>();
        p.put("archivos", archivos);
        p.put("mb", mb);
        p.put("hilos", hilos);
        MotorOperaciones.ejecutarRegistrado(dir, res, "generar", p, NUCLEOS);

        titulo("2. INDEX() PARALELO (5 indices: id, estacion, parametro, fecha, cuenca)");
        p = new LinkedHashMap<>();
        p.put("hilos", hilos);
        MotorOperaciones.ejecutarRegistrado(dir, res, "index", p, NUCLEOS);

        titulo("3. REPOSITORIO DE METADATA");
        Metadata.imprimir(dir, true);

        titulo("4. ACCESO DIRECTO POR INDICE (tiempo logaritmico)");
        long idMuestra = -1;
        for (int num : Metadata.descubrirArchivos(dir)) {
            Path ruta = Metadata.rutaDatos(dir, num);
            CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
            try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
                byte[] b = in.buf;
                while (in.siguiente()) {
                    if (b[in.pos + Formato.OFF_MARCA] == Formato.ACTIVO && b[in.pos + Formato.OFF_TIPO] == Formato.TIPO_MEDICION) {
                        idMuestra = Bytes.getLong(b, in.pos + Formato.OFF_ID);
                        break;
                    }
                }
            }
            if (idMuestra > 0) break;
        }
        Map<String, String> q = new LinkedHashMap<>();
        q.put("id", String.valueOf(idMuestra));
        buscar(dir, q);
        q = new LinkedHashMap<>();
        q.put("parametro", "2");
        q.put("limite", "2");
        buscar(dir, q);

        titulo("5. ELIMINACION LOGICA MASIVA (purgar parametro=7 Plomo)");
        p = new LinkedHashMap<>();
        p.put("criterio", "parametro");
        p.put("valor", "7");
        p.put("hilos", hilos);
        MotorOperaciones.ejecutarRegistrado(dir, res, "purgar", p, NUCLEOS);

        titulo("6. PACK() PARALELO + REINDEXACION PARALELA");
        p = new LinkedHashMap<>();
        p.put("hilos", hilos);
        MotorOperaciones.ejecutarRegistrado(dir, res, "pack", p, NUCLEOS);

        titulo("7. VERIFICACION DE CONSISTENCIA DATOS <-> 5 INDICES");
        p = new LinkedHashMap<>();
        p.put("hilos", hilos);
        MotorOperaciones.Resultado v = MotorOperaciones.ejecutarRegistrado(dir, res, "verificar", p, NUCLEOS);
        Consola.log("%nDEMO %s", v.ok ? "COMPLETADA CORRECTAMENTE" : "CON ERRORES");
        if (!v.ok) System.exit(2);
    }

    // ------------------------------------------------------------------ menu

    private static void menu() {
        Scanner sc = new Scanner(System.in);
        while (true) {
            System.out.println();
            System.out.println("===== AquaData LSDFMS - Calidad del agua del rio Rimac =====");
            System.out.println(" 1. Generar datos            6. Purgar (eliminacion logica masiva)");
            System.out.println(" 2. INDEX() paralelo         7. PACK() paralelo + reindexacion");
            System.out.println(" 3. Ver metadata             8. Verificar indices");
            System.out.println(" 4. Buscar registro          9. Benchmark 1..N hilos");
            System.out.println(" 5. Eliminar por id/estacion 10. Recuperar repositorio");
            System.out.println("11. Demo completa           12. Servidor de consultas concurrentes");
            System.out.println("13. Prueba E2E completa     14. Servidor web (interfaz + API)");
            System.out.println(" 0. Salir");
            System.out.print("Opcion: ");
            if (!sc.hasNextLine()) return;
            String op = sc.nextLine().trim();
            Map<String, String> o = new HashMap<>();
            try {
                switch (op) {
                    case "1":
                        o.put("archivos", leer(sc, "Cantidad de archivos", "5"));
                        o.put("mb", leer(sc, "MB por archivo", "16"));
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
                        System.out.print("Campo (id/estacion/parametro/cuenca/fecha): ");
                        String campo = sc.hasNextLine() ? sc.nextLine().trim() : "id";
                        if (campo.equals("fecha")) {
                            o.put("fecha", "true");
                            o.put("desde", leer(sc, "Desde (YYYY-MM-DD)", "2025-03-01"));
                            o.put("hasta", leer(sc, "Hasta (YYYY-MM-DD)", "2025-03-31"));
                        } else {
                            o.put(campo.isEmpty() ? "id" : campo, leer(sc, "Clave", "10000000001"));
                        }
                        ejecutar("buscar", o);
                        break;
                    case "5":
                        System.out.print("Eliminar por (id/estacion): ");
                        String tipo = sc.hasNextLine() ? sc.nextLine().trim() : "id";
                        o.put(tipo.equals("estacion") ? "estacion" : "id", leer(sc, "Clave", "10000000001"));
                        ejecutar("eliminar", o);
                        break;
                    case "6":
                        o.put("parametro", leer(sc, "Parametro a purgar (1..11)", "7"));
                        o.put("hilos", leer(sc, "Hilos", String.valueOf(NUCLEOS)));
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
                        ejecutar("servidor-web", o);
                        return;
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
        System.out.println("  generar   --archivos 5 --mb 16 [--semilla 2026] [--hilos N]   genera F001..Fn (AquaData)");
        System.out.println("  index     [--hilos N]                    INDEX(): construye los 5 indices en paralelo");
        System.out.println("  buscar    --id N | --estacion E | --parametro P | --cuenca C | --fecha [--desde F] [--hasta F] [--limite N]");
        System.out.println("  eliminar  --id N | --estacion E         eliminacion logica puntual");
        System.out.println("  purgar    --parametro P | --estacion E | --nivel N | --antes FECHA [--hilos N]  eliminacion logica masiva");
        System.out.println("  pack      [--hilos N] [--fallo pre|mid] PACK(): compacta, recupera journal y reindexa en paralelo");
        System.out.println("  verificar [--paso 2000] [--hilos N]      comprueba catalogo, datos y los 5 indices");
        System.out.println("  recuperar [--hilos N]                    completa PACK pendiente, limpia temporales y reindexa");
        System.out.println("  servidor  [--clientes 8] [--consultas 120] [--hilos N]   servidor de consultas concurrentes");
        System.out.println("  servidor-web [--puerto 8080] [--host 127.0.0.1] [--web web]  interfaz web + API HTTP");
        System.out.println("  e2e       [--archivos 5] [--mb 16] [--hilos N] [--salida resultados/e2e_aquadata.txt]");
        System.out.println("  benchmark [--hilos 1,2,4,8] [--repeticiones 3]  mide speedup de INDEX y PACK");
        System.out.println("  meta      [--esquema]                    muestra el repositorio de metadata");
        System.out.println("  demo      [--archivos 5] [--mb 16]       recorrido completo");
        System.out.println("Opciones comunes: --dir datos   --resultados resultados");
    }
}
