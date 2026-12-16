package lsdfms;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Comprueba (en paralelo) que metadata, datos e indice son consistentes:
 *  1. El catalogo coincide con las cabeceras y tamanos de F1..Fn.
 *  2. Cada columna del indice tiene tantas entradas como registros activos.
 *  3. Datos -> indice: para 1 de cada 'paso' registros activos, las 5
 *     columnas contienen exactamente (clave, ubicacion) (busqueda binaria
 *     compuesta).
 *  4. Indice -> datos: una muestra de entradas de cada columna apunta a un
 *     registro activo cuya clave coincide, y las claves estan en orden.
 */
final class Verificador {
    private Verificador() {}

    static final class Resultado {
        boolean ok;
        long activos, referencias, errores, ms;
        final List<String> detalle = new ArrayList<>();
    }

    static boolean verificar(Path dir, int hilos, int paso) throws Exception {
        return ejecutar(dir, hilos, paso).ok;
    }

    static Resultado ejecutar(Path dir, int hilos, int paso) throws Exception {
        if (paso < 1) throw new IllegalArgumentException("paso debe ser >= 1");
        Metadata.Catalogo cat = Metadata.leer(dir);
        final Resultado res = new Resultado();
        long t0 = System.nanoTime();
        boolean catalogo = Recuperador.coincide(dir, cat);
        res.detalle.add("Catalogo <-> cabeceras: " + (catalogo ? "OK" : "ERROR"));
        if (!catalogo) res.errores++;

        final long[] cuenta = new long[3]; // activos, referencias, errores
        List<PoolHilos.Tarea> tareas = new ArrayList<>();
        for (Metadata.InfoArchivo a : cat.archivos) {
            final int num = a.num;
            tareas.add(() -> {
                Path ruta = Metadata.rutaDatos(dir, num);
                CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
                long activos = 0, refs = 0, errores = 0;
                Indice[] col = new Indice[Formato.CAMPOS.length];
                try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab)) {
                    for (int c = 0; c < col.length; c++) col[c] = Indice.abrir(dir, c);
                    byte[] b = in.buf;
                    while (in.siguiente()) {
                        if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                        activos++;
                        if (activos % paso != 0) continue;
                        long esperado = Formato.ubicacion(num, in.offset);
                        for (int c = 0; c < col.length; c++) {
                            refs++;
                            if (!col[c].contiene(Formato.clave(b, in.pos, c), esperado)) errores++;
                        }
                    }
                } finally {
                    for (Indice i : col) {
                        if (i != null) i.close();
                    }
                }
                synchronized (cuenta) {
                    cuenta[0] += activos;
                    cuenta[1] += refs;
                    cuenta[2] += errores;
                }
                Consola.hilo("VERIFICAR %s: %,d activos, %,d referencias datos->indice, %d errores",
                        Metadata.nombreDatos(num), activos, refs, errores);
            });
        }
        PoolHilos.ejecutar("verif", hilos, tareas);
        res.activos = cuenta[0];
        res.referencias = cuenta[1];
        res.errores += cuenta[2];

        for (int c = 0; c < Formato.CAMPOS.length; c++) {
            try (Indice idx = Indice.abrir(dir, c)) {
                boolean igual = idx.entradas == res.activos;
                if (!igual) res.errores++;
                long muestras = Math.min(idx.entradas, 200), malas = 0, anterior = Long.MIN_VALUE;
                for (long m = 0; m < muestras; m++) {
                    long i = m * idx.entradas / muestras;
                    long clave = idx.claveEn(i);
                    long ubic = idx.ubicacionEn(i);
                    byte[] reg = Metadata.leerRegistro(dir, ubic);
                    if (clave < anterior || reg[Formato.OFF_MARCA] != Formato.ACTIVO || Formato.clave(reg, 0,
                            c) != clave) {
                        malas++;
                    }
                    anterior = clave;
                }
                res.referencias += muestras;
                res.errores += malas;
                String linea = String.format("Columna %-9s: %,d entradas vs %,d activos -> %s; %d entradas indice->datos,"
                        + " %d errores", Formato.CAMPOS[c], idx.entradas, res.activos, igual ? "OK" : "ERROR", muestras,
                        malas);
                res.detalle.add(linea);
            }
        }
        res.ms = (System.nanoTime() - t0) / 1_000_000;
        res.ok = res.errores == 0;
        for (String l : res.detalle) Consola.log("  %s", l);
        Consola.log("VERIFICAR: %s (%,d referencias comprobadas, %d errores, %,d ms)",
                res.ok ? "CORRECTO" : "INCONSISTENTE", res.referencias, res.errores, res.ms);
        return res;
    }
}
