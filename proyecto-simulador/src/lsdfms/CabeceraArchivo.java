package lsdfms;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/** Cabecera (metadata local) de cada archivo de datos Fnnn.dat. */
final class CabeceraArchivo {
    int numArchivo;
    int generacion;
    long totalRegistros;
    long eliminados;
    long bytesEliminados;
    long finDatos = Formato.TAM_CABECERA;
    long idMin;
    long idMax;

    static CabeceraArchivo leer(RandomAccessFile raf) throws IOException {
        byte[] b = new byte[Formato.TAM_CABECERA];
        raf.seek(0);
        raf.readFully(b);
        if (Bytes.getInt(b, 0) != Formato.MAGIC_DATOS) {
            throw new IOException("No es un archivo de datos AquaData LSDFMS (magic invalido)");
        }
        int version = Bytes.getInt(b, 4);
        if (version != Formato.VERSION) {
            throw new IOException("Version de formato no soportada: " + version + " (se espera " + Formato.VERSION + ")");
        }
        CabeceraArchivo c = new CabeceraArchivo();
        c.numArchivo = Bytes.getInt(b, 8);
        c.generacion = Bytes.getInt(b, 12);
        c.totalRegistros = Bytes.getLong(b, 16);
        c.eliminados = Bytes.getLong(b, 24);
        c.bytesEliminados = Bytes.getLong(b, 32);
        c.finDatos = Bytes.getLong(b, 40);
        c.idMin = Bytes.getLong(b, 48);
        c.idMax = Bytes.getLong(b, 56);
        if (c.finDatos < Formato.TAM_CABECERA) {
            throw new IOException("Cabecera invalida: finDatos=" + c.finDatos);
        }
        return c;
    }

    static CabeceraArchivo leer(Path ruta) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(ruta.toFile(), "r")) {
            return leer(raf);
        }
    }

    byte[] codificar() {
        byte[] b = new byte[Formato.TAM_CABECERA];
        Bytes.putInt(b, 0, Formato.MAGIC_DATOS);
        Bytes.putInt(b, 4, Formato.VERSION);
        Bytes.putInt(b, 8, numArchivo);
        Bytes.putInt(b, 12, generacion);
        Bytes.putLong(b, 16, totalRegistros);
        Bytes.putLong(b, 24, eliminados);
        Bytes.putLong(b, 32, bytesEliminados);
        Bytes.putLong(b, 40, finDatos);
        Bytes.putLong(b, 48, idMin);
        Bytes.putLong(b, 56, idMax);
        return b;
    }

    void escribir(RandomAccessFile raf) throws IOException {
        raf.seek(0);
        raf.write(codificar());
    }
}
