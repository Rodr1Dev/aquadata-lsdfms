package lsdfms;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Servidor de consultas concurrentes del LSDFMS (el esquema mostrado en clase).
 *
 * Varios clientes envian solicitudes de busqueda (por id o por pid) a una
 * ColaSincronizada. Cada hilo servidor toma una solicitud, resuelve la
 * consulta con acceso directo al indice (busqueda binaria en disco) y deja la
 * respuesta en el buzon del cliente que la pidio. Las respuestas de un mismo
 * cliente pueden llegar en un orden distinto al de envio, tal como explico el
 * profesor: no es necesario responder en el mismo orden de llegada.
 *
 * La verificacion de cada respuesta es INDEPENDIENTE del indice: se lee el
 * registro apuntado directamente del archivo de datos y se comprueba que su
 * clave coincida con la consultada y que siga activo.
 */
final class ServidorConsultas {
    private ServidorConsultas() {}

    // Tipos de solicitud
    private static final byte ID_EN_RANGO = 1; // id dentro del rango de un archivo
    private static final byte ID_FUERA = 2;    // id que no existe (por construccion)
    private static final byte PID_MUESTRA = 3; // pid tomado de un registro activo real
    private static final byte PID_FUERA = 4;   // pid que no existe (por construccion)

    /** Una peticion enviada por un cliente. */
    static final class Solicitud {
        final int cliente;
        final int numero;
        final byte tipo;
        final long clave;
        long enviadaNs;

        Solicitud(int cliente, int numero, byte tipo, long clave) {
            this.cliente = cliente;
            this.numero = numero;
            this.tipo = tipo;
            this.clave = clave;
        }

        boolean porPid() {
            return tipo == PID_MUESTRA || tipo == PID_FUERA;
        }
    }

    /** Una respuesta depositada en el buzon del cliente. */
    static final class Respuesta {
        final Solicitud solicitud;
        final ListaLong ubicaciones;
        final long microsServidor;
        final long enviadaNs;

        Respuesta(Solicitud solicitud, ListaLong ubicaciones, long microsServidor) {
            this.solicitud = solicitud;
            this.ubicaciones = ubicaciones;
            this.microsServidor = microsServidor;
            this.enviadaNs = solicitud.enviadaNs;
        }
    }

    /** Resultado de una corrida del servidor, con sus contadores de verificacion. */
    static final class Resultado {
        int clientes, hilos, consultasPorCliente;
        long enviadas, recibidas, errores, fueraDeOrden;
        long idEnRango, idAciertos, pidHistoriales, pidReferencias;
        long microsServidorSuma, microsServidorMax;
        long idaVueltaSuma, idaVueltaMax;
        long msTotal;
        private final List<String> erroresDetalle = new ArrayList<>();

        void anotarError(String mensaje) {
            if (erroresDetalle.size() < 10) erroresDetalle.add(mensaje);
        }

        double aciertosId() {
            return idEnRango == 0 ? 0 : (double) idAciertos / idEnRango;
        }

        boolean correcto() {
            return errores == 0
                    && recibidas == enviadas
                    && idEnRango > 0
                    && aciertosId() >= 0.70;
        }
    }

    /** Contexto obtenido por un barrido secuencial, independiente de los indices. */
    private static final class Contexto {
        Metadata.Catalogo cat;
        long idMax, pidMax;
        final ListaLong pids = new ListaLong();
    }

    /** Barrera propia (synchronized / wait / notifyAll) entre clientes y el cierre de la cola. */
    private static final class Envios {
        int clientesListos;
    }

    /** Ejecuta el servidor y verifica todas las respuestas. */
    static Resultado ejecutar(Path dir, int clientes, int consultas, int hilos, long semilla) throws Exception {
        long t0 = System.nanoTime();
        final Resultado res = new Resultado();
        res.clientes = clientes;
        res.consultasPorCliente = consultas;
        res.hilos = hilos;

        final Contexto ctx = contexto(dir);
        final ColaSincronizada<Solicitud> entrada = new ColaSincronizada<>();
        final Envios envios = new Envios();
        @SuppressWarnings("unchecked")
        final ColaSincronizada<Respuesta>[] buzones = new ColaSincronizada[clientes];
        for (int c = 0; c < clientes; c++) buzones[c] = new ColaSincronizada<>();

        // Cargas deterministas (semilla + numero de cliente).
        final List<List<Solicitud>> cargas = new ArrayList<>();
        for (int c = 0; c < clientes; c++) cargas.add(carga(c, consultas, semilla, ctx));

        final Throwable[] error = new Throwable[1];
        final Thread[] servidores = new Thread[hilos];
        for (int i = 0; i < hilos; i++) {
            servidores[i] = new Thread(() -> servir(dir, entrada, buzones, res, error), "servidor-" + (i + 1));
            servidores[i].start();
        }

        final Thread[] hilosCliente = new Thread[clientes];
        for (int c = 0; c < clientes; c++) {
            final int cc = c;
            hilosCliente[c] = new Thread(() -> atenderCliente(dir, cc, cargas.get(cc), entrada, buzones[cc],
                    res, error, envios), "cliente-" + (c + 1));
            hilosCliente[c].start();
        }

        // Se cierra la cola cuando todos los clientes terminaron (enviaron y recibieron).
        synchronized (envios) {
            while (envios.clientesListos < clientes) envios.wait();
        }
        entrada.cerrar();
        for (Thread t : servidores) t.join();
        if (error[0] != null) {
            for (ColaSincronizada<Respuesta> b : buzones) b.cerrar();
        }
        for (Thread t : hilosCliente) t.join();
        if (error[0] != null) throw new Exception("Fallo en el servidor de consultas: " + error[0], error[0]);

        res.msTotal = (System.nanoTime() - t0) / 1_000_000;
        return res;
    }

    private static void servir(Path dir, ColaSincronizada<Solicitud> entrada,
            ColaSincronizada<Respuesta>[] buzones, Resultado res, Throwable[] error) {
        long atendidas = 0, usSuma = 0, usMax = 0;
        boolean muestra = false;
        try (Indice porId = Indice.abrir(dir, Formato.CAMPO_ID);
             Indice porPid = Indice.abrir(dir, Formato.CAMPO_PID)) {
            Solicitud s;
            while ((s = entrada.tomar()) != null) {
                long t = System.nanoTime();
                ListaLong u;
                if (s.porPid()) {
                    u = porPid.buscarTodos(s.clave);
                } else {
                    long ubic = porId.buscar(s.clave);
                    u = new ListaLong();
                    if (ubic >= 0) u.agregar(ubic);
                }
                long us = (System.nanoTime() - t) / 1000;
                atendidas++;
                usSuma += us;
                if (us > usMax) usMax = us;
                if (!muestra) {
                    muestra = true;
                    Consola.hilo("SRV muestra: cliente %d %s=%d -> %,d referencia(s) en %,d us",
                            s.cliente + 1, s.porPid() ? "pid" : "id", s.clave, u.n, us);
                }
                buzones[s.cliente].poner(new Respuesta(s, u, us));
            }
        } catch (Throwable e) {
            synchronized (error) {
                if (error[0] == null) error[0] = e;
            }
        } finally {
            synchronized (res) {
                res.microsServidorSuma += usSuma;
                res.microsServidorMax = Math.max(res.microsServidorMax, usMax);
            }
            Consola.hilo("servidor atendio %,d solicitudes (maximo %,d us por consulta)", atendidas, usMax);
        }
    }

    private static void atenderCliente(Path dir, int cliente, List<Solicitud> carga,
            ColaSincronizada<Solicitud> entrada, ColaSincronizada<Respuesta> buzon,
            Resultado res, Throwable[] error, Envios envios) {
        long recibidas = 0, errores = 0, fueraDeOrden = 0;
        long aciertos = 0, enRango = 0, historiales = 0, referencias = 0;
        long idaSuma = 0, idaMax = 0;
        try {
            // Ventana de solicitudes en vuelo: el cliente mantiene pocas
            // peticiones pendientes para que la latencia mida el servicio y no
            // una cola gigante acumulada.
            final int ventana = Math.min(16, carga.size());
            int enviadas = 0;
            for (; enviadas < ventana; enviadas++) {
                Solicitud s = carga.get(enviadas);
                s.enviadaNs = System.nanoTime();
                entrada.poner(s);
            }
            boolean[] vista = new boolean[carga.size()];
            Respuesta[] respuestas = new Respuesta[carga.size()];
            for (int k = 0; k < carga.size(); k++) {
                Respuesta r = buzon.tomar();
                if (r == null) throw new IllegalStateException("buzon cerrado antes de recibir todas las respuestas");
                recibidas++;
                if (r.solicitud.numero != k) fueraDeOrden++;
                if (vista[r.solicitud.numero]) {
                    errores++;
                    synchronized (res) {
                        res.anotarError("respuesta duplicada para cliente " + (cliente + 1)
                                + " solicitud " + r.solicitud.numero);
                    }
                }
                vista[r.solicitud.numero] = true;
                respuestas[k] = r;

                long ida = (System.nanoTime() - r.enviadaNs) / 1000;
                idaSuma += ida;
                if (ida > idaMax) idaMax = ida;

                if (enviadas < carga.size()) {
                    Solicitud s = carga.get(enviadas);
                    s.enviadaNs = System.nanoTime();
                    entrada.poner(s);
                    enviadas++;
                }
            }

            // La verificacion (que lee los registros del disco) se hace al final
            // para no mezclar su costo con la latencia del servidor.
            for (Respuesta r : respuestas) {
                if (r.solicitud.tipo == ID_EN_RANGO) {
                    enRango++;
                    if (r.ubicaciones.n == 1) aciertos++;
                } else if (r.solicitud.tipo == PID_MUESTRA) {
                    historiales++;
                    referencias += r.ubicaciones.n;
                }

                String problema = comprobar(dir, r);
                if (problema != null) {
                    errores++;
                    synchronized (res) {
                        res.anotarError("cliente " + (cliente + 1) + " " + problema);
                    }
                }
            }
            for (boolean v : vista) {
                if (!v) {
                    errores++;
                    synchronized (res) {
                        res.anotarError("cliente " + (cliente + 1) + " no recibio todas las respuestas");
                    }
                    break;
                }
            }
            Consola.hilo("cliente termino: %,d enviadas, %,d recibidas, %d fuera de orden, promedio %,d us de ida y vuelta",
                    carga.size(), recibidas, fueraDeOrden, idaSuma / Math.max(1, recibidas));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            synchronized (error) {
                if (error[0] == null) error[0] = e;
            }
        } catch (Throwable e) {
            synchronized (error) {
                if (error[0] == null) error[0] = e;
            }
        } finally {
            synchronized (res) {
                res.enviadas += carga.size();
                res.recibidas += recibidas;
                res.errores += errores;
                res.fueraDeOrden += fueraDeOrden;
                res.idEnRango += enRango;
                res.idAciertos += aciertos;
                res.pidHistoriales += historiales;
                res.pidReferencias += referencias;
                res.idaVueltaSuma += idaSuma;
                res.idaVueltaMax = Math.max(res.idaVueltaMax, idaMax);
            }
            synchronized (envios) {
                envios.clientesListos++;
                envios.notifyAll();
            }
        }
    }

    /**
     * Comprobacion independiente: lee el registro apuntado y verifica su clave
     * y su marca. No usa el indice, solo archivo + offset.
     */
    private static String comprobar(Path dir, Respuesta r) throws IOException {
        Solicitud s = r.solicitud;
        ListaLong u = r.ubicaciones;
        boolean porPid = s.porPid();
        if (s.tipo == ID_FUERA || s.tipo == PID_FUERA) {
            if (u.n != 0) {
                return "clave ausente " + (porPid ? "pid" : "id") + "=" + s.clave + " devolvio " + u.n + " referencias";
            }
            return null;
        }
        if (!porPid && u.n > 1) return "id=" + s.clave + " devolvio " + u.n + " referencias (deberia ser unica)";
        if (porPid && u.n == 0) return "pid=" + s.clave + " (de un registro activo real) no devolvio referencias";
        for (int i = 0; i < u.n; i++) {
            byte[] reg;
            try {
                reg = Metadata.leerRegistro(dir, u.datos[i]);
            } catch (IOException e) {
                return "referencia invalida de " + (porPid ? "pid" : "id") + "=" + s.clave + ": " + e.getMessage();
            }
            long claveReg = Bytes.getLong(reg, porPid ? Formato.OFF_PID : Formato.OFF_ID);
            if (claveReg != s.clave) {
                return (porPid ? "pid" : "id") + "=" + s.clave + " apunta a un registro con clave " + claveReg;
            }
            if (reg[Formato.OFF_MARCA] != Formato.ACTIVO) {
                return (porPid ? "pid" : "id") + "=" + s.clave + " apunta a un registro eliminado";
            }
        }
        return null;
    }

    /** Barrido secuencial: limites reales de id/pid y muestra de pids activos. */
    private static Contexto contexto(Path dir) throws IOException {
        Contexto ctx = new Contexto();
        ctx.cat = Metadata.leer(dir);
        long vistos = 0;
        final int paso = 977;
        for (Metadata.InfoArchivo a : ctx.cat.archivos) {
            Path ruta = Metadata.rutaDatos(dir, a.num);
            CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
            try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
                byte[] b = in.buf;
                while (in.siguiente()) {
                    if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                    long id = Bytes.getLong(b, in.pos + Formato.OFF_ID);
                    long pid = Bytes.getLong(b, in.pos + Formato.OFF_PID);
                    if (id > ctx.idMax) ctx.idMax = id;
                    if (pid > ctx.pidMax) ctx.pidMax = pid;
                    if (++vistos % paso == 0) ctx.pids.agregar(pid);
                }
            }
        }
        return ctx;
    }

    /** Carga determinista: 60 % ids, 40 % pids; 75 % existentes, 25 % ausentes. */
    private static List<Solicitud> carga(int cliente, int consultas, long semilla, Contexto ctx) {
        Random rnd = new Random(semilla * 1_000_003L + cliente * 7_919L + 17);
        List<Solicitud> lista = new ArrayList<>(consultas);
        for (int i = 0; i < consultas; i++) {
            boolean porId = rnd.nextInt(100) < 60;
            byte tipo;
            long clave;
            if (porId) {
                if (rnd.nextInt(100) < 75) {
                    Metadata.InfoArchivo a = ctx.cat.archivos.get(rnd.nextInt(ctx.cat.archivos.size()));
                    long rango = Math.max(1, a.idMax - a.idMin + 1);
                    clave = a.idMin + rnd.nextLong(rango);
                    tipo = ID_EN_RANGO;
                } else if (rnd.nextBoolean()) {
                    tipo = ID_FUERA;
                    clave = ctx.idMax + 1 + rnd.nextLong(1_000_000L);
                } else {
                    tipo = ID_FUERA;
                    clave = -1 - rnd.nextLong(1_000_000L); // negativa: no existe y cae antes de toda particion
                }
            } else if (rnd.nextInt(100) < 75 && ctx.pids.n > 0) {
                clave = ctx.pids.datos[rnd.nextInt(ctx.pids.n)];
                tipo = PID_MUESTRA;
            } else if (rnd.nextBoolean()) {
                tipo = PID_FUERA;
                clave = ctx.pidMax + 1 + rnd.nextLong(1_000_000L);
            } else {
                tipo = PID_FUERA;
                clave = -2 - (rnd.nextLong(500_000L) * 2); // negativa par: no existe
            }
            lista.add(new Solicitud(cliente, i, tipo, clave));
        }
        return lista;
    }

    /** Resumen legible para consola y para el artefacto E2E. */
    static String resumen(Resultado r) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("Servidor de consultas: %d clientes x %d consultas, %d hilos servidores%n",
                r.clientes, r.consultasPorCliente, r.hilos));
        sb.append(String.format("  Solicitudes enviadas .......... %,d%n", r.enviadas));
        sb.append(String.format("  Respuestas recibidas .......... %,d%n", r.recibidas));
        sb.append(String.format("  Errores de verificacion ....... %,d%n", r.errores));
        sb.append(String.format("  Respuestas fuera de orden ..... %,d (los clientes no esperan orden)%n", r.fueraDeOrden));
        sb.append(String.format("  Consultas por id en rango ..... %,d (aciertos %,d, %.1f %%)%n",
                r.idEnRango, r.idAciertos, r.aciertosId() * 100));
        sb.append(String.format("  Historiales por pid ........... %,d (%,d referencias comprobadas)%n",
                r.pidHistoriales, r.pidReferencias));
        sb.append(String.format("  Latencia del servidor ......... promedio %,d us (maximo %,d us)%n",
                r.enviadas == 0 ? 0 : r.microsServidorSuma / Math.max(1, r.enviadas), r.microsServidorMax));
        sb.append(String.format("  Tiempo de ida y vuelta ........ promedio %,d us (maximo %,d us)%n",
                r.enviadas == 0 ? 0 : r.idaVueltaSuma / Math.max(1, r.enviadas), r.idaVueltaMax));
        sb.append(String.format("  Tiempo total (servidor + verificacion) %,d ms%n", r.msTotal));
        for (String e : r.erroresDetalle) sb.append("  ERROR: ").append(e).append(System.lineSeparator());
        sb.append(r.correcto() ? "  RESULTADO PARCIAL: CORRECTO" : "  RESULTADO PARCIAL: CON ERRORES");
        return sb.toString();
    }
}
