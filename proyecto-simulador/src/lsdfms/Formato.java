package lsdfms;

/**
 * Constantes del formato binario v2 de AquaData LSDFMS.
 *
 * ARCHIVO DE DATOS  Fnnn.dat
 *   [cabecera 80 bytes][ranura 0][ranura 1]...[ranura n-1]
 *   Cada ranura mide W bytes (W = longitud del registro mas grande que admite
 *   el esquema). El registro real ocupa los primeros 'longitud' bytes y el
 *   resto es relleno: ese desperdicio es el precio del acceso directo por
 *   posicion, offset = cabecera + i * W (como Create_RAF / Demo_RAF2).
 *
 * CABECERA (80 bytes)
 *   0  int  magic "AQDF"           4  int  version
 *   8  int  numero de archivo      12 int  generacion (aumenta en cada PACK)
 *   16 int  ancho de ranura W      20 int  reservado
 *   24 long ranuras ocupadas       32 long registros eliminados logicamente
 *   40 long bytes utiles (suma de longitudes reales)
 *   48 long bytes utiles de registros eliminados
 *   56 long fin de datos (offset)  64 long id minimo   72 long id maximo
 *
 * REGISTRO (longitud variable, dentro de su ranura)
 *   0  int  longitud real (incluye estos 4 bytes)
 *   4  byte tipo  (1 MEDICION, 2 ESTACION, 3 ALERTA)
 *   5  byte marca (0 activo, 1 eliminado logicamente)
 *   6  long id         14 long estacion     22 long timestamp (ms, UTC)
 *   30 int  parametro  34 int  cuenca
 *   38 ...  carga util segun el tipo (ver clase Registro)
 *
 * INDICE  indice.idx  (un solo archivo con una columna por campo)
 *   [cabecera 32 bytes][columna id][columna estacion]...[columna cuenca]
 *   cabecera: 0 int magic "LSIX", 4 int version, 8 int campos,
 *             12 int ancho de ranura, 16 long entradas por columna,
 *             24 long generacion de los datos
 *   Cada columna tiene N entradas (N = registros activos) de 16 bytes:
 *   long clave + long ubicacion, ordenadas por (clave, ubicacion).
 *   ubicacion = (numero de archivo << 48) | offset de la ranura.
 *   Es la matriz P[i][k] de DataIndex: la columna k es el orden por el campo k.
 */
final class Formato {
    private Formato() {}

    static final int MAGIC_DATOS  = 0x41514446; // "AQDF"
    static final int MAGIC_INDICE = 0x4C534958; // "LSIX"
    static final int MAGIC_META   = 0x4C534D44; // "LSMD"
    static final int VERSION = 2;

    static final int TAM_CABECERA = 80;
    static final int TAM_BLOQUE = 1 << 20;      // buffer de E/S: 1 MB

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

    // MEDICION: valor (float64), nivel (byte), unidad, metodo, observacion
    static final int OFF_M_VALOR = 38;
    static final int OFF_M_NIVEL = 46;
    static final int OFF_M_UNIDAD = 47;
    // ESTACION: altitud, latitud e6, longitud e6 (int32), nombre, distrito, descripcion
    static final int OFF_E_ALTITUD = 38;
    static final int OFF_E_LATITUD = 42;
    static final int OFF_E_LONGITUD = 46;
    static final int OFF_E_NOMBRE = 50;
    // ALERTA: nivel (byte), mensaje, accion
    static final int OFF_A_NIVEL = 38;
    static final int OFF_A_MENSAJE = 39;

    /** Topes en bytes UTF-8 de cada campo de longitud variable. */
    static final int MAX_UNIDAD = 12, MAX_METODO = 40, MAX_OBSERVACION = 120;
    static final int MAX_NOMBRE = 40, MAX_DISTRITO = 32, MAX_DESCRIPCION = 120;
    static final int MAX_MENSAJE = 120, MAX_ACCION = 80;

    static final int MAX_MEDICION = OFF_M_UNIDAD + 2 + MAX_UNIDAD + 2 + MAX_METODO + 2 + MAX_OBSERVACION;
    static final int MAX_ESTACION = OFF_E_NOMBRE + 2 + MAX_NOMBRE + 2 + MAX_DISTRITO + 2 + MAX_DESCRIPCION;
    static final int MAX_ALERTA = OFF_A_MENSAJE + 2 + MAX_MENSAJE + 2 + MAX_ACCION;

    /** Ancho de ranura: el maximo de los registros que admite el esquema. */
    static final int ANCHO_RANURA = Math.max(MAX_MEDICION, Math.max(MAX_ESTACION, MAX_ALERTA));

    static final byte TIPO_MEDICION = 1;
    static final byte TIPO_ESTACION = 2;
    static final byte TIPO_ALERTA = 3;
    static final String[] TIPOS = {"?", "MEDICION", "ESTACION", "ALERTA"};

    static final byte ACTIVO = 0;
    static final byte ELIMINADO = 1;

    // Indice
    static final int TAM_CAB_INDICE = 32;
    static final int TAM_ENTRADA = 16;
    static final int CAMPO_ID = 0;
    static final int CAMPO_ESTACION = 1;
    static final int CAMPO_PARAMETRO = 2;
    static final int CAMPO_FECHA = 3;
    static final int CAMPO_CUENCA = 4;
    static final String[] CAMPOS = {"id", "estacion", "parametro", "fecha", "cuenca"};

    static long ubicacion(int numArchivo, long offset) {
        return ((long) numArchivo << 48) | offset;
    }

    static int archivoDe(long ubicacion) {
        return (int) (ubicacion >>> 48);
    }

    static long offsetDe(long ubicacion) {
        return ubicacion & 0xFFFFFFFFFFFFL;
    }

    static int campo(String nombre) {
        for (int i = 0; i < CAMPOS.length; i++) {
            if (CAMPOS[i].equalsIgnoreCase(nombre)) return i;
        }
        throw new IllegalArgumentException("Campo de indice desconocido: " + nombre
                + " (use id, estacion, parametro, fecha o cuenca)");
    }

    /** Clave del campo indexado 'campo' del registro que empieza en b[p]. */
    static long clave(byte[] b, int p, int campo) {
        switch (campo) {
            case CAMPO_ID: return Bytes.getLong(b, p + OFF_ID);
            case CAMPO_ESTACION: return Bytes.getLong(b, p + OFF_ESTACION);
            case CAMPO_PARAMETRO: return Bytes.getInt(b, p + OFF_PARAMETRO);
            case CAMPO_FECHA: return Bytes.getLong(b, p + OFF_TS);
            case CAMPO_CUENCA: return Bytes.getInt(b, p + OFF_CUENCA);
            default: throw new IllegalArgumentException("Campo " + campo);
        }
    }

    /**
     * Valida la parte comun de un registro. Devuelve null si es valido o el
     * motivo del rechazo (se usa para detectar referencias que no apuntan al
     * inicio de un registro y archivos corruptos).
     */
    static String validar(byte[] b, int p, int ancho) {
        int len = Bytes.getInt(b, p + OFF_LEN);
        if (len < OFF_CARGA || len > ancho) return "longitud " + len + " fuera de [" + OFF_CARGA + ", " + ancho + "]";
        byte tipo = b[p + OFF_TIPO];
        if (tipo < TIPO_MEDICION || tipo > TIPO_ALERTA) return "tipo " + tipo + " desconocido";
        byte marca = b[p + OFF_MARCA];
        if (marca != ACTIVO && marca != ELIMINADO) return "marca " + marca + " invalida";
        int cuenca = Bytes.getInt(b, p + OFF_CUENCA);
        if (cuenca < 1 || cuenca > 3) return "cuenca " + cuenca + " invalida";
        int parametro = Bytes.getInt(b, p + OFF_PARAMETRO);
        if (tipo == TIPO_ESTACION ? parametro != 0 : parametro < 1 || parametro > Dominio.PARAMETROS.length - 1) {
            return "parametro " + parametro + " invalido para " + TIPOS[tipo];
        }
        long estacion = Bytes.getLong(b, p + OFF_ESTACION);
        if (Dominio.estacion(estacion) == null) return "estacion " + estacion + " desconocida";
        // Las cadenas de longitud variable deben caber dentro de la longitud declarada del registro: una longitud
        // corrupta haria leer relleno como texto o salirse del registro al decodificarlo.
        int q = tipo == TIPO_MEDICION ? OFF_M_UNIDAD : tipo == TIPO_ESTACION ? OFF_E_NOMBRE : OFF_A_MENSAJE;
        int cadenas = tipo == TIPO_ALERTA ? 2 : 3;
        for (int i = 0; i < cadenas; i++) {
            if (q + 2 > len) return "cadena " + (i + 1) + " fuera del registro";
            q += 2 + Bytes.lenCadena(b, p + q);
            if (q > len) return "cadena " + (i + 1) + " excede la longitud del registro (" + len + ")";
        }
        return null;
    }
}
