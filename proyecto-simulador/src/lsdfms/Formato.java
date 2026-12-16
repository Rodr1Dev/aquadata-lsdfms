package lsdfms;

/**
 * Constantes del formato binario del LSDFMS.
 *
 * ARCHIVO DE DATOS  Fnnn.dat
 *   [cabecera 64 bytes][registro][registro]...[registro]
 *
 * CABECERA (64 bytes)
 *   0  int  magic "LSDF"        4  int  version
 *   8  int  numero de archivo   12 int  generacion (aumenta en cada PACK)
 *   16 long total de registros  24 long registros eliminados logicamente
 *   32 long bytes eliminados    40 long fin de datos (offset)
 *   48 long id minimo           56 long id maximo
 *
 * REGISTRO (longitud variable)
 *   0  int  longitud total del registro (incluye estos 4 bytes)
 *   4  byte tipo  (1 PROCESO, 2 TURNO, 3 EVENTO)
 *   5  byte marca (0 activo, 1 eliminado logicamente)
 *   6  long id    (clave unica del registro)
 *   14 long pid   (proceso al que pertenece el registro)
 *   22 long marca de tiempo (ms)
 *   30 ...  carga util segun el tipo (ver clase Registro)
 *
 * INDICE  indice_<campo>_pNN.idx  (particionado por rangos de clave)
 *   Cada particion: [cabecera 32 bytes][entrada 16 bytes]... ordenadas por clave
 *   cabecera: 0 int magic "LSIX", 4 int version, 8 int campo,
 *             12 int total de particiones, 16 long entradas, 24 long generacion
 *   entrada = long clave + long ubicacion
 *   ubicacion = (numero de archivo << 48) | offset dentro del archivo
 *   Todas las claves de la particion p son menores que las de la p+1.
 */
final class Formato {
    private Formato() {}

    static final int MAGIC_DATOS  = 0x4C534446; // "LSDF"
    static final int MAGIC_INDICE = 0x4C534958; // "LSIX"
    static final int MAGIC_META   = 0x4C534D44; // "LSMD"
    static final int VERSION = 1;

    static final int TAM_CABECERA = 64;
    static final int TAM_BLOQUE = 1 << 20;      // buffer de E/S: 1 MB
    static final int MAX_REGISTRO = 1 << 16;    // tope de seguridad por registro

    // Desplazamientos de la parte comun de todo registro
    static final int OFF_LEN = 0;
    static final int OFF_TIPO = 4;
    static final int OFF_MARCA = 5;
    static final int OFF_ID = 6;
    static final int OFF_PID = 14;
    static final int OFF_TS = 22;
    static final int OFF_CARGA = 30;

    // Desplazamientos dentro del registro PROCESO
    static final int OFF_P_ESTADO = 51;
    static final int OFF_P_USUARIO = 52;

    static final byte TIPO_PROCESO = 1;
    static final byte TIPO_TURNO = 2;
    static final byte TIPO_EVENTO = 3;
    static final String[] TIPOS = {"?", "PROCESO", "TURNO", "EVENTO"};

    static final byte ACTIVO = 0;
    static final byte ELIMINADO = 1;

    // Estados de proceso (los mismos del Simulador de Time Sharing)
    static final byte READY = 0, WAIT = 1, RUN = 2, CANCEL = 3, FINISH = 4;
    static final String[] ESTADOS = {"READY", "WAIT", "RUN", "CANCEL", "FINISH"};

    // Tipos de evento
    static final byte EV_ADMITIDO = 1, EV_WAIT = 2, EV_REACTIVADO = 3, EV_CANCEL = 4, EV_FINISH = 5;
    static final String[] EVENTOS = {"?", "ADMITIDO", "WAIT", "REACTIVADO", "CANCEL", "FINISH"};

    // Indices
    static final int TAM_CAB_INDICE = 32;
    static final int TAM_ENTRADA = 16;
    static final int CAMPO_ID = 0;
    static final int CAMPO_PID = 1;
    static final String[] CAMPOS = {"id", "pid"};

    static long ubicacion(int numArchivo, long offset) {
        return ((long) numArchivo << 48) | offset;
    }

    static int archivoDe(long ubicacion) {
        return (int) (ubicacion >>> 48);
    }

    static long offsetDe(long ubicacion) {
        return ubicacion & 0xFFFFFFFFFFFFL;
    }

    static String nombreEstado(int e) {
        return e >= 0 && e < ESTADOS.length ? ESTADOS[e] : "?";
    }

    static byte codigoEstado(String nombre) {
        for (int i = 0; i < ESTADOS.length; i++) {
            if (ESTADOS[i].equalsIgnoreCase(nombre)) return (byte) i;
        }
        throw new IllegalArgumentException("Estado desconocido: " + nombre);
    }
}
