package lsdfms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Recuperacion del repositorio tras fallos o cierres inesperados.
 *
 * 1. Si existe pack.journal (fallo durante el commit de PACK), completa los
 *    reemplazos pendientes usando los Fnnn.dat.tmp ya validados (roll-forward),
 *    borra los indices obsoletos y actualiza metadata.cat.
 * 2. Si no hay journal, elimina temporales huerfanos (.tmp, tmp_runs): los
 *    originales y los indices anteriores siguen siendo validos.
 * 3. Verifica que metadata.cat coincida con las cabeceras fisicas; si falta o
 *    no coincide, lo reconstruye.
 * 4. Opcionalmente reconstruye los indices si faltan o estan obsoletos.
 */
final class Recuperador {
    private Recuperador() {}

    static final class Resultado {
        boolean journalRecuperado;
        int archivosConfirmados;
        int temporalesEliminados;
        boolean catalogoReconstruido;
        boolean indicesReconstruidos;
        long ms;
        String detalle;
    }

    /** Detecta de forma rapida si hay journal o temporales pendientes. */
    static boolean necesitaRecuperacion(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return false;
        if (Files.exists(dir.resolve(Compactador.JOURNAL))) return true;
        if (Files.exists(dir.resolve("tmp_runs"))) return true;
        try (var lista = Files.list(dir)) {
            for (Path p : (Iterable<Path>) lista::iterator) {
                String n = p.getFileName().toString();
                if (n.endsWith(".tmp")) return true;
            }
        }
        return false;
    }

    /** Ejecuta reparar() solo si detecta journal/temporales; devuelve null si no hacia falta. */
    static Resultado recuperarSiNecesario(Path dir, int hilos, boolean reindexar) throws Exception {
        if (!necesitaRecuperacion(dir)) return null;
        return reparar(dir, hilos, reindexar);
    }

    static Resultado reparar(Path dir, int hilos, boolean reindexar) throws Exception {
        if (!Files.isDirectory(dir)) throw new IOException("No existe el directorio de datos: " + dir);
        long t0 = System.nanoTime();
        Resultado res = new Resultado();
        Path journal = dir.resolve(Compactador.JOURNAL);
        Path journalTmp = dir.resolve(Compactador.JOURNAL + ".tmp");

        if (Files.exists(journal)) {
            List<String> lineas = Files.readAllLines(journal, StandardCharsets.UTF_8);
            if (lineas.isEmpty() || !lineas.get(0).startsWith("AQUADATA-PACK-JOURNAL")) {
                throw new IOException("Journal de PACK invalido: cabecera desconocida");
            }
            boolean primerArchivo = true;
            for (int i = 1; i < lineas.size(); i++) {
                String linea = lineas.get(i).trim();
                if (linea.isEmpty()) continue;
                String[] partes = linea.split("\\s+");
                if (partes.length != 3) throw new IOException("Journal de PACK corrupto en linea " + (i + 1));
                int num;
                int oldGen, newGen;
                try {
                    num = Integer.parseInt(partes[0]);
                    oldGen = Integer.parseInt(partes[1]);
                    newGen = Integer.parseInt(partes[2]);
                } catch (NumberFormatException e) {
                    throw new IOException("Journal de PACK corrupto en linea " + (i + 1) + ": " + linea);
                }
                Path original = Metadata.rutaDatos(dir, num);
                Path tmp = Compactador.tmpDe(original);
                if (Files.exists(original)) {
                    CabeceraArchivo cab = CabeceraArchivo.leer(original);
                    if (cab.generacion == newGen) {
                        res.archivosConfirmados++;
                        if (primerArchivo) {
                            Consola.log("RECUPERAR: %s ya tenia la generacion confirmada %d", Metadata.nombreDatos(num), newGen);
                            primerArchivo = false;
                        }
                        continue;
                    }
                    if (cab.generacion != oldGen) {
                        throw new IOException("Estado inesperado en " + Metadata.nombreDatos(num)
                                + ": generacion " + cab.generacion + " (journal esperaba " + oldGen + " o " + newGen + ")");
                    }
                }
                if (!Files.exists(tmp)) {
                    throw new IOException("No se puede completar el PACK: falta " + tmp.getFileName()
                            + " para " + Metadata.nombreDatos(num));
                }
                CabeceraArchivo cabTmp = CabeceraArchivo.leer(tmp);
                if (cabTmp.numArchivo != num || cabTmp.generacion != newGen
                        || cabTmp.finDatos != Files.size(tmp)) {
                    throw new IOException("Temporal de PACK invalido durante recuperacion: " + tmp.getFileName());
                }
                Compactador.moverAtomico(tmp, original);
                res.archivosConfirmados++;
                Consola.log("RECUPERAR: %s completado por roll-forward (generacion %d -> %d)",
                        Metadata.nombreDatos(num), oldGen, newGen);
                primerArchivo = false;
            }
            Metadata.borrarTodosLosIndices(dir);
            Files.deleteIfExists(journal);
            Files.deleteIfExists(journalTmp);
            Metadata.actualizar(dir, 0, "RECUPERACION DE PACK");
            res.journalRecuperado = true;
        }

        // Temporales huerfanos (sin journal, o restos de fases previas)
        if (Files.isDirectory(dir)) {
            List<Path> aBorrar = new ArrayList<>();
            try (var lista = Files.list(dir)) {
                for (Path p : (Iterable<Path>) lista::iterator) {
                    String n = p.getFileName().toString();
                    if (n.endsWith(".tmp") || n.endsWith(".bak")) aBorrar.add(p);
                }
            }
            for (Path p : aBorrar) {
                Files.deleteIfExists(p);
                res.temporalesEliminados++;
            }
            Path runs = dir.resolve("tmp_runs");
            if (Files.exists(runs)) {
                Indexador.borrarDirectorio(runs);
                res.temporalesEliminados++;
            }
        }
        if (res.temporalesEliminados > 0) {
            Consola.log("RECUPERAR: %d temporal(es) huerfano(s) eliminado(s)", res.temporalesEliminados);
        }

        // Coherencia catalogo <-> cabeceras fisicas
        List<Integer> nums = Metadata.descubrirArchivos(dir);
        if (!nums.isEmpty()) {
            boolean reconstruir = false;
            Metadata.Catalogo c = null;
            try {
                c = Metadata.leer(dir);
                if (c.archivos.size() != nums.size()) {
                    reconstruir = true;
                } else {
                    for (int num : nums) {
                        Path ruta = Metadata.rutaDatos(dir, num);
                        CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
                        Metadata.InfoArchivo info = c.archivo(num);
                        if (info == null || info.tamano != Files.size(ruta) || info.generacion != cab.generacion
                                || info.total != cab.totalRegistros || info.eliminados != cab.eliminados) {
                            reconstruir = true;
                            break;
                        }
                    }
                }
            } catch (IOException e) {
                reconstruir = true;
            }
            if (reconstruir) {
                Consola.log("RECUPERAR: metadata.cat ausente o incoherente con los archivos fisicos; reconstruyendo catalogo.");
                Metadata.actualizar(dir, 0, "RECUPERACION DE CATALOGO");
                res.catalogoReconstruido = true;
            }
        }

        if (reindexar && !nums.isEmpty()) {
            boolean faltan = false;
            for (int campo = 0; campo < Formato.CAMPOS.length; campo++) {
                try (Indice idx = Indice.abrir(dir, campo)) {
                    // abrir valida existencia, version y generacion
                } catch (IOException e) {
                    faltan = true;
                    break;
                }
            }
            if (faltan) {
                Consola.log("RECUPERAR: indices ausentes u obsoletos; reconstruyendo los 5 indices con INDEX()...");
                Indexador.construir(dir, hilos, true);
                res.indicesReconstruidos = true;
            }
        }

        res.ms = (System.nanoTime() - t0) / 1_000_000;
        StringBuilder sb = new StringBuilder();
        if (res.journalRecuperado) sb.append("journal de PACK completado (").append(res.archivosConfirmados).append(" archivo(s))");
        if (res.temporalesEliminados > 0) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(res.temporalesEliminados).append(" temporal(es) eliminado(s)");
        }
        if (res.catalogoReconstruido) {
            if (sb.length() > 0) sb.append("; ");
            sb.append("catalogo reconstruido");
        }
        if (res.indicesReconstruidos) {
            if (sb.length() > 0) sb.append("; ");
            sb.append("indices reconstruidos");
        }
        if (sb.length() == 0) sb.append("repositorio coherente, sin cambios pendientes");
        res.detalle = sb.toString();
        Consola.log("RECUPERAR terminado: %s (%,d ms)", res.detalle, res.ms);
        return res;
    }
}
