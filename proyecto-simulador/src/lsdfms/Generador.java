package lsdfms;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Genera la bitacora de monitoreo de calidad del agua del rio Rimac.
 *
 * Cada archivo Fk es un lote consecutivo de la bitacora: empieza con la ficha
 * (registro ESTACION) de las 12 estaciones y sigue con rondas de monitoreo
 * cada 15 minutos. En cada ronda las sondas en linea miden 5 parametros en
 * todas las estaciones; cada 2 horas llegan ademas los 6 parametros de
 * laboratorio. Cuando una medicion cruza el umbral de ALERTA se escribe un
 * registro ALERTA a continuacion.
 *
 * Los valores no son numeros sueltos: siguen el gradiente aguas abajo (mas
 * turbidez, sales, materia organica y coliformes; menos oxigeno), la
 * temporada de lluvias (diciembre a abril), el ciclo diario de temperatura y
 * episodios de contaminacion minera (cuenca alta), huaicos y descargas
 * urbanas (cuenca baja). Todo es determinista para una semilla.
 *
 * Los archivos se generan en paralelo (un hilo por archivo). La ventana de
 * tiempo de cada lote se calcula de antemano para que los lotes no se solapen.
 */
final class Generador {
    private Generador() {}

    static final long INICIO =
            OffsetDateTime.of(2025, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHours(-5)).toInstant().toEpochMilli();
    static final long INTERVALO_MS = 15 * 60 * 1000L;
    private static final int RONDAS_LAB = 8;           // laboratorio cada 2 horas
    private static final int SONDA = 5;                // parametros 1..5 en linea, 6..11 laboratorio
    private static final double REGISTROS_POR_RONDA =
            Dominio.ESTACIONES.length * (SONDA + (Dominio.PARAMETROS.length - 1 - SONDA) / (double) RONDAS_LAB);

    /** Episodio de contaminacion: afecta a un tramo de estaciones durante varias rondas. */
    private static final class Episodio {
        int tipo; // 0 minero, 1 huaico, 2 descarga urbana
        long desde, hasta;
        int estDesde, estHasta;
        double intensidad;
    }

    static void generar(Path dir, int archivos, long bytesPorArchivo, int hilos, long semilla) throws Exception {
        if (archivos < 1 || archivos > 999) throw new IllegalArgumentException("archivos debe estar entre 1 y 999");
        if (bytesPorArchivo < 1 << 20) throw new IllegalArgumentException("Cada archivo debe tener al menos 1 MB");
        Files.createDirectories(dir);
        limpiar(dir);
        long rondas = rondasPorArchivo(bytesPorArchivo);
        Consola.log("GENERAR: %d archivos de %s en '%s' con %d hilos (semilla %d, %,d rondas por lote,"
                + " ranura de %d bytes)", archivos, Consola.mb(bytesPorArchivo), dir, hilos, semilla, rondas,
                Formato.ANCHO_RANURA);
        long t0 = System.nanoTime();
        List<PoolHilos.Tarea> tareas = new ArrayList<>();
        for (int n = 1; n <= archivos; n++) {
            final int num = n;
            tareas.add(() -> generarArchivo(dir, num, rondas, semilla));
        }
        PoolHilos.ejecutar("gen", hilos, tareas);
        Metadata.Catalogo c = Metadata.actualizar(dir, archivos, "GENERAR");
        Consola.log("GENERAR terminado: %,d registros, %s en %,d ms", c.totalRegistros(),
                Consola.mb(c.tamanoDatos()), (System.nanoTime() - t0) / 1_000_000);
    }

    static long rondasPorArchivo(long bytesPorArchivo) {
        return Math.max(1, (long) (bytesPorArchivo / (REGISTROS_POR_RONDA * Formato.ANCHO_RANURA)));
    }

    /** Borra datos, indices, temporales y journal de una generacion anterior. */
    private static void limpiar(Path dir) throws IOException {
        Indexador.borrarDirectorio(dir.resolve(Indexador.DIR_RUNS));
        try (var lista = Files.list(dir)) {
            for (Path p : (Iterable<Path>) lista::iterator) {
                String n = p.getFileName().toString();
                if (n.endsWith(".dat") || n.endsWith(".idx") || n.endsWith(".tmp") || n.equals(Metadata.ARCHIVO)
                        || n.equals(Compactador.JOURNAL)) {
                    Files.delete(p);
                }
            }
        }
    }

    private static void generarArchivo(Path dir, int num, long rondas, long semilla) throws IOException {
        long t0 = System.nanoTime();
        Random rnd = new Random(semilla * 1_000_003L + num);
        byte[] r = new byte[Formato.ANCHO_RANURA];
        long baseId = num * 10_000_000_000L;
        long inicioLote = INICIO + (num - 1) * rondas * INTERVALO_MS;
        List<Episodio> episodios = episodios(rnd, rondas);
        CabeceraArchivo cab = new CabeceraArchivo();
        cab.numArchivo = num;
        long seq = 0, alertas = 0;

        try (EscritorBloques out = new EscritorBloques(Metadata.rutaDatos(dir, num), Formato.TAM_CABECERA)) {
            for (Dominio.Estacion e : Dominio.ESTACIONES) {
                comun(r, Formato.TIPO_ESTACION, baseId + (++seq), e.codigo, inicioLote, 0, e.cuenca);
                Bytes.putInt(r, Formato.OFF_E_ALTITUD, e.altitud);
                Bytes.putInt(r, Formato.OFF_E_LATITUD, (int) Math.round(e.latitud * 1e6));
                Bytes.putInt(r, Formato.OFF_E_LONGITUD, (int) Math.round(e.longitud * 1e6));
                int q = cadena(r, Formato.OFF_E_NOMBRE, e.nombre, Formato.MAX_NOMBRE);
                q = cadena(r, q, e.distrito, Formato.MAX_DISTRITO);
                q = cadena(r, q, "Lote " + num + ": " + e.descripcion, Formato.MAX_DESCRIPCION);
                cab.bytesUtiles += cerrar(out, r, q);
            }

            for (long ronda = 0; ronda < rondas; ronda++) {
                long ts = inicioLote + ronda * INTERVALO_MS;
                OffsetDateTime hora = Instant.ofEpochMilli(ts).atOffset(ZoneOffset.ofHours(-5));
                int mes = hora.getMonthValue();
                boolean lluvias = mes == 12 || mes <= 4;
                double diurno = Math.sin((hora.getHour() - 9) / 24.0 * 2 * Math.PI);
                int ultimo = ronda % RONDAS_LAB == 0 ? Dominio.PARAMETROS.length - 1 : SONDA;
                for (int s = 0; s < Dominio.ESTACIONES.length; s++) {
                    Dominio.Estacion e = Dominio.ESTACIONES[s];
                    for (int par = 1; par <= ultimo; par++) {
                        double v = valor(rnd, par, s, lluvias, diurno, episodios, ronda);
                        int nivel = Dominio.nivel(par, v);
                        Dominio.Parametro p = Dominio.PARAMETROS[par];
                        comun(r, Formato.TIPO_MEDICION, baseId + (++seq), e.codigo, ts, par, e.cuenca);
                        Bytes.putLong(r, Formato.OFF_M_VALOR, Double.doubleToLongBits(v));
                        r[Formato.OFF_M_NIVEL] = (byte) nivel;
                        int q = cadena(r, Formato.OFF_M_UNIDAD, p.unidad, Formato.MAX_UNIDAD);
                        q = cadena(r, q, p.metodo, Formato.MAX_METODO);
                        q = cadena(r, q, observacion(rnd, par, ronda, lluvias, episodios, s), Formato.MAX_OBSERVACION);
                        cab.bytesUtiles += cerrar(out, r, q);
                        if (nivel >= 2) {
                            comun(r, Formato.TIPO_ALERTA, baseId + (++seq), e.codigo, ts, par, e.cuenca);
                            r[Formato.OFF_A_NIVEL] = (byte) nivel;
                            q = cadena(r, Formato.OFF_A_MENSAJE, String.format(java.util.Locale.US,
                                    "%s %s %s supera el umbral de %s en %s", p.nombre, Registro.formatoValor(v),
                                    p.unidad, Dominio.nombreNivel(nivel), e.nombre), Formato.MAX_MENSAJE);
                            q = cadena(r, q, accion(par, nivel), Formato.MAX_ACCION);
                            cab.bytesUtiles += cerrar(out, r, q);
                            alertas++;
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
        Consola.hilo("%s generado: %,d registros (%,d rondas, %,d alertas), %s, relleno %s, %,d ms",
                Metadata.nombreDatos(num), seq, rondas, alertas, Consola.mb(cab.finDatos),
                Consola.mb(cab.bytesRelleno()), (System.nanoTime() - t0) / 1_000_000);
    }

    private static List<Episodio> episodios(Random rnd, long rondas) {
        List<Episodio> lista = new ArrayList<>();
        int n = 2 + (int) Math.min(40, rondas / 400);
        for (int i = 0; i < n; i++) {
            Episodio e = new Episodio();
            e.tipo = rnd.nextInt(3);
            e.desde = (long) (rnd.nextDouble() * rondas);
            e.hasta = e.desde + 8 + rnd.nextInt(40);
            switch (e.tipo) {
                case 0: e.estDesde = 1 + rnd.nextInt(3); e.estHasta = e.estDesde + 2 + rnd.nextInt(3); break;
                case 1: e.estDesde = 4 + rnd.nextInt(3); e.estHasta = 11; break;
                default: e.estDesde = 8 + rnd.nextInt(3); e.estHasta = 11;
            }
            e.intensidad = 2 + rnd.nextDouble() * 4;
            lista.add(e);
        }
        return lista;
    }

    private static Episodio activo(List<Episodio> episodios, long ronda, int s) {
        for (Episodio e : episodios) {
            if (ronda >= e.desde && ronda < e.hasta && s >= e.estDesde && s <= e.estHasta) return e;
        }
        return null;
    }

    private static double valor(Random rnd, int par, int s, boolean lluvias, double diurno, List<Episodio> episodios,
            long ronda) {
        double f = s / (double) (Dominio.ESTACIONES.length - 1);    // 0 cabecera .. 1 desembocadura
        double minera = s == 0 ? 0.5 : Math.max(0, 1 - Math.max(0, s - 3) * 0.18);
        Episodio ep = activo(episodios, ronda, s);
        int tipo = ep == null ? -1 : ep.tipo;
        double k = ep == null ? 1 : ep.intensidad;
        double g = rnd.nextGaussian();
        double ruido = Math.exp(g * 0.25);
        switch (par) {
            case 1: return 7.6 - 0.4 * f + g * 0.25 - (tipo == 0 ? 0.35 * k : 0);
            case 2: return (6 + 22 * f) * (lluvias ? 2.0 : 1) * ruido * (tipo == 1 ? 1.5 * k : 1);
            case 3: return Math.max(0.5, 8.2 - 3.0 * f + g * 0.4 - (tipo == 2 ? 0.6 * k : 0));
            case 4: return (280 + 500 * f) * ruido * (tipo == 0 ? 1 + 0.3 * k : 1);
            case 5: return 9 + 10 * f + 1.5 * diurno + (lluvias ? 1.5 : 0) + g * 0.6;
            case 6: return (1.5 + 3.5 * f) * ruido * (tipo == 2 ? k : 1);
            case 7: return (0.0004 + 0.0012 * minera) * ruido * (tipo == 0 ? k : 1);
            case 8: return (0.0001 + 0.0005 * minera) * ruido * (tipo == 0 ? k : 1);
            case 9: return (0.002 + 0.005 * minera) * ruido * (tipo == 0 ? k : 1);
            case 10: return (40 + 1100 * f * f) * ruido * (tipo == 2 ? k : 1) * (lluvias ? 1.3 : 1);
            default: return (2 + 12 * f) * ruido * (tipo == 2 ? 0.5 + 0.5 * k : 1);
        }
    }

    private static String observacion(Random rnd, int par, long ronda, boolean lluvias, List<Episodio> episodios,
            int s) {
        StringBuilder sb = new StringBuilder();
        if (par <= SONDA) {
            sb.append("Lectura automatica, ronda ").append(ronda + 1);
        } else {
            sb.append("Muestra M-").append(ronda / RONDAS_LAB + 1).append('-').append(s + 1)
                    .append(", custodia CC-").append(1000 + rnd.nextInt(9000));
        }
        if (lluvias && par == 2) sb.append("; caudal alto por lluvias");
        Episodio ep = activo(episodios, ronda, s);
        if (ep != null) {
            switch (ep.tipo) {
                case 0: sb.append("; aporte de relaves aguas arriba"); break;
                case 1: sb.append("; arrastre de solidos por huaico"); break;
                default: sb.append("; descarga de colector urbano");
            }
        }
        if (rnd.nextInt(50) == 0) sb.append("; sensor recalibrado");
        return sb.toString();
    }

    private static String accion(int par, int nivel) {
        String urgencia = nivel == 3 ? "Inmediato: " : "";
        if (par >= 7 && par <= 9) return urgencia + "notificar a OEFA y muestrear aguas arriba";
        if (par == 2) return urgencia + "coordinar con SEDAPAL el ajuste de coagulante en La Atarjea";
        if (par == 10 || par == 6) return urgencia + "inspeccionar descargas de colectores cercanos";
        if (par == 3) return urgencia + "verificar vertimientos organicos y aireacion";
        return urgencia + "repetir la medicion y verificar el sensor";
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

    /** Escribe una cadena variable respetando su tope en bytes UTF-8. */
    private static int cadena(byte[] r, int p, String s, int max) {
        byte[] datos = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (datos.length > max) {
            throw new IllegalStateException("Campo de " + datos.length + " bytes excede su tope de " + max + ": " + s);
        }
        return Bytes.putCadena(r, p, s);
    }

    private static int cerrar(EscritorBloques out, byte[] r, int len) throws IOException {
        Bytes.putInt(r, Formato.OFF_LEN, len);
        out.escribirRanura(r, 0, len, Formato.ANCHO_RANURA);
        return len;
    }
}
