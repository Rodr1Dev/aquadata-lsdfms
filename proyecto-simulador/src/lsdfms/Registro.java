package lsdfms;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Vista decodificada de un registro (para mostrarlo; INDEX y PACK trabajan
 * directamente sobre los bytes para no crear objetos).
 *
 * Carga util por tipo (a partir del byte 38):
 *
 * MEDICION  38 float64 valor   46 byte nivel (0..3)
 *           47 cadena unidad | cadena metodo | cadena observacion
 * ESTACION  38 int altitud  42 int latitud*1e6  46 int longitud*1e6
 *           50 cadena nombre | cadena distrito | cadena descripcion
 * ALERTA    38 byte nivel (1..3)  39 cadena mensaje | cadena accion
 *
 * Cadena = 2 bytes con la longitud + bytes UTF-8 (campos de longitud variable).
 */
final class Registro {
    int longitud;
    byte tipo;
    byte marca;
    long id;
    long estacion;
    long ts;
    int parametro;
    int cuenca;

    double valor;
    int nivel = -1;
    String unidad, metodo, observacion;

    int altitud;
    double latitud, longitud2;
    String nombre, distrito, descripcion;

    String mensaje, accion;

    static final DateTimeFormatter FECHA =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.ofHours(-5));

    static Registro decodificar(byte[] b, int p) {
        Registro r = new Registro();
        r.longitud = Bytes.getInt(b, p + Formato.OFF_LEN);
        r.tipo = b[p + Formato.OFF_TIPO];
        r.marca = b[p + Formato.OFF_MARCA];
        r.id = Bytes.getLong(b, p + Formato.OFF_ID);
        r.estacion = Bytes.getLong(b, p + Formato.OFF_ESTACION);
        r.ts = Bytes.getLong(b, p + Formato.OFF_TS);
        r.parametro = Bytes.getInt(b, p + Formato.OFF_PARAMETRO);
        r.cuenca = Bytes.getInt(b, p + Formato.OFF_CUENCA);
        int q;
        switch (r.tipo) {
            case Formato.TIPO_MEDICION:
                r.valor = Double.longBitsToDouble(Bytes.getLong(b, p + Formato.OFF_M_VALOR));
                r.nivel = b[p + Formato.OFF_M_NIVEL];
                q = p + Formato.OFF_M_UNIDAD;
                r.unidad = Bytes.getCadena(b, q);
                q += 2 + Bytes.lenCadena(b, q);
                r.metodo = Bytes.getCadena(b, q);
                q += 2 + Bytes.lenCadena(b, q);
                r.observacion = Bytes.getCadena(b, q);
                break;
            case Formato.TIPO_ESTACION:
                r.altitud = Bytes.getInt(b, p + Formato.OFF_E_ALTITUD);
                r.latitud = Bytes.getInt(b, p + Formato.OFF_E_LATITUD) / 1e6;
                r.longitud2 = Bytes.getInt(b, p + Formato.OFF_E_LONGITUD) / 1e6;
                q = p + Formato.OFF_E_NOMBRE;
                r.nombre = Bytes.getCadena(b, q);
                q += 2 + Bytes.lenCadena(b, q);
                r.distrito = Bytes.getCadena(b, q);
                q += 2 + Bytes.lenCadena(b, q);
                r.descripcion = Bytes.getCadena(b, q);
                break;
            case Formato.TIPO_ALERTA:
                r.nivel = b[p + Formato.OFF_A_NIVEL];
                q = p + Formato.OFF_A_MENSAJE;
                r.mensaje = Bytes.getCadena(b, q);
                q += 2 + Bytes.lenCadena(b, q);
                r.accion = Bytes.getCadena(b, q);
                break;
            default:
                throw new IllegalStateException("Tipo de registro desconocido: " + r.tipo);
        }
        return r;
    }

    String fecha() {
        return FECHA.format(Instant.ofEpochMilli(ts));
    }

    String resumen() {
        String est = Dominio.nombreEstacion(estacion);
        switch (tipo) {
            case Formato.TIPO_MEDICION:
                return String.format(Locale.US, "%s %s = %s %s [%s]", est, Dominio.nombreParametro(parametro),
                        formatoValor(valor), unidad, Dominio.nombreNivel(nivel));
            case Formato.TIPO_ESTACION:
                return String.format(Locale.US, "Ficha %s (%s, %d msnm)", nombre, distrito, altitud);
            default:
                return String.format(Locale.US, "%s %s: %s", Dominio.nombreNivel(nivel), est, mensaje);
        }
    }

    String describir() {
        String comun = String.format(Locale.US, "%-8s id=%d %s %s | %s | %s (%d bytes)%s", Formato.TIPOS[tipo], id,
                Dominio.nombreEstacion(estacion), fecha(), Dominio.nombreCuenca(cuenca),
                Dominio.nombreParametro(parametro), longitud,
                marca == Formato.ELIMINADO ? " [ELIMINADO LOGICAMENTE]" : "");
        switch (tipo) {
            case Formato.TIPO_MEDICION:
                return comun + String.format(Locale.US,
                        "%n           valor=%s %s nivel=%s metodo=\"%s\"%n           obs=\"%s\"",
                        formatoValor(valor), unidad, Dominio.nombreNivel(nivel), metodo, observacion);
            case Formato.TIPO_ESTACION:
                return comun + String.format(Locale.US, "%n           %s, %s, %d msnm (%.4f, %.4f): %s",
                        nombre, distrito, altitud, latitud, longitud2, descripcion);
            default:
                return comun + String.format(Locale.US, "%n           %s: %s | accion: %s", Dominio.nombreNivel(nivel),
                        mensaje, accion);
        }
    }

    static String formatoValor(double v) {
        if (v != 0 && Math.abs(v) < 0.1) return String.format(Locale.US, "%.4f", v);
        return String.format(Locale.US, "%.2f", v);
    }
}
