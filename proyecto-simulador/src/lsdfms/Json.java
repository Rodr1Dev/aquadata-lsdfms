package lsdfms;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Escritura manual de JSON (sin librerias externas) para la API y el historial. */
final class Json {
    private Json() {}

    static String quote(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /** Construye un objeto a partir de pares [clave, valorJson] donde valorJson ya es JSON valido. */
    static String objeto(String... pares) {
        if (pares.length % 2 != 0) throw new IllegalArgumentException("Numero impar de elementos en Json.objeto");
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < pares.length; i += 2) {
            if (i > 0) sb.append(',');
            sb.append(quote(pares[i])).append(':').append(pares[i + 1] == null ? "null" : pares[i + 1]);
        }
        sb.append('}');
        return sb.toString();
    }

    static String arreglo(List<String> elementosJson) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < elementosJson.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(elementosJson.get(i));
        }
        sb.append(']');
        return sb.toString();
    }

    static String mapa(Map<String, String> mapa) {
        StringBuilder sb = new StringBuilder("{");
        boolean primero = true;
        if (mapa != null) {
            for (Map.Entry<String, String> e : mapa.entrySet()) {
                if (!primero) sb.append(',');
                primero = false;
                sb.append(quote(e.getKey())).append(':').append(quote(e.getValue()));
            }
        }
        sb.append('}');
        return sb.toString();
    }

    static String numero(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "null";
        return String.format(Locale.US, "%.4f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    static String entero(long v) {
        return Long.toString(v);
    }

    static String booleano(boolean v) {
        return v ? "true" : "false";
    }

    static String nulo() {
        return "null";
    }
}
