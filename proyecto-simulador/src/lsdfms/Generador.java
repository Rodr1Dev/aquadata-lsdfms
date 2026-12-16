package lsdfms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Genera datos representativos del caso AquaData (calidad del agua del rio Rimac).
 *
 * Cada archivo Fk es un lote/sector de monitoreo:
 *   - registros ESTACION del catalogo de puntos de muestreo que le corresponden,
 *   - visitas de monitoreo que emiten MEDICION para los 11 parametros,
 *   - ALERTA cuando una medicion alcanza nivel ALERTA o EMERGENCIA.
 *
 * Los valores siguen un gradiente aguas abajo (mas turbidez, conductividad, DBO5,
 * metales y coliformes; menor oxigeno disuelto), estacionalidad (temporada de lluvias
 * dic-mar) y episodios de contaminacion. Son datos sinteticos calibrados, no oficiales.
 * La generacion corre en paralelo: una tarea por archivo.
 */
final class Generador {
    private Generador() {}

    private static final long INICIO =
            ZonedDateTime.of(2025, 3, 1, 8, 0, 0, 0, ZoneOffset.ofHours(-5)).toInstant().toEpochMilli();
    private static final int PARAMETROS = 11;

    private static final class EstadoEstacion {
        final Dominio.Estacion estacion;
        long reloj;
        int visitas;
        int episodioRestante;
        double factorEstacion;

        EstadoEstacion(Dominio.Estacion estacion, long reloj) {
            this.estacion = estacion;
            this.reloj = reloj;
            this.factorEstacion = 0.85 + ((estacion.codigo * 37) % 40) / 100.0; // 0.85 .. 1.24
        }
    }

    static void generar(Path dir, int archivos, long bytesPorArchivo, int hilos, long semilla) throws Exception {
        if (archivos < 1) throw new IllegalArgumentException("La cantidad de archivos debe ser >= 1");
        if (bytesPorArchivo < 4096) throw new IllegalArgumentException("El tamano por archivo debe ser >= 4096 bytes");
        Files.createDirectories(dir);
        limpiar(dir);
        Consola.log("GENERAR: %d archivos de %s en '%s' con %d hilos (semilla %d) [AquaData - calidad de agua Rimac]",
                archivos, Consola.mb(bytesPorArchivo), dir, hilos, semilla);
        long t0 = System.nanoTime();
        List<PoolHilos.Tarea> tareas = new ArrayList<>();
        for (int n = 1; n <= archivos; n++) {
            final int num = n;
            tareas.add(() -> generarArchivo(dir, num, archivos, bytesPorArchivo, semilla));
        }
        PoolHilos.ejecutar("gen", hilos, tareas);
        Metadata.Catalogo c = Metadata.actualizar(dir, archivos, "GENERAR");
        Consola.log("GENERAR terminado: %,d registros, %s en %,d ms", c.totalRegistros(),
                Consola.mb(c.tamanoDatos()), (System.nanoTime() - t0) / 1_000_000);
    }

    /** Borra datos, indices, temporales y journal de una generacion anterior. */
    private static void limpiar(Path dir) throws IOException {
        try (var lista = Files.list(dir)) {
            for (Path p : (Iterable<Path>) lista::iterator) {
                String n = p.getFileName().toString();
                if (n.endsWith(".dat") || n.endsWith(".idx") || n.endsWith(".tmp") || n.endsWith(".bak")
                        || n.endsWith(".journal") || n.equals(Metadata.ARCHIVO)) {
                    Files.delete(p);
                }
            }
        }
        Path tmp = dir.resolve("tmp_runs");
        if (Files.exists(tmp)) Indexador.borrarDirectorio(tmp);
    }

    /** Estaciones asignadas a un archivo (round-robin sobre el catalogo). */
    private static List<Dominio.Estacion> estacionesDe(int num, int archivos) {
        List<Dominio.Estacion> res = new ArrayList<>();
        for (int i = 0; i < Dominio.ESTACIONES.length; i++) {
            if (i % archivos == num - 1) res.add(Dominio.ESTACIONES[i]);
        }
        if (res.isEmpty()) res.add(Dominio.ESTACIONES[(num - 1) % Dominio.ESTACIONES.length]);
        return res;
    }

    private static void generarArchivo(Path dir, int num, int archivos, long objetivo, long semilla) throws IOException {
        long t0 = System.nanoTime();
        Random rnd = new Random(semilla * 1_000_003L + num);
        byte[] r = new byte[2048];
        long baseId = num * 10_000_000_000L;
        long seq = 0, nProc = 0, nAlertas = 0, nEstaciones = 0;
        long inicioArchivo = INICIO + (num - 1) * 10L * 24L * 3600L * 1000L;

        List<Dominio.Estacion> asignadas = estacionesDe(num, archivos);
        List<EstadoEstacion> estados = new ArrayList<>();
        CabeceraArchivo cab = new CabeceraArchivo();
        cab.numArchivo = num;

        try (EscritorBloques out = new EscritorBloques(Metadata.rutaDatos(dir, num), Formato.TAM_CABECERA)) {
            // 1. Catalogo local de estaciones (solo la primera asignacion de cada estacion)
            boolean emitirCatalogo = num <= Dominio.ESTACIONES.length;
            for (Dominio.Estacion e : asignadas) {
                long reloj = inicioArchivo + rnd.nextInt(24) * 3600_000L;
                estados.add(new EstadoEstacion(e, reloj));
                if (!emitirCatalogo || !esPrimeraAsignacion(e, num, archivos)) continue;
                comun(r, Formato.TIPO_ESTACION, baseId + (++seq), e.codigo, inicioArchivo, 0, e.cuenca);
                Bytes.putInt(r, Formato.OFF_E_ALTITUD, e.altitud);
                Bytes.putInt(r, Formato.OFF_E_LAT, (int) Math.round(e.latitud * 1_000_000));
                Bytes.putInt(r, Formato.OFF_E_LON, (int) Math.round(e.longitud * 1_000_000));
                int q = cadena(r, Formato.OFF_E_NOMBRE, e.nombre);
                q = cadena(r, q, e.distrito);
                q = cadena(r, q, e.descripcion);
                cerrar(out, r, q);
                nEstaciones++;
            }

            // 2. Visitas de monitoreo round-robin sobre las estaciones del archivo
            int turno = 3041 + num * 17;
            while (out.posicion() < objetivo || seq == 0) {
                for (EstadoEstacion st : estados) {
                    if (out.posicion() >= objetivo && seq > 0) break;
                    Dominio.Estacion e = st.estacion;
                    // avance temporal: 1..8 horas entre visitas
                    st.reloj += (1 + rnd.nextInt(8)) * 3600_000L;
                    st.visitas++;
                    nProc++;
                    if (st.episodioRestante > 0) st.episodioRestante--;
                    else if (rnd.nextInt(1000) < 14) st.episodioRestante = 1 + rnd.nextInt(3);

                    int mes = Instant.ofEpochMilli(st.reloj).atZone(ZoneOffset.ofHours(-5)).getMonthValue();
                    boolean lluvia = mes >= 12 || mes <= 3;
                    for (int param = 1; param <= PARAMETROS; param++) {
                        double valor = valor(rnd, param, e, st.factorEstacion, lluvia, mes,
                                st.episodioRestante > 0, turno++);
                        byte nivel = Dominio.nivel(param, valor);
                        long ts = st.reloj + param * 1000L; // orden estable dentro de la visita
                        String unidad = Dominio.UNIDADES[param];
                        String metodo = metodoDe(param);

                        // MEDICION
                        comun(r, Formato.TIPO_MEDICION, baseId + (++seq), e.codigo, ts, param, e.cuenca);
                        Bytes.putLong(r, Formato.OFF_M_VALOR, Double.doubleToRawLongBits(valor));
                        r[Formato.OFF_M_NIVEL] = nivel;
                        int q = cadena(r, Formato.OFF_M_UNIDAD, unidad);
                        q = cadena(r, q, metodo);
                        q = cadena(r, q, "Campana " + num + " visita " + st.visitas + " - " + e.nombre);
                        cerrar(out, r, q);

                        // ALERTA operativa cuando el nivel es ALERTA o EMERGENCIA
                        if (nivel >= Dominio.NIVEL_ALERTA) {
                            Dominio.Parametro p = Dominio.parametro(param);
                            String mensaje = "Nivel " + Dominio.nombreNivel(nivel) + ": " + p.nombre + "="
                                    + Dominio.formatearValor(param, valor) + " " + unidad + " en " + e.nombre
                                    + " supera el umbral operativo (" + p.umbral + ")";
                            String accion = nivel >= Dominio.NIVEL_EMERGENCIA
                                    ? "Activar protocolo de contencion, notificar a ANA/ALA y repetir muestreo inmediato"
                                    : "Notificar al responsable de cuenca y programar verificacion en 24 h";
                            comun(r, Formato.TIPO_ALERTA, baseId + (++seq), e.codigo, ts, param, e.cuenca);
                            r[Formato.OFF_A_NIVEL] = nivel;
                            q = cadena(r, Formato.OFF_A_MENSAJE, mensaje);
                            q = cadena(r, q, accion);
                            cerrar(out, r, q);
                            nAlertas++;
                        }
                    }
                }
            }
            cab.totalRegistros = seq;
            cab.finDatos = out.posicion();
            cab.idMin = baseId + 1;
            cab.idMax = baseId + seq;
            out.escribirEn(0, cab.codificar());
        }
        Consola.hilo("%s generado: %,d registros (%,d visitas x %d parametros = %,d mediciones, %,d alertas, %,d estaciones), %s, %,d ms",
                Metadata.nombreDatos(num), seq, nProc, PARAMETROS, nProc * PARAMETROS, nAlertas, nEstaciones,
                Consola.mb(cab.finDatos), (System.nanoTime() - t0) / 1_000_000);
    }

    private static boolean esPrimeraAsignacion(Dominio.Estacion e, int num, int archivos) {
        for (int i = 0; i < Dominio.ESTACIONES.length; i++) {
            if (Dominio.ESTACIONES[i].codigo == e.codigo) return i % archivos == num - 1;
        }
        return false;
    }

    private static String metodoDe(int param) {
        switch (param) {
            case 7:
            case 8:
            case 9:
                return "Laboratorio ICP-MS";
            case 6:
            case 10:
            case 11:
                return "Laboratorio fisicoquimico";
            default:
                return "Sonda multiparametrica";
        }
    }

    private static double valor(Random rnd, int param, Dominio.Estacion e, double fEst, boolean lluvia, int mes,
            boolean episodio, int turno) {
        int c = e.cuenca; // 1..3
        double ruido = Math.exp(0.16 * rnd.nextGaussian() - 0.5 * 0.16 * 0.16);
        double onda = 1 + 0.04 * Math.sin(turno * 0.017 + e.codigo);
        double factorLluvia = lluvia ? 1.55 : 1.045;
        double base;
        double v;
        switch (param) {
            case 1: { // pH
                double b = 7.15 + 0.10 * (c - 1) + (e.codigo % 3) * 0.05;
                v = b - (episodio ? 0.55 : 0) + 0.14 * rnd.nextGaussian();
                return Math.max(4.8, Math.min(9.8, v));
            }
            case 2: // turbidez NTU
                base = new double[] {6.5, 15, 26}[c - 1];
                return Math.max(0.5, base * fEst * factorLluvia * (episodio ? 3.8 : 1.0) * ruido * onda);
            case 3: // oxigeno disuelto mg/L
                base = new double[] {8.6, 7.6, 6.4}[c - 1];
                v = base * (2 - fEst) * (episodio ? 0.72 : 1.0) * Math.exp(0.07 * rnd.nextGaussian()) * onda;
                return Math.max(1.5, Math.min(11.5, v));
            case 4: // conductividad uS/cm
                base = new double[] {210, 360, 700}[c - 1];
                return Math.max(40, base * fEst * (episodio ? 1.85 : 1.0) * ruido * onda);
            case 5: { // temperatura C: ciclo estacional (verano ene-mar, invierno jun-ago)
                double b = new double[] {12.8, 16.4, 19.8}[c - 1];
                double estacion = (mes >= 1 && mes <= 3) ? 2.3 : (mes >= 6 && mes <= 8 ? -1.8 : 0.4);
                v = b + estacion + 0.9 * rnd.nextGaussian();
                if (turno % 97 == 0) v += 2.5; // pico termico ocasional
                return Math.max(6.0, Math.min(28.0, v));
            }
            case 6: // DBO5 mg/L
                base = new double[] {1.3, 2.6, 4.2}[c - 1];
                return Math.max(0.2, base * fEst * (episodio ? 2.4 : 1.0) * ruido * onda);
            case 7: // plomo mg/L
                base = new double[] {0.0006, 0.0011, 0.0017}[c - 1];
                return Math.max(0.0001, base * fEst * factorLluvia * (episodio ? 3.2 : 1.0) * ruido * onda);
            case 8: // cadmio mg/L
                base = new double[] {0.00025, 0.00045, 0.00075}[c - 1];
                return Math.max(0.00005, base * fEst * factorLluvia * (episodio ? 2.8 : 1.0) * ruido * onda);
            case 9: // arsenico mg/L
                base = new double[] {0.0025, 0.0036, 0.0052}[c - 1];
                return Math.max(0.0005, base * fEst * factorLluvia * (episodio ? 2.2 : 1.0) * ruido * onda);
            case 10: // coliformes NMP/100 mL
                base = new double[] {280, 850, 1600}[c - 1];
                return Math.max(10, base * fEst * factorLluvia * (episodio ? 3.4 : 1.0) * ruido * onda);
            case 11: // nitratos mg/L
                base = new double[] {3.8, 7.2, 11.0}[c - 1];
                return Math.max(0.3, base * fEst * factorLluvia * (episodio ? 2.1 : 1.0) * ruido * onda);
            default:
                return 0;
        }
    }

    private static void comun(byte[] r, byte tipo, long id, long estacion, long ts, int parametro, int cuenca) {
        r[Formato.OFF_TIPO] = tipo;
        r[Formato.OFF_MARCA] = Formato.ACTIVO;
        Bytes.putLong(r, Formato.OFF_ID, id);
        Bytes.putLong(r, Formato.OFF_ESTACION, estacion);
        Bytes.putLong(r, Formato.OFF_TS, ts);
        Bytes.putInt(r, Formato.OFF_PARAMETRO, parametro);
        Bytes.putInt(r, Formato.OFF_CUENCA, cuenca);
    }

    private static int cadena(byte[] r, int p, String s) {
        byte[] datos = s.getBytes(StandardCharsets.UTF_8);
        if (datos.length > 1200) datos = java.util.Arrays.copyOf(datos, 1200);
        r[p] = (byte) (datos.length >>> 8);
        r[p + 1] = (byte) datos.length;
        System.arraycopy(datos, 0, r, p + 2, datos.length);
        return p + 2 + datos.length;
    }

    private static void cerrar(EscritorBloques out, byte[] r, int len) throws IOException {
        Bytes.putInt(r, Formato.OFF_LEN, len);
        out.escribir(r, 0, len);
    }
}
