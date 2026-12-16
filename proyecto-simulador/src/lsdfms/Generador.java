package lsdfms;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Genera los datos del caso real: la bitacora de contabilidad de procesos de
 * un centro de computo de tiempo compartido (time sharing).
 *
 * Cada archivo Fk es la bitacora de un servidor. Los registros NO son
 * aleatorios sueltos: salen de simular la planificacion por turnos
 * (misma logica del Simulador de Time Sharing del curso). Por cada proceso:
 *   EVENTO ADMITIDO -> TURNO, TURNO, ... (con EVENTO WAIT / REACTIVADO)
 *   -> EVENTO FINISH o CANCEL -> PROCESO (resumen contable final)
 *
 * Los archivos se generan en paralelo (un hilo por archivo).
 */
final class Generador {
    private Generador() {}

    private static final int MULTIPROGRAMACION = 40; // procesos simultaneos por servidor
    private static final long INICIO =
            OffsetDateTime.of(2026, 3, 2, 8, 0, 0, 0, ZoneOffset.ofHours(-5)).toInstant().toEpochMilli();

    private static final String[] APELLIDOS = {"quispe", "mamani", "flores", "rojas", "garcia", "morales", "huaman",
        "vargas", "castillo", "ramos", "torres", "mendoza", "chavez", "espinoza", "gutierrez", "salazar", "paredes",
        "navarro", "cardenas", "aguilar"};
    private static final String INICIALES = "abcdefghjklmnoprstv";

    /** Programa y plantilla de comando; cada # se reemplaza por un numero. */
    private static final String[][] COMANDOS = {
        {"javac", "javac -encoding UTF-8 -d out src/laboratorio#/Main.java"},
        {"java", "java -Xmx#m -cp out simulador.Main --procesos #"},
        {"python", "python entrenar_modelo.py --epochs # --lote #"},
        {"gcc", "gcc -O2 -pthread matriz_#.c -o matriz_#"},
        {"mpirun", "mpirun -np # ./integral_montecarlo --muestras #000000"},
        {"matlab", "matlab -batch simulacion_cauce_rimac_#"},
        {"psql", "psql -d academico -f consulta_notas_#.sql"},
        {"pdflatex", "pdflatex informe_laboratorio_#.tex"},
        {"octave", "octave --eval resolver_sistema(#)"},
        {"make", "make -j# all"},
        {"Rscript", "Rscript regresion_ventas_#.R"},
        {"blender", "blender -b escena_#.blend -f #"},
    };

    private static final class Proc {
        long pid;
        String usuario, nombre, comando;
        int memoriaKb, cuota, total, restante, cpu, turnos, turnoCancel;
        byte prioridad;
        boolean enEspera;
        long inicioEspera;
    }

    static void generar(Path dir, int archivos, long bytesPorArchivo, int hilos, long semilla) throws Exception {
        Files.createDirectories(dir);
        limpiar(dir);
        Consola.log("GENERAR: %d archivos de %s en '%s' con %d hilos (semilla %d)", archivos,
                Consola.mb(bytesPorArchivo), dir, hilos, semilla);
        long t0 = System.nanoTime();
        List<PoolHilos.Tarea> tareas = new ArrayList<>();
        for (int n = 1; n <= archivos; n++) {
            final int num = n;
            tareas.add(() -> generarArchivo(dir, num, bytesPorArchivo, semilla));
        }
        PoolHilos.ejecutar("gen", hilos, tareas);
        Metadata.Catalogo c = Metadata.actualizar(dir, archivos, "GENERAR");
        Consola.log("GENERAR terminado: %,d registros, %s en %,d ms", c.totalRegistros(),
                Consola.mb(c.tamanoDatos()), (System.nanoTime() - t0) / 1_000_000);
    }

    /** Borra datos, indices y temporales de una generacion anterior. */
    private static void limpiar(Path dir) throws IOException {
        try (var lista = Files.list(dir)) {
            for (Path p : (Iterable<Path>) lista::iterator) {
                String n = p.getFileName().toString();
                if (n.endsWith(".dat") || n.endsWith(".idx") || n.endsWith(".tmp") || n.equals(Metadata.ARCHIVO)) {
                    Files.delete(p);
                }
            }
        }
    }

    private static void generarArchivo(Path dir, int num, long objetivo, long semilla) throws IOException {
        long t0 = System.nanoTime();
        Random rnd = new Random(semilla * 1_000_003L + num);
        byte[] r = new byte[2048];
        long baseId = num * 10_000_000_000L;
        long basePid = num * 100_000_000L;
        long seq = 0, nProc = 0, reloj = INICIO;
        ArrayDeque<Proc> cola = new ArrayDeque<>();
        boolean cerrando = false;
        CabeceraArchivo cab = new CabeceraArchivo();
        cab.numArchivo = num;

        try (EscritorBloques out = new EscritorBloques(Metadata.rutaDatos(dir, num), Formato.TAM_CABECERA)) {
            while (true) {
                // Admision: mantener el nivel de multiprogramacion
                while (!cerrando && cola.size() < MULTIPROGRAMACION) {
                    Proc p = nuevoProceso(rnd, basePid + (++nProc));
                    cola.add(p);
                    seq = evento(out, r, baseId, seq, p.pid, reloj, Formato.EV_ADMITIDO,
                            "Admitido en memoria: " + p.memoriaKb + " KB, particion " + rnd.nextInt(64)
                            + ", usuario " + p.usuario);
                }
                Proc p = cola.poll();
                if (p == null) break;

                if (p.enEspera) {
                    p.enEspera = false;
                    seq = evento(out, r, baseId, seq, p.pid, reloj, Formato.EV_REACTIVADO,
                            "Reactivado tras " + (reloj - p.inicioEspera) + " ms en espera");
                }

                // Turno de CPU
                int q = Math.min(p.cuota, p.restante);
                reloj += q + 1 + rnd.nextInt(3); // +cambio de contexto
                p.restante -= q;
                p.cpu += q;
                p.turnos++;
                byte despues;
                if (p.restante == 0) despues = Formato.FINISH;
                else if (p.turnos == p.turnoCancel) despues = Formato.CANCEL;
                else if (rnd.nextInt(100) < 8) despues = Formato.WAIT;
                else despues = Formato.READY;

                comun(r, Formato.TIPO_TURNO, baseId + (++seq), p.pid, reloj);
                Bytes.putInt(r, 30, p.turnos);
                Bytes.putInt(r, 34, q);
                Bytes.putInt(r, 38, p.restante);
                r[42] = despues;
                cerrar(out, r, 43);

                switch (despues) {
                    case Formato.FINISH:
                        seq = evento(out, r, baseId, seq, p.pid, reloj, Formato.EV_FINISH,
                                "Finalizado con codigo de salida 0 tras " + p.turnos + " turnos");
                        seq = resumen(out, r, baseId, seq, p, reloj, Formato.FINISH);
                        break;
                    case Formato.CANCEL:
                        seq = evento(out, r, baseId, seq, p.pid, reloj, Formato.EV_CANCEL, motivoCancel(rnd, p));
                        seq = resumen(out, r, baseId, seq, p, reloj, Formato.CANCEL);
                        break;
                    case Formato.WAIT:
                        p.enEspera = true;
                        p.inicioEspera = reloj;
                        seq = evento(out, r, baseId, seq, p.pid, reloj, Formato.EV_WAIT, motivoWait(rnd, p));
                        cola.add(p);
                        break;
                    default:
                        cola.add(p);
                }
                if (out.posicion() >= objetivo) cerrando = true; // no admitir mas; dejar terminar a los actuales
            }
            cab.totalRegistros = seq;
            cab.finDatos = out.posicion();
            cab.idMin = baseId + 1;
            cab.idMax = baseId + seq;
            out.escribirEn(0, cab.codificar());
        }
        Consola.hilo("%s generado: %,d registros de %,d procesos, %s, %,d ms", Metadata.nombreDatos(num), seq, nProc,
                Consola.mb(cab.finDatos), (System.nanoTime() - t0) / 1_000_000);
    }

    private static Proc nuevoProceso(Random rnd, long pid) {
        Proc p = new Proc();
        p.pid = pid;
        p.usuario = INICIALES.charAt(rnd.nextInt(INICIALES.length())) + APELLIDOS[rnd.nextInt(APELLIDOS.length)];
        String[] c = COMANDOS[rnd.nextInt(COMANDOS.length)];
        p.nombre = c[0];
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < c[1].length(); i++) {
            char ch = c[1].charAt(i);
            if (ch == '#') sb.append(1 + rnd.nextInt(512)); else sb.append(ch);
        }
        p.comando = sb.toString();
        p.memoriaKb = 64 << rnd.nextInt(13);            // 64 KB .. 256 MB
        p.prioridad = (byte) (1 + rnd.nextInt(3));
        p.cuota = p.prioridad * 60;                     // cuota por prioridad
        double u = rnd.nextDouble();
        p.total = 200 + (int) (u * u * 12000);          // muchos procesos cortos, pocos largos
        p.restante = p.total;
        int turnosEstimados = (p.total + p.cuota - 1) / p.cuota;
        p.turnoCancel = (turnosEstimados > 1 && rnd.nextInt(100) < 18) ? 1 + rnd.nextInt(turnosEstimados - 1) : -1;
        return p;
    }

    private static String motivoWait(Random rnd, Proc p) {
        int n = rnd.nextInt(1000);
        switch (rnd.nextInt(4)) {
            case 0: return "Bloqueado por E/S: lectura de /home/" + p.usuario + "/datos/lote_" + n + ".csv";
            case 1: return "Bloqueado: espera de respuesta de red (socket " + n + ")";
            case 2: return "Bloqueado por E/S: escritura en /tmp/salida_" + n + ".bin";
            default: return "Bloqueado: esperando entrada del terminal tty" + (n % 32);
        }
    }

    private static String motivoCancel(Random rnd, Proc p) {
        switch (rnd.nextInt(4)) {
            case 0: return "Cancelado por el usuario " + p.usuario + " (SIGINT)";
            case 1: return "Cancelado por el sistema: excedio el limite de memoria (" + p.memoriaKb + " KB)";
            case 2: return "Cancelado por el administrador: mantenimiento del servidor";
            default: return "Cancelado por el sistema: tiempo maximo de CPU excedido";
        }
    }

    private static void comun(byte[] r, byte tipo, long id, long pid, long ts) {
        r[Formato.OFF_TIPO] = tipo;
        r[Formato.OFF_MARCA] = Formato.ACTIVO;
        Bytes.putLong(r, Formato.OFF_ID, id);
        Bytes.putLong(r, Formato.OFF_PID, pid);
        Bytes.putLong(r, Formato.OFF_TS, ts);
    }

    private static void cerrar(EscritorBloques out, byte[] r, int len) throws IOException {
        Bytes.putInt(r, Formato.OFF_LEN, len);
        out.escribir(r, 0, len);
    }

    private static long evento(EscritorBloques out, byte[] r, long baseId, long seq, long pid, long ts, byte tipoEvento,
            String mensaje) throws IOException {
        comun(r, Formato.TIPO_EVENTO, baseId + (++seq), pid, ts);
        r[30] = tipoEvento;
        int fin = Bytes.putCadena(r, 31, mensaje);
        cerrar(out, r, fin);
        return seq;
    }

    private static long resumen(EscritorBloques out, byte[] r, long baseId, long seq, Proc p, long ts, byte estado)
            throws IOException {
        comun(r, Formato.TIPO_PROCESO, baseId + (++seq), p.pid, ts);
        Bytes.putInt(r, 30, p.memoriaKb);
        r[34] = p.prioridad;
        Bytes.putInt(r, 35, p.cuota);
        Bytes.putInt(r, 39, p.total);
        Bytes.putInt(r, 43, p.cpu);
        Bytes.putInt(r, 47, p.turnos);
        r[Formato.OFF_P_ESTADO] = estado;
        int q = Bytes.putCadena(r, Formato.OFF_P_USUARIO, p.usuario);
        q = Bytes.putCadena(r, q, p.nombre);
        q = Bytes.putCadena(r, q, p.comando);
        cerrar(out, r, q);
        return seq;
    }
}
