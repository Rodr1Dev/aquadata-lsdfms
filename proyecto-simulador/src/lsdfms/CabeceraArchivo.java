package lsdfms;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/** Cabecera (metadata local) de cada archivo de datos Fnnn.dat. */
final class CabeceraArchivo {
    int numArchivo;
    int generacion;
    int ancho = Formato.ANCHO_RANURA;
    long totalRegistros;
    long eliminados;
    long bytesUtiles;
    long bytesEliminados;
    long finDatos = Formato.TAM_CABECERA;
    long idMin;
    long idMax;

    /** Bytes de relleno de las ranuras: el desperdicio del acceso directo por posicion. */
    long bytesRelleno() {
        return totalRegistros * ancho - bytesUtiles;
    }

    long offsetRanura(long i) {
        return Formato.TAM_CABECERA + i * ancho;
    }

    static CabeceraArchivo leer(RandomAccessFile raf) throws IOException {
        if (raf.length() < Formato.TAM_CABECERA) {
            throw new IOException("Archivo de datos truncado: " + raf.length() + " bytes (menos que la cabecera)");
        }
        byte[] b = new byte[Formato.TAM_CABECERA];
        raf.seek(0);
        raf.readFully(b);
        if (Bytes.getInt(b, 0) != Formato.MAGIC_DATOS) {
            throw new IOException("No es un archivo de datos AquaData (magic invalido)");
        }
        if (Bytes.getInt(b, 4) != Formato.VERSION) {
            throw new IOException("Version de formato " + Bytes.getInt(b, 4) + " no soportada (se espera "
                    + Formato.VERSION + "); regenere los datos");
        }
        CabeceraArchivo c = new CabeceraArchivo();
        c.numArchivo = Bytes.getInt(b, 8);
        c.generacion = Bytes.getInt(b, 12);
        c.ancho = Bytes.getInt(b, 16);
        c.totalRegistros = Bytes.getLong(b, 24);
        c.eliminados = Bytes.getLong(b, 32);
        c.bytesUtiles = Bytes.getLong(b, 40);
        c.bytesEliminados = Bytes.getLong(b, 48);
        c.finDatos = Bytes.getLong(b, 56);
        c.idMin = Bytes.getLong(b, 64);
        c.idMax = Bytes.getLong(b, 72);
        if (c.ancho < Formato.OFF_CARGA || c.ancho > 1 << 16) throw new IOException("Ancho de ranura invalido: " + c.ancho);
        if (c.finDatos != c.offsetRanura(c.totalRegistros)) {
            throw new IOException("Cabecera inconsistente: fin de datos " + c.finDatos + " no corresponde a "
                    + c.totalRegistros + " ranuras de " + c.ancho + " bytes");
        }
        if (raf.length() < c.finDatos) {
            throw new IOException("Archivo truncado: mide " + raf.length() + " bytes y la cabecera declara "
                    + c.finDatos);
        }
        return c;
    }

    static CabeceraArchivo leer(Path ruta) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(ruta.toFile(), "r")) {
            return leer(raf);
        } catch (IOException e) {
            throw new IOException(ruta.getFileName() + ": " + e.getMessage(), e);
        }
    }

    byte[] codificar() {
        byte[] b = new byte[Formato.TAM_CABECERA];
        Bytes.putInt(b, 0, Formato.MAGIC_DATOS);
        Bytes.putInt(b, 4, Formato.VERSION);
        Bytes.putInt(b, 8, numArchivo);
        Bytes.putInt(b, 12, generacion);
        Bytes.putInt(b, 16, ancho);
        Bytes.putLong(b, 24, totalRegistros);
        Bytes.putLong(b, 32, eliminados);
        Bytes.putLong(b, 40, bytesUtiles);
        Bytes.putLong(b, 48, bytesEliminados);
        Bytes.putLong(b, 56, finDatos);
        Bytes.putLong(b, 64, idMin);
        Bytes.putLong(b, 72, idMax);
        return b;
    }

    void escribir(RandomAccessFile raf) throws IOException {
        raf.seek(0);
        raf.write(codificar());
    }
}
