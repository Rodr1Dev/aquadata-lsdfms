package lsdfms;

/**
 * Catalogos del caso de aplicacion: monitoreo de calidad del agua del rio
 * Rimac. Las estaciones son puntos referenciales a lo largo del valle y los
 * umbrales son operativos (inspirados en los ECA para agua, D.S. 004-2017-MINAM,
 * categorias 3 y 4, simplificados); no sustituyen la norma oficial.
 */
final class Dominio {
    private Dominio() {}

    static final String[] CUENCAS = {"?", "Cuenca Alta", "Cuenca Media", "Cuenca Baja"};
    static final String[] DESCRIPCION_CUENCAS = {"",
        "Cabecera andina (Chicla a Matucana): aporte de relaves y minería",
        "Valle medio (Surco a Chaclacayo): agricultura y centros poblados",
        "Lima Metropolitana (Huachipa a la desembocadura): captación SEDAPAL y descargas urbanas"};

    static final String[] NIVELES = {"ÓPTIMO", "VIGILANCIA", "ALERTA", "EMERGENCIA"};

    static final class Estacion {
        final int codigo, cuenca, altitud;
        final double latitud, longitud;
        final String nombre, distrito, descripcion;

        Estacion(int codigo, String nombre, String distrito, int cuenca, int altitud, double latitud,
                double longitud, String descripcion) {
            this.codigo = codigo;
            this.nombre = nombre;
            this.distrito = distrito;
            this.cuenca = cuenca;
            this.altitud = altitud;
            this.latitud = latitud;
            this.longitud = longitud;
            this.descripcion = descripcion;
        }
    }

    /** Ordenadas aguas abajo: el indice en el arreglo es la posicion en el cauce. */
    static final Estacion[] ESTACIONES = {
        new Estacion(101, "RJ-01 Chicla", "Chicla", 1, 3750, -11.7036, -76.2700,
                "Cabecera del Rímac, aguas abajo de la confluencia con el río Blanco"),
        new Estacion(102, "RJ-02 San Mateo", "San Mateo", 1, 3150, -11.7594, -76.3000,
                "Zona minera de San Mateo de Huanchor"),
        new Estacion(103, "RJ-03 Tamboraque", "San Mateo", 1, 3000, -11.8000, -76.3700,
                "Aguas abajo de depósitos de relaves"),
        new Estacion(104, "RJ-04 Matucana", "Matucana", 1, 2390, -11.8450, -76.3850,
                "Capital de Huarochirí, vertimientos domésticos"),
        new Estacion(105, "RJ-05 Surco", "San Jerónimo de Surco", 2, 2000, -11.8850, -76.4400,
                "Valle medio, uso agrícola"),
        new Estacion(106, "RJ-06 Ricardo Palma", "Ricardo Palma", 2, 930, -11.9200, -76.6600,
                "Ingreso al valle de Chosica"),
        new Estacion(107, "RJ-07 Chosica", "Lurigancho-Chosica", 2, 860, -11.9370, -76.6970,
                "Zona urbana de Chosica, riesgo de huaicos en temporada de lluvias"),
        new Estacion(108, "RJ-08 Chaclacayo", "Chaclacayo", 2, 650, -11.9750, -76.7700,
                "Centros poblados ribereños"),
        new Estacion(109, "RJ-09 Huachipa", "Lurigancho", 3, 390, -12.0170, -76.9050,
                "Parque industrial y ladrilleras"),
        new Estacion(110, "RJ-10 La Atarjea", "El Agustino", 3, 230, -12.0330, -77.0060,
                "Bocatoma de la planta de tratamiento de SEDAPAL"),
        new Estacion(111, "RJ-11 Puente del Ejército", "Rímac", 3, 150, -12.0350, -77.0400,
                "Cercado de Lima, descargas urbanas"),
        new Estacion(112, "RJ-12 Desembocadura", "Callao", 3, 5, -12.0400, -77.1300,
                "Desembocadura en el océano Pacífico"),
    };

    static final class Parametro {
        final int codigo;
        final String nombre, unidad, metodo, descripcion, umbral;
        /** Limites de nivel: valor <= lim[0] OPTIMO, <= lim[1] VIGILANCIA, <= lim[2] ALERTA, si no EMERGENCIA. */
        final double[] lim;
        final boolean inverso; // oxigeno: mas es mejor

        Parametro(int codigo, String nombre, String unidad, String metodo, String descripcion, String umbral,
                boolean inverso, double... lim) {
            this.codigo = codigo;
            this.nombre = nombre;
            this.unidad = unidad;
            this.metodo = metodo;
            this.descripcion = descripcion;
            this.umbral = umbral;
            this.inverso = inverso;
            this.lim = lim;
        }
    }

    static final String SONDA = "Sonda multiparamétrica en línea";
    static final String LAB = "Laboratorio, muestra puntual";

    static final Parametro[] PARAMETROS = {
        new Parametro(0, "Ficha de estación", "-", "-", "Registro de ficha de estación", "-", false),
        new Parametro(1, "pH", "pH", SONDA, "Acidez o alcalinidad del agua",
                "6.5–8.5 / 6.0–9.0 / 5.5–9.5 / fuera", false),
        new Parametro(2, "Turbidez", "NTU", SONDA, "Sólidos en suspension; sube con lluvias y huaicos",
                "≤25 / ≤50 / ≤100 / >100", false, 25, 50, 100),
        new Parametro(3, "Oxígeno disuelto", "mg/L", SONDA, "Disponible para la vida acuática",
                "≥6 / ≥5 / ≥4 / <4", true, 6, 5, 4),
        new Parametro(4, "Conductividad eléctrica", "uS/cm", SONDA, "Sales disueltas",
                "≤500 / ≤1000 / ≤1500 / >1500", false, 500, 1000, 1500),
        new Parametro(5, "Temperatura", "°C", SONDA, "Temperatura del agua",
                "≤20 / ≤23 / ≤25 / >25", false, 20, 23, 25),
        new Parametro(6, "DBO5", "mg/L", LAB, "Demanda bioquímica de oxígeno (materia orgánica)",
                "≤3 / ≤6 / ≤10 / >10", false, 3, 6, 10),
        new Parametro(7, "Plomo (Pb)", "mg/L", LAB, "Metal pesado de origen minero",
                "≤0.001 / ≤0.0025 / ≤0.005 / >0.005", false, 0.001, 0.0025, 0.005),
        new Parametro(8, "Cadmio (Cd)", "mg/L", LAB, "Metal pesado de origen minero",
                "≤0.0005 / ≤0.001 / ≤0.0025 / >0.0025", false, 0.0005, 0.001, 0.0025),
        new Parametro(9, "Arsénico (As)", "mg/L", LAB, "Metaloide tóxico (relaves)",
                "≤0.005 / ≤0.01 / ≤0.02 / >0.02", false, 0.005, 0.01, 0.02),
        new Parametro(10, "Coliformes termotolerantes", "NMP/100mL", LAB, "Contaminación fecal",
                "≤1000 / ≤2000 / ≤4000 / >4000", false, 1000, 2000, 4000),
        new Parametro(11, "Nitratos", "mg/L", LAB, "Fertilizantes y aguas servidas",
                "≤10 / ≤20 / ≤40 / >40", false, 10, 20, 40),
    };

    static final String PROCEDENCIA = "Fuente híbrida: catálogo curado de 12 puntos referenciales del valle"
            + " del Rímac y 11 parámetros con umbrales operativos (inspirados en los ECA para agua,"
            + " D.S. 004-2017-MINAM, simplificados) + mediciones sintéticas calibradas por semilla"
            + " (gradiente aguas abajo, estacionalidad de lluvias y episodios de contaminación)."
            + " No son datos oficiales de ANA, OEFA ni SEDAPAL.";

    static final java.time.ZoneOffset LIMA = java.time.ZoneOffset.ofHours(-5);

    /**
     * Fecha de consulta: epoch en ms, "YYYY-MM-DD" o "YYYY-MM-DDTHH:mm[:ss]"
     * en hora de Lima. Con finDelDia, una fecha sin hora se toma hasta las 23:59:59.999.
     */
    static long parseFecha(String texto, boolean finDelDia) {
        String t = texto.trim();
        if (t.matches("-?\\d{9,}")) return Long.parseLong(t);
        try {
            if (t.length() == 10) {
                java.time.LocalDate d = java.time.LocalDate.parse(t);
                long ini = d.atStartOfDay().toInstant(LIMA).toEpochMilli();
                return finDelDia ? ini + 86_400_000L - 1 : ini;
            }
            if (t.length() == 16) t += ":00";
            return java.time.LocalDateTime.parse(t).toInstant(LIMA).toEpochMilli();
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException("Fecha inválida '" + texto + "' (use YYYY-MM-DD, YYYY-MM-DDTHH:mm o epoch ms)");
        }
    }

    static int nivel(int parametro, double valor) {
        if (parametro == 1) {
            if (valor >= 6.5 && valor <= 8.5) return 0;
            if (valor >= 6.0 && valor <= 9.0) return 1;
            if (valor >= 5.5 && valor <= 9.5) return 2;
            return 3;
        }
        Parametro p = PARAMETROS[parametro];
        for (int i = 0; i < 3; i++) {
            if (p.inverso ? valor >= p.lim[i] : valor <= p.lim[i]) return i;
        }
        return 3;
    }

    static Estacion estacion(long codigo) {
        int i = (int) codigo - 101;
        return i >= 0 && i < ESTACIONES.length ? ESTACIONES[i] : null;
    }

    static String nombreEstacion(long codigo) {
        Estacion e = estacion(codigo);
        return e == null ? "?" : e.nombre;
    }

    static String nombreParametro(int codigo) {
        return codigo >= 0 && codigo < PARAMETROS.length ? PARAMETROS[codigo].nombre : "?";
    }

    static String nombreCuenca(int codigo) {
        return codigo >= 1 && codigo <= 3 ? CUENCAS[codigo] : "?";
    }

    static String nombreNivel(int codigo) {
        return codigo >= 0 && codigo < NIVELES.length ? NIVELES[codigo] : "?";
    }
}
