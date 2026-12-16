package lsdfms;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/** Utilidades de fecha/hora del proyecto (zona de referencia America/Lima, UTC-5). */
final class Fechas {
    private Fechas() {}

    static final ZoneOffset LIMA = ZoneOffset.ofHours(-5);
    static final DateTimeFormatter FECHA_HORA = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(LIMA);
    static final DateTimeFormatter FECHA_HORA_MS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(LIMA);
    private static final DateTimeFormatter LOCAL_DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter LOCAL_DT_MIN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    static String formatear(long ms) {
        return FECHA_HORA.format(Instant.ofEpochMilli(ms));
    }

    static String isoAhora() {
        return OffsetDateTime.now(LIMA).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    static String iso(long ms) {
        return OffsetDateTime.ofInstant(Instant.ofEpochMilli(ms), LIMA).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    /** Acepta epoch ms, YYYY-MM-DD, YYYY-MM-DD HH:mm[:ss] o ISO-8601 con offset. */
    static long parseInstante(String texto) {
        if (texto == null) throw new IllegalArgumentException("Fecha vacia");
        String t = texto.trim();
        if (t.isEmpty()) throw new IllegalArgumentException("Fecha vacia");
        if (t.matches("-?\\d{10,16}")) return Long.parseLong(t);
        try {
            if (t.matches("\\d{4}-\\d{2}-\\d{2}")) {
                LocalDate d = LocalDate.parse(t);
                return LocalDateTime.of(d, LocalTime.MIDNIGHT).toInstant(LIMA).toEpochMilli();
            }
            if (t.matches("\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}")) {
                return LocalDateTime.parse(t.replace('T', ' '), LOCAL_DT_MIN).toInstant(LIMA).toEpochMilli();
            }
            if (t.matches("\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}:\\d{2}")) {
                return LocalDateTime.parse(t.replace('T', ' '), LOCAL_DT).toInstant(LIMA).toEpochMilli();
            }
            return OffsetDateTime.parse(t).toInstant().toEpochMilli();
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Fecha invalida: " + texto + " (use YYYY-MM-DD, ISO-8601 o milisegundos)");
        }
    }

    /** Para un limite superior: si es solo fecha YYYY-MM-DD incluye todo ese dia (23:59:59.999). */
    static long parseFin(String texto) {
        if (texto != null && texto.trim().matches("\\d{4}-\\d{2}-\\d{2}")) {
            LocalDate d = LocalDate.parse(texto.trim());
            return LocalDateTime.of(d, LocalTime.of(23, 59, 59, 999_000_000)).toInstant(LIMA).toEpochMilli();
        }
        return parseInstante(texto);
    }
}
