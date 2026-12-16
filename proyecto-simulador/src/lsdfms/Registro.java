package lsdfms;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Vista decodificada de un registro (solo para mostrarlo; INDEX y PACK
 * trabajan directamente sobre los bytes para no crear objetos).
 *
 * Carga util por tipo (a partir del byte 30):
 *
 * PROCESO (resumen contable que se escribe cuando el proceso termina)
 *   30 int  memoria en KB      34 byte prioridad (1..3)
 *   35 int  cuota en ms        39 int  tiempo total solicitado (ms)
 *   43 int  CPU consumida (ms) 47 int  cantidad de turnos
 *   51 byte estado final (CANCEL o FINISH)
 *   52 cadena usuario | cadena nombre | cadena comando   (longitud variable)
 *
 * TURNO (una porcion de CPU otorgada al proceso)
 *   30 int numero de turno  34 int duracion (ms)  38 int restante (ms)
 *   42 byte estado posterior al turno
 *
 * EVENTO (transicion de estado del proceso)
 *   30 byte tipo de evento  31 cadena mensaje      (longitud variable)
 */
final class Registro {
    int longitud;
    byte tipo;
    byte marca;
    long id;
    long pid;
    long ts;

    int memoriaKb, cuotaMs, tiempoTotalMs, cpuMs, turnos;
    byte prioridad, estadoFinal;
    String usuario, nombre, comando;

    int numTurno, duracionMs, restanteMs;
    byte estadoPosterior;

    byte tipoEvento;
    String mensaje;

    private static final DateTimeFormatter FECHA =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.ofHours(-5));

    static Registro decodificar(byte[] b, int p) {
        Registro r = new Registro();
        r.longitud = Bytes.getInt(b, p + Formato.OFF_LEN);
        r.tipo = b[p + Formato.OFF_TIPO];
        r.marca = b[p + Formato.OFF_MARCA];
        r.id = Bytes.getLong(b, p + Formato.OFF_ID);
        r.pid = Bytes.getLong(b, p + Formato.OFF_PID);
        r.ts = Bytes.getLong(b, p + Formato.OFF_TS);
        int c = p + Formato.OFF_CARGA;
        switch (r.tipo) {
            case Formato.TIPO_PROCESO:
                r.memoriaKb = Bytes.getInt(b, c);
                r.prioridad = b[c + 4];
                r.cuotaMs = Bytes.getInt(b, c + 5);
                r.tiempoTotalMs = Bytes.getInt(b, c + 9);
                r.cpuMs = Bytes.getInt(b, c + 13);
                r.turnos = Bytes.getInt(b, c + 17);
                r.estadoFinal = b[c + 21];
                int q = c + 22;
                r.usuario = Bytes.getCadena(b, q);
                q += 2 + Bytes.lenCadena(b, q);
                r.nombre = Bytes.getCadena(b, q);
                q += 2 + Bytes.lenCadena(b, q);
                r.comando = Bytes.getCadena(b, q);
                break;
            case Formato.TIPO_TURNO:
                r.numTurno = Bytes.getInt(b, c);
                r.duracionMs = Bytes.getInt(b, c + 4);
                r.restanteMs = Bytes.getInt(b, c + 8);
                r.estadoPosterior = b[c + 12];
                break;
            case Formato.TIPO_EVENTO:
                r.tipoEvento = b[c];
                r.mensaje = Bytes.getCadena(b, c + 1);
                break;
            default:
                throw new IllegalStateException("Tipo de registro desconocido: " + r.tipo);
        }
        return r;
    }

    String describir() {
        String comun = String.format(Locale.US, "%-7s id=%d pid=%d %s (%d bytes)%s",
                Formato.TIPOS[tipo], id, pid, FECHA.format(Instant.ofEpochMilli(ts)), longitud,
                marca == Formato.ELIMINADO ? " [ELIMINADO LOGICAMENTE]" : "");
        switch (tipo) {
            case Formato.TIPO_PROCESO:
                return comun + String.format(Locale.US,
                        "%n           usuario=%s nombre=%s estado=%s prioridad=%d cuota=%dms memoria=%dKB"
                        + "%n           total=%dms cpu=%dms turnos=%d comando=\"%s\"",
                        usuario, nombre, Formato.nombreEstado(estadoFinal), prioridad, cuotaMs, memoriaKb,
                        tiempoTotalMs, cpuMs, turnos, comando);
            case Formato.TIPO_TURNO:
                return comun + String.format(Locale.US, "%n           turno #%d duracion=%dms restante=%dms -> %s",
                        numTurno, duracionMs, restanteMs, Formato.nombreEstado(estadoPosterior));
            default:
                return comun + String.format(Locale.US, "%n           %s: %s", Formato.EVENTOS[tipoEvento], mensaje);
        }
    }
}
