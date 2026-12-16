package lsdfms;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Catalogos y reglas de dominio de AquaData: parametros de calidad de agua,
 * cuencas, niveles de alerta y estaciones referenciales del valle del Rimac.
 * Los umbrales son operativos y referenciales del proyecto (ver docs/MODELO_DATOS.md);
 * no sustituyen la norma oficial.
 */
final class Dominio {
    private Dominio() {}

    // ------------------------------------------------------------------ niveles
    static final byte NIVEL_OPTIMO = 0;
    static final byte NIVEL_VIGILANCIA = 1;
    static final byte NIVEL_ALERTA = 2;
    static final byte NIVEL_EMERGENCIA = 3;
    static final String[] NIVELES = {"OPTIMO", "VIGILANCIA", "ALERTA", "EMERGENCIA"};
    static final String[] NIVELES_DISPLAY = {"ÓPTIMO", "VIGILANCIA", "ALERTA", "EMERGENCIA"};

    static String nombreNivel(int nivel) {
        return nivel >= 0 && nivel < NIVELES.length ? NIVELES[nivel] : "?";
    }

    static String nombreNivelDisplay(int nivel) {
        return nivel >= 0 && nivel < NIVELES.length ? NIVELES_DISPLAY[nivel] : "?";
    }

    // ------------------------------------------------------------------ cuencas
    static final int CUENCA_ALTA = 1;
    static final int CUENCA_MEDIA = 2;
    static final int CUENCA_BAJA = 3;
    static final String[] CUENCAS = {"?", "Cuenca Alta", "Cuenca Media", "Cuenca Baja"};
    static final String[] CUENCAS_DESC = {
        "?",
        "Tramo alto del valle del Rimac: cabeceras andinas y quebradas de Huarochiri.",
        "Tramo medio: confluencia del Santa Eulalia y zona de Chosica-Huachipa.",
        "Tramo bajo: zona urbana de Lima y desembocadura en el Callao."
    };

    static String nombreCuenca(int cuenca) {
        return cuenca >= 1 && cuenca < CUENCAS.length ? CUENCAS[cuenca] : "?";
    }

    // ------------------------------------------------------------------ parametros
    static final class Parametro {
        final int codigo;
        final String nombre;
        final String unidad;
        final String descripcion;
        final String umbral;

        Parametro(int codigo, String nombre, String unidad, String descripcion, String umbral) {
            this.codigo = codigo;
            this.nombre = nombre;
            this.unidad = unidad;
            this.descripcion = descripcion;
            this.umbral = umbral;
        }
    }

    static final Parametro[] PARAMETROS = {
        new Parametro(0, "Catalogo", "-", "Registro ESTACION del catalogo de puntos de muestreo", "-"),
        new Parametro(1, "pH", "pH", "Potencial de hidrogeno del agua superficial", "6.5 - 8.5"),
        new Parametro(2, "Turbidez", "NTU", "Solidos suspendidos que afectan la claridad del agua", "<= 25 NTU"),
        new Parametro(3, "Oxigeno disuelto", "mg/L", "Oxigeno disponible para la vida acuatica", ">= 6 mg/L"),
        new Parametro(4, "Conductividad electrica", "uS/cm", "Sales disueltas e iones en el agua", "<= 500 uS/cm"),
        new Parametro(5, "Temperatura", "C", "Temperatura del agua en el punto de muestreo", "<= 20 C"),
        new Parametro(6, "DBO5", "mg/L", "Demanda bioquimica de oxigeno a 5 dias", "<= 3 mg/L"),
        new Parametro(7, "Plomo (Pb)", "mg/L", "Metal pesado toxico de origen urbano e industrial", "<= 0.001 mg/L"),
        new Parametro(8, "Cadmio (Cd)", "mg/L", "Metal pesado asociado a descargas industriales", "<= 0.0005 mg/L"),
        new Parametro(9, "Arsenico (As)", "mg/L", "Metaloide de origen geogenico y minero", "<= 0.005 mg/L"),
        new Parametro(10, "Coliformes termotolerantes", "NMP/100 mL", "Indicador microbiologico de contaminacion fecal", "<= 1000 NMP/100 mL"),
        new Parametro(11, "Nitratos", "mg/L", "Nutriente asociado a fertilizantes y aguas residuales", "<= 10 mg/L"),
    };

    static final String[] UNIDADES = {
        "-", "pH", "NTU", "mg/L", "uS/cm", "C", "mg/L", "mg/L", "mg/L", "mg/L", "NMP/100 mL", "mg/L"
    };

    static Parametro parametro(int codigo) {
        if (codigo < 0 || codigo >= PARAMETROS.length) return null;
        return PARAMETROS[codigo];
    }

    static String nombreParametro(int codigo) {
        Parametro p = parametro(codigo);
        return p == null ? "?" : p.nombre;
    }

    static String unidadParametro(int codigo) {
        Parametro p = parametro(codigo);
        return p == null ? "-" : p.unidad;
    }

    /** Nivel operativo (0..3) de un valor medido para un parametro (1..11). */
    static byte nivel(int parametro, double valor) {
        switch (parametro) {
            case 1: // pH
                if (valor >= 6.5 && valor <= 8.5) return NIVEL_OPTIMO;
                if (valor >= 6.0 && valor <= 9.0) return NIVEL_VIGILANCIA;
                if (valor >= 5.5 && valor <= 9.5) return NIVEL_ALERTA;
                return NIVEL_EMERGENCIA;
            case 2: // turbidez NTU
                if (valor <= 25) return NIVEL_OPTIMO;
                if (valor <= 50) return NIVEL_VIGILANCIA;
                if (valor <= 100) return NIVEL_ALERTA;
                return NIVEL_EMERGENCIA;
            case 3: // oxigeno disuelto mg/L
                if (valor >= 6) return NIVEL_OPTIMO;
                if (valor >= 5) return NIVEL_VIGILANCIA;
                if (valor >= 4) return NIVEL_ALERTA;
                return NIVEL_EMERGENCIA;
            case 4: // conductividad uS/cm
                if (valor <= 500) return NIVEL_OPTIMO;
                if (valor <= 1000) return NIVEL_VIGILANCIA;
                if (valor <= 1500) return NIVEL_ALERTA;
                return NIVEL_EMERGENCIA;
            case 5: // temperatura C
                if (valor <= 20) return NIVEL_OPTIMO;
                if (valor <= 23) return NIVEL_VIGILANCIA;
                if (valor <= 25) return NIVEL_ALERTA;
                return NIVEL_EMERGENCIA;
            case 6: // DBO5 mg/L
                if (valor <= 3) return NIVEL_OPTIMO;
                if (valor <= 6) return NIVEL_VIGILANCIA;
                if (valor <= 10) return NIVEL_ALERTA;
                return NIVEL_EMERGENCIA;
            case 7: // plomo mg/L
                if (valor <= 0.001) return NIVEL_OPTIMO;
                if (valor <= 0.0025) return NIVEL_VIGILANCIA;
                if (valor <= 0.005) return NIVEL_ALERTA;
                return NIVEL_EMERGENCIA;
            case 8: // cadmio mg/L
                if (valor <= 0.0005) return NIVEL_OPTIMO;
                if (valor <= 0.001) return NIVEL_VIGILANCIA;
                if (valor <= 0.0025) return NIVEL_ALERTA;
                return NIVEL_EMERGENCIA;
            case 9: // arsenico mg/L
                if (valor <= 0.005) return NIVEL_OPTIMO;
                if (valor <= 0.01) return NIVEL_VIGILANCIA;
                if (valor <= 0.02) return NIVEL_ALERTA;
                return NIVEL_EMERGENCIA;
            case 10: // coliformes NMP/100 mL
                if (valor <= 1000) return NIVEL_OPTIMO;
                if (valor <= 2000) return NIVEL_VIGILANCIA;
                if (valor <= 4000) return NIVEL_ALERTA;
                return NIVEL_EMERGENCIA;
            case 11: // nitratos mg/L
                if (valor <= 10) return NIVEL_OPTIMO;
                if (valor <= 20) return NIVEL_VIGILANCIA;
                if (valor <= 40) return NIVEL_ALERTA;
                return NIVEL_EMERGENCIA;
            default:
                return NIVEL_OPTIMO;
        }
    }

    /** Formato legible y estable de un valor segun su parametro. */
    static String formatearValor(int parametro, double valor) {
        if (parametro == 7 || parametro == 8 || parametro == 9) return String.format(Locale.US, "%.5f", valor);
        if (parametro == 1) return String.format(Locale.US, "%.2f", valor);
        if (parametro == 4 || parametro == 10) return String.format(Locale.US, "%.1f", valor);
        if (parametro == 5) return String.format(Locale.US, "%.1f", valor);
        return String.format(Locale.US, "%.2f", valor);
    }

    // ------------------------------------------------------------------ estaciones
    static final class Estacion {
        final int codigo;
        final String nombre;
        final String distrito;
        final int cuenca;
        final int altitud;
        final double latitud;
        final double longitud;
        final String descripcion;

        Estacion(int codigo, String nombre, String distrito, int cuenca, int altitud,
                double latitud, double longitud, String descripcion) {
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

    /**
     * Catalogo referencial de 12 puntos del valle del Rimac (coordenadas aproximadas,
     * no es un registro oficial de ANA/OEFA). 4 puntos por cuenca.
     */
    static final Estacion[] ESTACIONES = {
        new Estacion(101, "RJ-01 Chicla", "Chicla", CUENCA_ALTA, 3750, -11.744, -76.265,
                "Cabecera alta del Rimac, referencia de linea base andina."),
        new Estacion(102, "RJ-02 San Mateo", "San Mateo", CUENCA_ALTA, 3150, -11.983, -76.283,
                "Tramo alto con aportes de quebradas y actividad minera historica."),
        new Estacion(103, "RJ-03 Matucana", "Matucana", CUENCA_ALTA, 2378, -12.084, -76.383,
                "Zona urbana alta del valle, control de turbidez estacional."),
        new Estacion(104, "RJ-04 Surco", "Surco", CUENCA_ALTA, 2050, -11.883, -76.433,
                "Quebrada tributaria de la margen derecha del Rimac."),
        new Estacion(105, "RJ-05 Santa Eulalia", "Santa Eulalia", CUENCA_MEDIA, 1036, -11.917, -76.667,
                "Confluencia del rio Santa Eulalia con el Rimac."),
        new Estacion(106, "RJ-06 Chosica", "Lurigancho-Chosica", CUENCA_MEDIA, 861, -11.933, -76.700,
                "Tramo medio urbano de Chosica, zona de balnearios."),
        new Estacion(107, "RJ-07 Nana", "Lurigancho-Chosica", CUENCA_MEDIA, 550, -11.967, -76.817,
                "Tramo medio bajo, control de descargas urbanas."),
        new Estacion(108, "RJ-08 Huachipa", "Lurigancho", CUENCA_MEDIA, 330, -12.017, -76.900,
                "Zona industrial y agropecuaria de Huachipa."),
        new Estacion(109, "RJ-09 Ate", "Ate", CUENCA_BAJA, 280, -12.033, -76.917,
                "Tramo urbano este de Lima, control de solidos suspendidos."),
        new Estacion(110, "RJ-10 El Agustino", "El Agustino", CUENCA_BAJA, 220, -12.050, -77.000,
                "Tramo urbano consolidado con aportes de colectores."),
        new Estacion(111, "RJ-11 Lima Cercado", "Lima", CUENCA_BAJA, 130, -12.047, -77.050,
                "Centro historico de Lima, ultimo tramo urbano del Rimac."),
        new Estacion(112, "RJ-12 Callao", "Callao", CUENCA_BAJA, 5, -12.056, -77.118,
                "Desembocadura del Rimac en el oceano Pacifico."),
    };

    static Estacion estacion(int codigo) {
        for (Estacion e : ESTACIONES) {
            if (e.codigo == codigo) return e;
        }
        return null;
    }

    static String nombreEstacion(int codigo) {
        Estacion e = estacion(codigo);
        return e == null ? "Estacion " + codigo : e.nombre;
    }

    static List<Estacion> estacionesDeCuenca(int cuenca) {
        List<Estacion> res = new ArrayList<>();
        for (Estacion e : ESTACIONES) {
            if (e.cuenca == cuenca) res.add(e);
        }
        return res;
    }
}
