package lsdfms;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Lector por acceso directo que mantiene abierto un RandomAccessFile por
 * archivo mientras dura una consulta. Metadata.leerRegistro abre y cierra el
 * archivo en cada llamada; aqui se leen cientos de registros seguidos y
 * reabrir cada vez domina el tiempo. Valida las referencias igual que
 * Metadata.leerRegistro. No es seguro entre hilos: un lector por consulta.
 */
final class AccesoDirecto implements Closeable {
    private final Path dir;
    private final Map<Integer, RandomAccessFile> abiertos = new HashMap<>();
    private final Map<Integer, CabeceraArchivo> cabeceras = new HashMap<>();
    private byte[] ranura = new byte[Formato.ANCHO_RANURA];

    AccesoDirecto(Path dir) {
        this.dir = dir;
    }

    byte[] leer(long ubicacion) throws IOException {
        int num = Formato.archivoDe(ubicacion);
        long off = Formato.offsetDe(ubicacion);
        RandomAccessFile raf = abiertos.get(num);
        if (raf == null) {
            raf = new RandomAccessFile(Metadata.rutaDatos(dir, num).toFile(), "r");
            abiertos.put(num, raf);
            cabeceras.put(num, CabeceraArchivo.leer(raf));
        }
        CabeceraArchivo cab = cabeceras.get(num);
        if (off < Formato.TAM_CABECERA || off >= cab.finDatos || (off - Formato.TAM_CABECERA) % cab.ancho != 0) {
            throw new IOException("La referencia " + Metadata.nombreDatos(num) + "@" + off
                    + " no corresponde al inicio de una ranura");
        }
        if (ranura.length != cab.ancho) ranura = new byte[cab.ancho];
        raf.seek(off);
        raf.readFully(ranura);
        String error = Formato.validar(ranura, 0, cab.ancho);
        if (error != null) throw new IOException(Metadata.nombreDatos(num) + "@" + off + ": registro invalido (" + error + ")");
        return Arrays.copyOf(ranura, Bytes.getInt(ranura, 0));
    }

    @Override
    public void close() throws IOException {
        IOException primero = null;
        for (RandomAccessFile r : abiertos.values()) {
            try {
                r.close();
            } catch (IOException e) {
                if (primero == null) primero = e;
            }
        }
        abiertos.clear();
        if (primero != null) throw primero;
    }
}
