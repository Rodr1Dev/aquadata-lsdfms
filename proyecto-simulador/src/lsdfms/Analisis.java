package lsdfms;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Consultas de lectura para la interfaz que no son simples busquedas:
 *  - serie: ultimas mediciones de un parametro en una estacion, para graficar
 *    contra los umbrales operativos;
 *  - ejemploIndice: los N registros de un tramo de un archivo y, por cada
 *    campo, el orden de sus posiciones (la tabla DATA / INDEX del enunciado)
 *    calculado con el mismo merge sort que usa INDEX().
 */
final class Analisis {
    private Analisis() {}

    private static final int BLOQUE = 1000;
    private static final int MAX_EXAMINADOS = 40_000;

    /**
     * La columna estacion ordena por (estacion, ubicacion) y la ubicacion crece
     * con el archivo y el offset, es decir, en orden cronologico. Se recorre
     * desde el final hacia atras hasta juntar 'limite' mediciones del parametro.
     */
    static Map<String, Object> serie(Path dir, long estacion, int parametro, int limite) throws IOException {
        if (Dominio.estacion(estacion) == null) throw new IllegalArgumentException("Estacion inexistente: " + estacion);
        if (parametro < 1 || parametro >= Dominio.PARAMETROS.length) {
            throw new IllegalArgumentException("Parametro fuera de rango (1.." + (Dominio.PARAMETROS.length - 1) + ")");
        }
        if (limite < 10 || limite > 500) throw new IllegalArgumentException("limite debe estar entre 10 y 500");
        long t0 = System.nanoTime();
        List<Object> puntos = new ArrayList<>();
        long examinados = 0, total;
        try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ESTACION); AccesoDirecto acceso = new AccesoDirecto(dir)) {
            total = idx.contar(estacion, estacion);
            long fin = total;
            while (fin > 0 && puntos.size() < limite && examinados < MAX_EXAMINADOS) {
                long inicio = Math.max(0, fin - BLOQUE);
                ListaLong u = idx.ubicaciones(estacion, estacion, inicio, (int) (fin - inicio));
                for (int i = u.n - 1; i >= 0 && puntos.size() < limite; i--) {
                    examinados++;
                    byte[] reg = acceso.leer(u.datos[i]);
                    if (reg[Formato.OFF_TIPO] != Formato.TIPO_MEDICION || reg[Formato.OFF_MARCA] != Formato.ACTIVO
                            || Bytes.getInt(reg, Formato.OFF_PARAMETRO) != parametro) {
                        continue;
                    }
                    Registro r = Registro.decodificar(reg, 0);
                    puntos.add(Json.obj("timestamp", r.ts, "fecha", r.fecha(), "valor", r.valor, "nivel", r.nivel,
                            "id", r.id));
                }
                fin = inicio;
            }
        }
        Collections.reverse(puntos);
        Dominio.Parametro p = Dominio.PARAMETROS[parametro];
        List<Object> lineas = new ArrayList<>();
        if (parametro == 1) {
            double[][] ph = {{6.5, 8.5}, {6.0, 9.0}, {5.5, 9.5}};
            for (int nivel = 0; nivel < 3; nivel++) {
                for (double v : ph[nivel]) lineas.add(Json.obj("valor", v, "nivel", nivel));
            }
        } else {
            for (int nivel = 0; nivel < p.lim.length; nivel++) lineas.add(Json.obj("valor", p.lim[nivel], "nivel",
                    nivel));
        }
        return Json.obj("estacion", estacion, "estacionNombre", Dominio.nombreEstacion(estacion),
                "parametro", parametro, "parametroNombre", p.nombre, "unidad", p.unidad, "umbral", p.umbral,
                "inverso", p.inverso, "lineas", lineas, "puntos", puntos, "registrosEstacion", total,
                "examinados", examinados, "ms", (System.nanoTime() - t0) / 1_000_000);
    }

    /**
     * n registros del archivo en las posiciones desde, desde + paso, desde + 2*paso, ...
     * (posiciones desde 1) y su indice por cada campo. Con paso 1 los registros
     * consecutivos ya estan ordenados por id y por fecha; un paso mayor mezcla
     * estaciones y parametros como en la tabla del enunciado.
     */
    static Map<String, Object> ejemploIndice(Path dir, int archivo, long desde, int n, int paso) throws IOException {
        if (n < 2 || n > 20) throw new IllegalArgumentException("n debe estar entre 2 y 20");
        if (paso < 1 || paso > 100_000) throw new IllegalArgumentException("paso debe estar entre 1 y 100000");
        CabeceraArchivo cab = CabeceraArchivo.leer(Metadata.rutaDatos(dir, archivo));
        long ultimo = desde + (long) (n - 1) * paso;
        if (desde < 1 || ultimo > cab.totalRegistros) {
            throw new IllegalArgumentException("Tramo fuera de rango (1.." + cab.totalRegistros + ")");
        }
        final int campos = Formato.CAMPOS.length;
        long[][] claves = new long[campos][n];
        List<Object> registros = new ArrayList<>();
        try (AccesoDirecto acceso = new AccesoDirecto(dir)) {
            for (int i = 0; i < n; i++) {
                long posArchivo = desde + (long) i * paso;
                long offset = cab.offsetRanura(posArchivo - 1);
                byte[] b = acceso.leer(Formato.ubicacion(archivo, offset));
                for (int c = 0; c < campos; c++) claves[c][i] = Formato.clave(b, 0, c);
                Registro r = Registro.decodificar(b, 0);
                registros.add(Json.obj("pos", i + 1, "posArchivo", posArchivo, "offset", offset, "id", r.id,
                        "tipo", Formato.TIPOS[r.tipo], "marca", r.marca == Formato.ACTIVO ? "ACTIVO" : "ELIMINADO",
                        "estacion", r.estacion, "estacionNombre", Dominio.nombreEstacion(r.estacion),
                        "parametro", r.parametro, "parametroNombre", Dominio.nombreParametro(r.parametro),
                        "timestamp", r.ts, "fecha", r.fecha(), "cuenca", r.cuenca,
                        "cuencaNombre", Dominio.nombreCuenca(r.cuenca), "longitud", r.longitud, "resumen",
                                r.resumen()));
            }
        }
        Map<String, Object> indice = new java.util.LinkedHashMap<>();
        long[] tk = new long[n], tv = new long[n];
        for (int c = 0; c < campos; c++) {
            long[] pos = new long[n];
            for (int i = 0; i < n; i++) pos[i] = i + 1;
            long[] k = claves[c].clone();
            Ordenamiento.ordenar(k, pos, n, tk, tv);
            List<Object> orden = new ArrayList<>();
            for (long p : pos) orden.add(p);
            indice.put(Formato.CAMPOS[c], orden);
        }
        return Json.obj("archivo", archivo, "archivoNombre", Metadata.nombreDatos(archivo), "desde", desde, "paso",
                paso,
                "anchoRanura", cab.ancho, "cabecera", Formato.TAM_CABECERA, "registros", registros, "indice", indice);
    }
}
