package lsdfms;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Servidor de consultas concurrentes del LSDFMS AquaData (esquema de clase).
 *
 * Varios clientes envian solicitudes de busqueda por los 5 campos indexables
 * (id, estacion, parametro, rango de fechas, cuenca) a una ColaSincronizada.
 * Cada hilo servidor toma una solicitud, resuelve la consulta con acceso directo
 * al indice en disco y deja la respuesta en el buzon del cliente que la pidio.
 * Las respuestas de un mismo cliente pueden llegar en orden distinto al de envio.
 *
 * La verificacion de cada respuesta es INDEPENDIENTE del indice: se lee el
 * registro apuntado directamente del archivo de datos y se comprueba que su
 * clave coincida con la consultada, que este activo y que la ubicacion sea coherente.
 */
final class ServidorConsultas {
    private ServidorConsultas() {}

    static final int LIMITE_RESULTADOS = 25;

    static final class Solicitud {
        final int cliente;
        final int numero;
        final int campo;
        final long clave;
        final long hasta;
        final boolean rango;
        final boolean ausente;
        long enviadaNs;

        Solicitud(int cliente, int numero, int campo, long clave, long hasta, boolean rango, boolean ausente) {
            this.cliente = cliente;
            this.numero = numero;
            this.campo = campo;
            this.clave = clave;
            this.hasta = hasta;
            this.rango = rango;
            this.ausente = ausente;
        }

        String nombreCampo() {
            return Formato.CAMPOS[campo];
        }
    }

    static final class Respuesta {
        final Solicitud solicitud;
        final ListaLong ubicaciones;
        final long totalIndice;
        final long microsServidor;
        final long enviadaNs;

        Respuesta(Solicitud solicitud, ListaLong ubicaciones, long totalIndice, long microsServidor) {
            this.solicitud = solicitud;
            this.ubicaciones = ubicaciones;
            this.totalIndice = totalIndice;
            this.microsServidor = microsServidor;
            this.enviadaNs = solicitud.enviadaNs;
        }
    }

    static final class Resultado {
        int clientes, hilos, consultasPorCliente;
        long enviadas, recibidas, errores, fueraDeOrden;
        long porId, porEstacion, porParametro, porFecha, porCuenca;
        long presentes, ausentesVerificados;
        long referenciasComprobadas;
        long microsServidorSuma, microsServidorMax;
        long idaVueltaSuma, idaVueltaMax;
        long msTotal;
        private final List<String> erroresDetalle = new ArrayList<>();

        void anotarError(String mensaje) {
            if (erroresDetalle.size() < 10) erroresDetalle.add(mensaje);
        }

        boolean correcto() {
            return errores == 0 && recibidas == enviadas && enviadas > 0 && referenciasComprobadas > 0;
        }
    }

    private static final class Contexto {
        Metadata.Catalogo cat;
        long idMax, tsMax;
        final ListaLong estaciones = new ListaLong();
        final ListaLong parametros = new ListaLong();
        final ListaLong fechas = new ListaLong();
        final ListaLong cuencas = new ListaLong();
    }

    private static final class Envios {
        int clientesListos;
    }

    static Resultado ejecutar(Path dir, int clientes, int consultas, int hilos, long semilla) throws Exception {
        if (clientes < 1 || consultas < 1 || hilos < 1) {
            throw new IllegalArgumentException("clientes, consultas e hilos deben ser >= 1");
        }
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
             Indice porEstacion = Indice.abrir(dir, Formato.CAMPO_ESTACION);
             Indice porParametro = Indice.abrir(dir, Formato.CAMPO_PARAMETRO);
             Indice porFecha = Indice.abrir(dir, Formato.CAMPO_FECHA);
             Indice porCuenca = Indice.abrir(dir, Formato.CAMPO_CUENCA)) {
            Indice[] indices = {porId, porEstacion, porParametro, porFecha, porCuenca};
            Solicitud s;
            while ((s = entrada.tomar()) != null) {
                long t = System.nanoTime();
                ListaLong u = new ListaLong();
                long total = 0;
                if (s.campo == Formato.CAMPO_ID) {
                    long ub = indices[s.campo].buscar(s.clave);
                    if (ub >= 0) {
                        u.agregar(ub);
                        total = 1;
                    }
                } else if (s.campo == Formato.CAMPO_FECHA) {
                    Indice.ResultadoRango rr = indices[s.campo].buscarRango(s.clave, s.hasta, LIMITE_RESULTADOS);
                    u = rr.ubicaciones;
                    total = u.n;
                } else {
                    Indice.ResultadoClave rc = indices[s.campo].buscarConLimite(s.clave, LIMITE_RESULTADOS);
                    u = rc.ubicaciones;
                    total = rc.total;
                }
                long us = (System.nanoTime() - t) / 1000;
                atendidas++;
                usSuma += us;
                if (us > usMax) usMax = us;
                if (!muestra) {
                    muestra = true;
                    Consola.hilo("SRV muestra: cliente %d %s=%d%s -> %,d referencia(s) (total indice %,d) en %d us",
                            s.cliente + 1, s.nombreCampo(), s.clave,
                            s.rango ? ".." + s.hasta : "", u.n, total, us);
                }
                buzones[s.cliente].poner(new Respuesta(s, u, total, us));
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
            Consola.hilo("servidor atendio %,d solicitudes (maximo %d us por consulta)", atendidas, usMax);
        }
    }

    private static void atenderCliente(Path dir, int cliente, List<Solicitud> carga,
            ColaSincronizada<Solicitud> entrada, ColaSincronizada<Respuesta> buzon,
            Resultado res, Throwable[] error, Envios envios) {
        long recibidas = 0, errores = 0, fueraDeOrden = 0;
        long cId = 0, cEst = 0, cPar = 0, cFec = 0, cCue = 0;
        long presentes = 0, ausentes = 0, referencias = 0;
        long idaSuma = 0, idaMax = 0;
        try {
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

            for (Respuesta r : respuestas) {
                switch (r.solicitud.campo) {
                    case Formato.CAMPO_ID: cId++; break;
                    case Formato.CAMPO_ESTACION: cEst++; break;
                    case Formato.CAMPO_PARAMETRO: cPar++; break;
                    case Formato.CAMPO_FECHA: cFec++; break;
                    default: cCue++; break;
                }
                if (r.solicitud.ausente) ausentes++; else presentes++;
                referencias += r.ubicaciones.n;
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
                res.porId += cId; res.porEstacion += cEst; res.porParametro += cPar; res.porFecha += cFec; res.porCuenca += cCue;
                res.presentes += presentes; res.ausentesVerificados += ausentes; res.referenciasComprobadas += referencias;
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
     * Comprobacion independiente: lee el registro apuntado y verifica su clave,
     * su marca y (si es rango) su timestamp. No usa el indice, solo archivo + offset.
     */
    private static String comprobar(Path dir, Respuesta r) throws IOException {
        Solicitud s = r.solicitud;
        ListaLong u = r.ubicaciones;
        if (s.ausente) {
            if (u.n != 0 || r.totalIndice != 0) {
                return "clave ausente " + s.nombreCampo() + "=" + s.clave + " devolvio " + u.n
                        + " referencias (total indice " + r.totalIndice + ")";
            }
            return null;
        }
        if (s.campo == Formato.CAMPO_ID && u.n > 1) {
            return "id=" + s.clave + " devolvio " + u.n + " referencias (deberia ser unica)";
        }
        if (u.n == 0) {
            // Un id dentro del rango de un archivo puede no existir (hueco o eliminado): es un fallo de busqueda valido.
            if (s.campo == Formato.CAMPO_ID) return null;
            return s.nombreCampo() + "=" + s.clave + " (de una clave presente) no devolvio referencias";
        }
        for (int i = 0; i < u.n; i++) {
            byte[] reg;
            try {
                reg = Metadata.leerRegistro(dir, u.datos[i]);
            } catch (IOException e) {
                return "referencia invalida de " + s.nombreCampo() + "=" + s.clave + ": " + e.getMessage();
            }
            if (s.campo != Formato.CAMPO_FECHA) {
                long claveReg = Formato.clave(reg, 0, s.campo);
                if (claveReg != s.clave) {
                    return s.nombreCampo() + "=" + s.clave + " apunta a un registro con clave " + claveReg;
                }
            } else {
                long ts = Bytes.getLong(reg, Formato.OFF_TS);
                boolean dentro = s.rango ? (ts >= s.clave && ts <= s.hasta) : (ts == s.clave);
                if (!dentro) {
                    return "fecha=" + s.clave + (s.rango ? ".." + s.hasta : "") + " apunta a un registro con timestamp " + ts;
                }
            }
            if (reg[Formato.OFF_MARCA] != Formato.ACTIVO) {
                return s.nombreCampo() + "=" + s.clave + " apunta a un registro eliminado";
            }
        }
        return null;
    }

    /** Barrido secuencial: limites reales y muestras de claves activas para generar cargas. */
    private static Contexto contexto(Path dir) throws IOException {
        Contexto ctx = new Contexto();
        ctx.cat = Metadata.leer(dir);
        long vistos = 0;
        final int paso = 977;
        ctx.tsMax = 0;
        for (Metadata.InfoArchivo a : ctx.cat.archivos) {
            Path ruta = Metadata.rutaDatos(dir, a.num);
            CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
            try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
                byte[] b = in.buf;
                while (in.siguiente()) {
                    if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                    long id = Bytes.getLong(b, in.pos + Formato.OFF_ID);
                    long ts = Bytes.getLong(b, in.pos + Formato.OFF_TS);
                    if (id > ctx.idMax) ctx.idMax = id;
                    if (ts > ctx.tsMax) ctx.tsMax = ts;
                    if (++vistos % paso == 0) {
                        ctx.estaciones.agregar(Bytes.getLong(b, in.pos + Formato.OFF_ESTACION));
                        ctx.parametros.agregar(Bytes.getInt(b, in.pos + Formato.OFF_PARAMETRO) & 0xFFFFFFFFL);
                        ctx.fechas.agregar(ts);
                        ctx.cuencas.agregar(Bytes.getInt(b, in.pos + Formato.OFF_CUENCA) & 0xFFFFFFFFL);
                    }
                }
            }
        }
        return ctx;
    }

    private static long muestra(ListaLong lista, Random rnd) {
        return lista.datos[rnd.nextInt(lista.n)];
    }

    /** Carga determinista: mezcla de los 5 campos con claves existentes y ausentes. */
    private static List<Solicitud> carga(int cliente, int consultas, long semilla, Contexto ctx) {
        Random rnd = new Random(semilla * 1_000_003L + cliente * 7_919L + 17);
        List<Solicitud> lista = new ArrayList<>(consultas);
        for (int i = 0; i < consultas; i++) {
            int tipo = rnd.nextInt(100);
            int campo;
            if (tipo < 25) campo = Formato.CAMPO_ID;
            else if (tipo < 50) campo = Formato.CAMPO_ESTACION;
            else if (tipo < 70) campo = Formato.CAMPO_PARAMETRO;
            else if (tipo < 85) campo = Formato.CAMPO_FECHA;
            else campo = Formato.CAMPO_CUENCA;

            boolean presente = rnd.nextInt(100) < 78;
            long clave, hasta = 0;
            boolean rango = false;
            if (!presente) {
                switch (campo) {
                    case Formato.CAMPO_ID: clave = -1 - rnd.nextLong(1_000_000L); break;
                    case Formato.CAMPO_ESTACION: clave = 900_000L + rnd.nextInt(100_000); break;
                    case Formato.CAMPO_PARAMETRO: clave = 90L + rnd.nextInt(50); break;
                    case Formato.CAMPO_FECHA:
                        rango = true;
                        clave = ctx.tsMax + 30L * 24 * 3600 * 1000 + rnd.nextInt(1_000_000);
                        hasta = clave + 24L * 3600 * 1000;
                        break;
                    default: clave = 9L + rnd.nextInt(20); break;
                }
            } else {
                switch (campo) {
                    case Formato.CAMPO_ID: {
                        Metadata.InfoArchivo a = ctx.cat.archivos.get(rnd.nextInt(ctx.cat.archivos.size()));
                        long ancho = Math.max(1, a.idMax - a.idMin + 1);
                        clave = a.idMin + rnd.nextLong(ancho);
                        break;
                    }
                    case Formato.CAMPO_ESTACION:
                        clave = ctx.estaciones.n > 0 ? muestra(ctx.estaciones, rnd) : 101;
                        break;
                    case Formato.CAMPO_PARAMETRO:
                        clave = ctx.parametros.n > 0 ? muestra(ctx.parametros, rnd) : 1;
                        break;
                    case Formato.CAMPO_FECHA: {
                        rango = true;
                        long ts = ctx.fechas.n > 0 ? muestra(ctx.fechas, rnd) : 0;
                        long ventana = 2L * 24 * 3600 * 1000;
                        clave = Math.max(0, ts - ventana);
                        hasta = ts + ventana;
                        break;
                    }
                    default:
                        clave = ctx.cuencas.n > 0 ? muestra(ctx.cuencas, rnd) : 1;
                        break;
                }
            }
            lista.add(new Solicitud(cliente, i, campo, clave, hasta, rango, !presente));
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
        sb.append(String.format("  Consultas por campo ........... id=%,d estacion=%,d parametro=%,d fecha=%,d cuenca=%,d%n",
                r.porId, r.porEstacion, r.porParametro, r.porFecha, r.porCuenca));
        sb.append(String.format("  Claves presentes / ausentes ... %,d / %,d%n", r.presentes, r.ausentesVerificados));
        sb.append(String.format("  Referencias verificadas ........ %,d (lectura directa del disco)%n", r.referenciasComprobadas));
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
