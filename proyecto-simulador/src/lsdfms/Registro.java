package lsdfms;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Vista decodificada de un registro AquaData v2 (solo para mostrarlo; INDEX y PACK
 * trabajan directamente sobre los bytes para no crear objetos).
 *
 * Carga util por tipo (a partir del byte 38):
 *  MEDICION (1): double valor, byte nivel, cadena unidad, cadena metodo, cadena observacion
 *  ESTACION (2): int altitud, int latitud*1e6, int longitud*1e6,
 *                cadena nombre, cadena distrito, cadena descripcion
 *  ALERTA   (3): byte nivel, cadena mensaje, cadena accion
 */
final class Registro {
    static final DateTimeFormatter FECHA =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.ofHours(-5));

    int longitud;
    byte tipo;
    byte marca;
    long id;
    long estacion;
    long ts;
    int parametro;
    int cuenca;

    // MEDICION
    double valor;
    byte nivel;
    String unidad, metodo, observacion;

    // ESTACION
    int altitud, latitudE6, longitudE6;
    String nombre, distrito, descripcion;

    // ALERTA
    String mensaje, accion;

    private static String leerCadena(byte[] b, int p, int fin) {
        if (p + 2 > fin) throw new IllegalStateException("Registro corrupto: cadena truncada en offset " + p);
        int n = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
        if (p + 2 + n > fin) throw new IllegalStateException("Registro corrupto: cadena excede el registro en offset " + p);
        return new String(b, p + 2, n, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static int avanzarCadena(byte[] b, int p, int fin) {
        if (p + 2 > fin) throw new IllegalStateException("Registro corrupto: cadena truncada en offset " + p);
        int n = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
        if (p + 2 + n > fin) throw new IllegalStateException("Registro corrupto: cadena excede el registro en offset " + p);
        return p + 2 + n;
    }

    static int nivelDe(byte[] b, int p) {
        byte tipo = b[p + Formato.OFF_TIPO];
        if (tipo == Formato.TIPO_MEDICION) return b[p + Formato.OFF_M_NIVEL] & 0xFF;
        if (tipo == Formato.TIPO_ALERTA) return b[p + Formato.OFF_A_NIVEL] & 0xFF;
        return -1;
    }

    static Registro decodificar(byte[] b, int p) {
        Registro r = new Registro();
        r.longitud = Bytes.getInt(b, p + Formato.OFF_LEN);
        int fin = p + r.longitud;
        if (r.longitud < Formato.OFF_CARGA || fin > b.length) {
            throw new IllegalStateException("Longitud de registro invalida: " + r.longitud);
        }
        try {
            Formato.validarComun(b, p, r.longitud);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
        r.tipo = b[p + Formato.OFF_TIPO];
        r.marca = b[p + Formato.OFF_MARCA];
        r.id = Bytes.getLong(b, p + Formato.OFF_ID);
        r.estacion = Bytes.getLong(b, p + Formato.OFF_ESTACION);
        r.ts = Bytes.getLong(b, p + Formato.OFF_TS);
        r.parametro = Bytes.getInt(b, p + Formato.OFF_PARAMETRO);
        r.cuenca = Bytes.getInt(b, p + Formato.OFF_CUENCA);
        int c = p + Formato.OFF_CARGA;
        switch (r.tipo) {
            case Formato.TIPO_MEDICION: {
                if (c + 9 > fin) throw new IllegalStateException("Registro MEDICION truncado");
                r.valor = Double.longBitsToDouble(Bytes.getLong(b, c));
                r.nivel = b[c + 8];
                int q = c + 9;
                r.unidad = leerCadena(b, q, fin);
                q = avanzarCadena(b, q, fin);
                r.metodo = leerCadena(b, q, fin);
                q = avanzarCadena(b, q, fin);
                r.observacion = leerCadena(b, q, fin);
                break;
            }
            case Formato.TIPO_ESTACION: {
                if (c + 12 > fin) throw new IllegalStateException("Registro ESTACION truncado");
                r.altitud = Bytes.getInt(b, c);
                r.latitudE6 = Bytes.getInt(b, c + 4);
                r.longitudE6 = Bytes.getInt(b, c + 8);
                int q = c + 12;
                r.nombre = leerCadena(b, q, fin);
                q = avanzarCadena(b, q, fin);
                r.distrito = leerCadena(b, q, fin);
                q = avanzarCadena(b, q, fin);
                r.descripcion = leerCadena(b, q, fin);
                break;
            }
            case Formato.TIPO_ALERTA: {
                if (c + 1 > fin) throw new IllegalStateException("Registro ALERTA truncado");
                r.nivel = b[c];
                int q = c + 1;
                r.mensaje = leerCadena(b, q, fin);
                q = avanzarCadena(b, q, fin);
                r.accion = leerCadena(b, q, fin);
                break;
            }
            default:
                throw new IllegalStateException("Tipo de registro desconocido: " + r.tipo);
        }
        return r;
    }

    static String fecha(long ts) {
        return FECHA.format(Instant.ofEpochMilli(ts));
    }

    String descripcionCorta() {
        String estado = marca == Formato.ELIMINADO ? " [ELIMINADO LOGICAMENTE]" : "";
        switch (tipo) {
            case Formato.TIPO_MEDICION:
                return String.format(Locale.US, "MEDICION id=%d %s %s=%s %s [%s] marca=%s%s",
                        id, Dominio.nombreEstacion((int) estacion), Dominio.nombreParametro(parametro),
                        Dominio.formatearValor(parametro, valor), unidad, Dominio.nombreNivel(nivel),
                        marca == Formato.ELIMINADO ? "ELIMINADO" : "ACTIVO", estado);
            case Formato.TIPO_ESTACION:
                return String.format(Locale.US, "ESTACION id=%d codigo=%d %s distrito=%s (%s) altitud=%d msnm%s",
                        id, estacion, nombre, distrito, Dominio.nombreCuenca(cuenca), altitud, estado);
            default:
                return String.format(Locale.US, "ALERTA id=%d %s %s nivel=%s: %s%s",
                        id, Dominio.nombreEstacion((int) estacion), Dominio.nombreParametro(parametro),
                        Dominio.nombreNivel(nivel), mensaje, estado);
        }
    }

    String describir() {
        String comun = String.format(Locale.US, "%-8s id=%d estacion=%d (%s) %s parametro=%d (%s) cuenca=%d (%s) %s (%d bytes)%s",
                Formato.TIPOS[tipo], id, estacion, Dominio.nombreEstacion((int) estacion), fecha(ts),
                parametro, Dominio.nombreParametro(parametro), cuenca, Dominio.nombreCuenca(cuenca),
                marca == Formato.ELIMINADO ? "[ELIMINADO LOGICAMENTE]" : "[ACTIVO]", longitud,
                marca == Formato.ELIMINADO ? " *" : "");
        switch (tipo) {
            case Formato.TIPO_MEDICION:
                return comun + String.format(Locale.US, "%n           valor=%s %s nivel=%s metodo=\"%s\" observacion=\"%s\"",
                        Dominio.formatearValor(parametro, valor), unidad, Dominio.nombreNivel(nivel), metodo, observacion);
            case Formato.TIPO_ESTACION:
                return comun + String.format(Locale.US, "%n           nombre=\"%s\" distrito=\"%s\" lat=%.6f lon=%.6f altitud=%d msnm%n           %s",
                        nombre, distrito, latitudE6 / 1e6, longitudE6 / 1e6, altitud, descripcion);
            default:
                return comun + String.format(Locale.US, "%n           nivel=%s mensaje=\"%s\" accion=\"%s\"",
                        Dominio.nombreNivel(nivel), mensaje, accion);
        }
    }
}
