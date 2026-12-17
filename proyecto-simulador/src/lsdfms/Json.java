package lsdfms;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON minimo para la API: serializa Map/List/String/Number/Boolean/null y
 * parsea los cuerpos de las solicitudes. Evita depender de una libreria
 * externa (el proyecto solo usa el JDK).
 */
final class Json {
    private Json() {}

    /** Objeto ordenado a partir de pares clave, valor. */
    static Map<String, Object> obj(Object... pares) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pares.length; i += 2) m.put((String) pares[i], pares[i + 1]);
        return m;
    }

    static String escribir(Object v) {
        StringBuilder sb = new StringBuilder();
        escribir(sb, v);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void escribir(StringBuilder sb, Object v) {
        if (v == null) {
            sb.append("null");
        } else if (v instanceof String) {
            cadena(sb, (String) v);
        } else if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) sb.append("null");
            else sb.append(numeroPlano(d));
        } else if (v instanceof Number || v instanceof Boolean) {
            sb.append(v);
        } else if (v instanceof Map) {
            sb.append('{');
            boolean primero = true;
            for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) {
                if (!primero) sb.append(',');
                primero = false;
                cadena(sb, e.getKey());
                sb.append(':');
                escribir(sb, e.getValue());
            }
            sb.append('}');
        } else if (v instanceof Iterable) {
            sb.append('[');
            boolean primero = true;
            for (Object x : (Iterable<Object>) v) {
                if (!primero) sb.append(',');
                primero = false;
                escribir(sb, x);
            }
            sb.append(']');
        } else {
            cadena(sb, v.toString());
        }
    }

    /** Numero sin notacion cientifica innecesaria (los umbrales de metales son muy pequenos). */
    private static String numeroPlano(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
        return new java.math.BigDecimal(d).round(new java.math.MathContext(10)).stripTrailingZeros().toPlainString();
    }

    private static void cadena(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c);
            }
        }
        sb.append('"');
    }

    // ------------------------------------------------------------------ parser

    static Object parsear(String texto) {
        Json.Parser p = new Json.Parser(texto);
        p.espacios();
        Object v = p.valor();
        p.espacios();
        if (p.i != texto.length()) throw p.error("contenido sobrante");
        return v;
    }

    private static final class Parser {
        final String s;
        int i;
        int profundidad; // acotada: un cuerpo con miles de '[' agotaria la pila del hilo HTTP

        Parser(String s) {
            this.s = s;
        }

        IllegalArgumentException error(String motivo) {
            return new IllegalArgumentException("JSON invalido en la posicion " + i + ": " + motivo);
        }

        void espacios() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        Object valor() {
            if (i >= s.length()) throw error("fin inesperado");
            char c = s.charAt(i);
            if ((c == '{' || c == '[') && profundidad >= 32) throw error("anidamiento mayor que 32 niveles");
            if (c == '{') return anidado(true);
            if (c == '[') return anidado(false);
            if (c == '"') return texto();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            return numero();
        }

        Object anidado(boolean esObjeto) {
            profundidad++;
            try {
                return esObjeto ? objeto() : arreglo();
            } finally {
                profundidad--;
            }
        }

        Map<String, Object> objeto() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++;
            espacios();
            if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
            while (true) {
                espacios();
                if (i >= s.length() || s.charAt(i) != '"') throw error("se esperaba una clave");
                String k = texto();
                espacios();
                if (i >= s.length() || s.charAt(i++) != ':') throw error("se esperaba ':'");
                espacios();
                m.put(k, valor());
                espacios();
                if (i >= s.length()) throw error("objeto sin cerrar");
                char c = s.charAt(i++);
                if (c == '}') return m;
                if (c != ',') throw error("se esperaba ',' o '}'");
            }
        }

        List<Object> arreglo() {
            List<Object> l = new ArrayList<>();
            i++;
            espacios();
            if (i < s.length() && s.charAt(i) == ']') { i++; return l; }
            while (true) {
                espacios();
                l.add(valor());
                espacios();
                if (i >= s.length()) throw error("arreglo sin cerrar");
                char c = s.charAt(i++);
                if (c == ']') return l;
                if (c != ',') throw error("se esperaba ',' o ']'");
            }
        }

        String texto() {
            StringBuilder sb = new StringBuilder();
            i++;
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (i >= s.length()) break;
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n': sb.append('\n'); break;
                        case 't': sb.append('\t'); break;
                        case 'r': sb.append('\r'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'u':
                            if (i + 4 > s.length()) throw error("escape \\u incompleto");
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                            break;
                        default: sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw error("cadena sin cerrar");
        }

        Number numero() {
            int ini = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            String t = s.substring(ini, i);
            if (t.isEmpty()) throw error("valor desconocido");
            try {
                if (t.contains(".") || t.contains("e") || t.contains("E")) return Double.parseDouble(t);
                return Long.parseLong(t);
            } catch (NumberFormatException e) {
                throw error("numero invalido '" + t + "'");
            }
        }
    }
}
