package lsdfms;

/**
 * Formato binario v2 de AquaData LSDFMS (calidad de agua del rio Rimac).
 *
 * ARCHIVO DE DATOS  Fnnn.dat
 *   [cabecera 64 bytes][registro][registro]...[registro]
 *
 * CABECERA (64 bytes)
 *   0  int  magic "AQDF"        4  int  version (2)
 *   8  int  numero de archivo   12 int  generacion (aumenta en cada PACK)
 *   16 long total de registros  24 long registros eliminados logicamente
 *   32 long bytes eliminados    40 long fin de datos (offset)
 *   48 long id minimo           56 long id maximo
 *
 * REGISTRO (longitud variable, delimitado por su primer int32)
 *   0  int   longitud total (incluye estos 4 bytes)
 *   4  byte  tipo  (1 MEDICION, 2 ESTACION, 3 ALERTA)
 *   5  byte  marca (0 activo, 1 eliminado logicamente)
 *   6  long  id      (clave unica, indice primario)
 *   14 long  estacion
 *   22 long  timestamp (ms epoch)
 *   30 int   parametro
 *   34 int   cuenca
 *   38 ...   carga util segun tipo (ver Registro)
 *
 * INDICE  indice_<campo>_pNN.idx
 *   Cada particion: [cabecera 32 bytes][entrada 16 bytes]... ordenadas por (clave, ubicacion)
 *   cabecera: 0 int magic "LSIX", 4 int version, 8 int campo,
 *             12 int total de particiones, 16 long entradas, 24 long generacion
 *   entrada = long clave + long ubicacion
 *   ubicacion = (numero de archivo << 48) | offset dentro del archivo
 */
final class Formato {
    private Formato() {}

    static final int MAGIC_DATOS  = 0x41514446; // "AQDF"
    static final int MAGIC_INDICE = 0x4C534958; // "LSIX"
    static final int MAGIC_META   = 0x4C534D44; // "LSMD"
    static final int VERSION = 2;

    static final int TAM_CABECERA = 64;
    static final int TAM_BLOQUE = 1 << 20;      // buffer de E/S: 1 MB
    static final int MAX_REGISTRO = 1 << 16;    // tope de seguridad por registro

    // Desplazamientos de la parte comun de todo registro
    static final int OFF_LEN = 0;
    static final int OFF_TIPO = 4;
    static final int OFF_MARCA = 5;
    static final int OFF_ID = 6;
    static final int OFF_ESTACION = 14;
    static final int OFF_TS = 22;
    static final int OFF_PARAMETRO = 30;
    static final int OFF_CUENCA = 34;
    static final int OFF_CARGA = 38;

    // Carga util MEDICION
    static final int OFF_M_VALOR = 38;   // double (8 bytes)
    static final int OFF_M_NIVEL = 46;   // byte
    static final int OFF_M_UNIDAD = 47;  // cadena variable

    // Carga util ESTACION
    static final int OFF_E_ALTITUD = 38; // int32
    static final int OFF_E_LAT = 42;     // int32 (lat * 1e6)
    static final int OFF_E_LON = 46;     // int32 (lon * 1e6)
    static final int OFF_E_NOMBRE = 50;  // cadena variable

    // Carga util ALERTA
    static final int OFF_A_NIVEL = 38;   // byte
    static final int OFF_A_MENSAJE = 39; // cadena variable

    static final byte TIPO_MEDICION = 1;
    static final byte TIPO_ESTACION = 2;
    static final byte TIPO_ALERTA = 3;
    static final String[] TIPOS = {"?", "MEDICION", "ESTACION", "ALERTA"};

    static final byte ACTIVO = 0;
    static final byte ELIMINADO = 1;

    // Indices (orden estable: el codigo del campo identifica la particion y el archivo)
    static final int TAM_CAB_INDICE = 32;
    static final int TAM_ENTRADA = 16;
    static final int CAMPO_ID = 0;
    static final int CAMPO_ESTACION = 1;
    static final int CAMPO_PARAMETRO = 2;
    static final int CAMPO_FECHA = 3;
    static final int CAMPO_CUENCA = 4;
    static final String[] CAMPOS = {"id", "estacion", "parametro", "fecha", "cuenca"};
    static final String[] TIPOS_INDICE = {
        "primaria unica", "secundaria repetida", "secundaria repetida", "secundaria ordenada", "secundaria repetida"
    };
    static final String[] PROPOSITOS_INDICE = {
        "Ficha de un registro por id (acceso directo O(log n))",
        "Historial de una estacion de muestreo",
        "Mediciones y alertas de un parametro; catalogo (clave 0) para estaciones",
        "Rango temporal de mediciones y alertas (indice ordenado)",
        "Ambito territorial: cuenca alta, media o baja"
    };

    static int codigoCampo(String nombre) {
        String n = nombre == null ? "" : nombre.trim().toLowerCase();
        for (int i = 0; i < CAMPOS.length; i++) {
            if (CAMPOS[i].equals(n)) return i;
        }
        throw new IllegalArgumentException("Campo de indice desconocido: " + nombre + " (use id, estacion, parametro, fecha o cuenca)");
    }

    static long ubicacion(int numArchivo, long offset) {
        return ((long) numArchivo << 48) | offset;
    }

    static int archivoDe(long ubicacion) {
        return (int) (ubicacion >>> 48);
    }

    static long offsetDe(long ubicacion) {
        return ubicacion & 0xFFFFFFFFFFFFL;
    }

    /** Extrae las 5 claves indexables de un registro en buf[pos..). */
    static void claves(byte[] b, int p, long[] out) {
        out[0] = Bytes.getLong(b, p + OFF_ID);
        out[1] = Bytes.getLong(b, p + OFF_ESTACION);
        out[2] = Bytes.getInt(b, p + OFF_PARAMETRO) & 0xFFFFFFFFL;
        out[3] = Bytes.getLong(b, p + OFF_TS);
        out[4] = Bytes.getInt(b, p + OFF_CUENCA) & 0xFFFFFFFFL;
    }

    static long clave(byte[] b, int p, int campo) {
        switch (campo) {
            case CAMPO_ID: return Bytes.getLong(b, p + OFF_ID);
            case CAMPO_ESTACION: return Bytes.getLong(b, p + OFF_ESTACION);
            case CAMPO_PARAMETRO: return Bytes.getInt(b, p + OFF_PARAMETRO) & 0xFFFFFFFFL;
            case CAMPO_FECHA: return Bytes.getLong(b, p + OFF_TS);
            case CAMPO_CUENCA: return Bytes.getInt(b, p + OFF_CUENCA) & 0xFFFFFFFFL;
            default: throw new IllegalArgumentException("Campo invalido: " + campo);
        }
    }

    /** Valida la parte comun de un registro y devuelve su tipo. */
    static byte validarComun(byte[] b, int p, int len) throws java.io.IOException {
        if (len < OFF_CARGA || len > MAX_REGISTRO) {
            throw new java.io.IOException("Longitud de registro invalida: " + len);
        }
        byte tipo = b[p + OFF_TIPO];
        if (tipo < TIPO_MEDICION || tipo > TIPO_ALERTA) {
            throw new java.io.IOException("Tipo de registro desconocido: " + tipo);
        }
        byte marca = b[p + OFF_MARCA];
        if (marca != ACTIVO && marca != ELIMINADO) {
            throw new java.io.IOException("Marca de registro invalida: " + marca);
        }
        return tipo;
    }
}
