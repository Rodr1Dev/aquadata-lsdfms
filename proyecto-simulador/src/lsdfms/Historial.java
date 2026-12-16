package lsdfms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Historial persistente de operaciones en resultados/historial.jsonl
 * (una linea JSON por operacion). Lo escriben tanto la CLI como la API web.
 */
final class Historial {
    private Historial() {}

    static final String ARCHIVO = "historial.jsonl";

    static synchronized void registrar(Path resultadosDir, String id, String tipo, Map<String, String> parametros,
            String estado, long inicioMs, long duracionMs, String resumen, String metricasJson, String error) {
        if (resultadosDir == null) return;
        try {
            Files.createDirectories(resultadosDir);
            String linea = Json.objeto(
                    "fecha", Json.quote(Fechas.iso(System.currentTimeMillis())),
                    "id", Json.quote(id),
                    "tipo", Json.quote(tipo),
                    "parametros", Json.mapa(parametros),
                    "estado", Json.quote(estado),
                    "inicio", Json.quote(Fechas.iso(inicioMs)),
                    "duracionMs", Json.entero(Math.max(0, duracionMs)),
                    "resumen", resumen == null ? "null" : Json.quote(resumen),
                    "metricas", (metricasJson == null || metricasJson.isBlank()) ? "{}" : metricasJson,
                    "error", error == null ? "null" : Json.quote(error));
            Files.writeString(resultadosDir.resolve(ARCHIVO), linea + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            Consola.log("Aviso: no se pudo escribir el historial en %s: %s", resultadosDir, e.getMessage());
        }
    }

    /** Lineas JSON validas del historial, en orden cronologico. */
    static List<String> leerLineas(Path resultadosDir) {
        List<String> res = new ArrayList<>();
        if (resultadosDir == null) return res;
        Path ruta = resultadosDir.resolve(ARCHIVO);
        if (!Files.exists(ruta)) return res;
        try {
            for (String l : Files.readAllLines(ruta, StandardCharsets.UTF_8)) {
                String t = l.trim();
                if (t.startsWith("{") && t.endsWith("}")) res.add(t);
            }
        } catch (IOException e) {
            Consola.log("Aviso: no se pudo leer el historial: %s", e.getMessage());
        }
        return res;
    }

    /** Ultimas 'limite' operaciones, de la mas reciente a la mas antigua. */
    static List<String> ultimas(Path resultadosDir, int limite) {
        List<String> lineas = leerLineas(resultadosDir);
        List<String> res = new ArrayList<>();
        for (int i = lineas.size() - 1; i >= 0 && res.size() < Math.max(0, limite); i--) res.add(lineas.get(i));
        return res;
    }

    static String arregloJson(Path resultadosDir, int limite) {
        return Json.arreglo(ultimas(resultadosDir, limite));
    }
}
