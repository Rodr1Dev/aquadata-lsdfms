package lsdfms;

/** Arreglo dinamico de long con ordenamiento y busqueda binaria propios. */
final class ListaLong {
    long[] datos = new long[1024];
    int n = 0;

    void agregar(long v) {
        if (n == datos.length) {
            long[] nuevo = new long[datos.length * 2];
            System.arraycopy(datos, 0, nuevo, 0, n);
            datos = nuevo;
        }
        datos[n++] = v;
    }

    void agregarTodos(ListaLong otra) {
        for (int i = 0; i < otra.n; i++) agregar(otra.datos[i]);
    }

    void ordenar() {
        Ordenamiento.ordenar(datos, new long[n], n, new long[n], new long[n]);
    }

    /** Requiere que la lista este ordenada. */
    boolean contiene(long v) {
        int lo = 0, hi = n - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            long x = datos[mid];
            if (x < v) lo = mid + 1;
            else if (x > v) hi = mid - 1;
            else return true;
        }
        return false;
    }
}
