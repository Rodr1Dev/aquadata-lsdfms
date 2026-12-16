package lsdfms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Recuperacion tras un cierre inesperado. Deja el repositorio en un estado
 * coherente siguiendo el contrato de PACK (ver Compactador):
 *
 *  1. Con pack.journal: el PACK paso el punto de confirmacion. Se completan
 *     los reemplazos pendientes con los .tmp ya validados (roll-forward),
 *     se borra el indice obsoleto, se actualiza la metadata y se borra el
 *     journal.
 *  2. Sin journal: los Fk.dat.tmp que queden son de un PACK cortado antes de
 *     confirmar; los originales siguen siendo validos y los .tmp se borran.
 *     Tambien se limpian temporales de INDEX y del catalogo.
 *  3. Si metadata.cat falta, esta corrupto o no coincide con las cabeceras,
 *     se reconstruye desde las cabeceras fisicas.
 */
final class Recuperador {
    private Recuperador() {}

    static List<String> recuperar(Path dir) throws IOException {
        List<String> acciones = new ArrayList<>();
        if (!Files.isDirectory(dir)) throw new IOException("No existe la carpeta de datos '" + dir + "'");
        Path journal = dir.resolve(Compactador.JOURNAL);
        if (Files.exists(journal)) {
            List<String> lineas = Files.readAllLines(journal, StandardCharsets.UTF_8);
            if (lineas.isEmpty() || !lineas.get(0).startsWith("PACK")) {
                throw new IOException(Compactador.JOURNAL + " ilegible; revise la carpeta manualmente");
            }
            int archivos = 0;
            for (String l : lineas.subList(1, lineas.size())) {
                if (l.isBlank()) continue;
                String[] p = l.trim().split(" ");
                Path original = dir.resolve(p[0]);
                int esperada = Integer.parseInt(p[1]);
                Path tmp = Compactador.temporal(original);
                if (Files.exists(tmp)) {
                    CabeceraArchivo c = CabeceraArchivo.leer(tmp);
                    if (c.generacion != esperada) {
                        throw new IOException(tmp.getFileName() + " tiene generacion " + c.generacion + " y el journal espera "
                                + esperada);
                    }
                    Metadata.mover(tmp, original);
                    acciones.add("PACK confirmado: " + p[0] + " reemplazado por su version compacta (generacion "
                            + esperada + ")");
                } else {
                    int actual = CabeceraArchivo.leer(original).generacion;
                    if (actual != esperada) {
                        throw new IOException(p[0] + " tiene generacion " + actual + " y no hay temporal; el journal espera "
                                + esperada);
                    }
                    acciones.add("PACK confirmado: " + p[0] + " ya estaba reemplazado");
                }
                archivos++;
            }
            Compactador.finalizar(dir, archivos, "RECUPERAR PACK");
            acciones.add("Journal cerrado, indice obsoleto eliminado y metadata actualizada: ejecute INDEX");
        } else {
            try (var lista = Files.list(dir)) {
                for (Path p : (Iterable<Path>) lista::iterator) {
                    String n = p.getFileName().toString();
                    if (n.matches("F\\d{3}\\.dat\\.tmp") || n.equals(Metadata.INDICE + ".tmp")
                            || n.equals(Metadata.ARCHIVO + ".tmp") || n.equals(Compactador.JOURNAL + ".tmp")) {
                        Files.delete(p);
                        acciones.add("Temporal huerfano eliminado: " + n + " (los originales siguen validos)");
                    }
                }
            }
        }
        if (Files.exists(dir.resolve(Indexador.DIR_RUNS))) {
            Indexador.borrarDirectorio(dir.resolve(Indexador.DIR_RUNS));
            acciones.add("Runs de un INDEX interrumpido eliminados");
        }

        Metadata.Catalogo cat;
        try {
            cat = Metadata.leer(dir);
            if (!coincide(dir, cat)) {
                cat = Metadata.reconstruir(dir);
                acciones.add("Catalogo desactualizado respecto a las cabeceras: reconstruido");
            }
        } catch (IOException e) {
            boolean existia = Files.exists(dir.resolve(Metadata.ARCHIVO));
            cat = Metadata.reconstruir(dir);
            acciones.add("Catalogo reconstruido desde las cabeceras ("
                    + (existia ? e.getMessage() : "metadata.cat no existia") + ")");
        }

        if (acciones.isEmpty()) acciones.add("Repositorio coherente: no habia nada que recuperar");
        if (Metadata.existeIndice(dir)) {
            try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
                acciones.add("Indice vigente: " + idx.entradas + " entradas por columna");
            } catch (IOException e) {
                acciones.add("Indice no utilizable (" + e.getMessage() + ")");
            }
        } else {
            acciones.add("No hay indice: ejecute INDEX");
        }
        acciones.add(String.format("Catalogo: %d archivos, %,d registros, %,d eliminados logicamente",
                cat.archivos.size(),
                cat.totalRegistros(), cat.totalEliminados()));
        return acciones;
    }

    /** El catalogo coincide con las cabeceras y tamanos fisicos? */
    static boolean coincide(Path dir, Metadata.Catalogo cat) throws IOException {
        if (cat.archivos.isEmpty() || Files.exists(Metadata.rutaDatos(dir, cat.archivos.size() + 1))) return false;
        for (Metadata.InfoArchivo a : cat.archivos) {
            Path ruta = Metadata.rutaDatos(dir, a.num);
            if (!Files.exists(ruta)) return false;
            CabeceraArchivo c = CabeceraArchivo.leer(ruta);
            if (c.totalRegistros != a.total || c.eliminados != a.eliminados || c.generacion != a.generacion
                    || Files.size(ruta) != a.tamano) {
                return false;
            }
        }
        return true;
    }
}
