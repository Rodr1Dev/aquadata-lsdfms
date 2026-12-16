package lsdfms;

/**
 * Merge sort propio sobre pares (clave, valor) guardados en dos arreglos
 * paralelos. Ordena por clave y, a igualdad, por valor. O(n log n).
 * Si los datos ya vienen ordenados termina en O(n).
 */
final class Ordenamiento {
    private Ordenamiento() {}

    static void ordenar(long[] k, long[] v, int n, long[] tk, long[] tv) {
        msort(k, v, 0, n, tk, tv);
    }

    private static boolean menorIgual(long k1, long v1, long k2, long v2) {
        return k1 < k2 || (k1 == k2 && v1 <= v2);
    }

    private static void msort(long[] k, long[] v, int lo, int hi, long[] tk, long[] tv) {
        if (hi - lo <= 24) {
            insercion(k, v, lo, hi);
            return;
        }
        int mid = (lo + hi) >>> 1;
        msort(k, v, lo, mid, tk, tv);
        msort(k, v, mid, hi, tk, tv);
        if (menorIgual(k[mid - 1], v[mid - 1], k[mid], v[mid])) return; // ya ordenado
        int nIzq = mid - lo;
        System.arraycopy(k, lo, tk, lo, nIzq);
        System.arraycopy(v, lo, tv, lo, nIzq);
        int i = lo, j = mid, d = lo;
        while (i < mid && j < hi) {
            if (menorIgual(tk[i], tv[i], k[j], v[j])) {
                k[d] = tk[i]; v[d] = tv[i]; i++;
            } else {
                k[d] = k[j]; v[d] = v[j]; j++;
            }
            d++;
        }
        while (i < mid) {
            k[d] = tk[i]; v[d] = tv[i]; i++; d++;
        }
    }

    private static void insercion(long[] k, long[] v, int lo, int hi) {
        for (int i = lo + 1; i < hi; i++) {
            long ck = k[i], cv = v[i];
            int j = i - 1;
            while (j >= lo && !menorIgual(k[j], v[j], ck, cv)) {
                k[j + 1] = k[j];
                v[j + 1] = v[j];
                j--;
            }
            k[j + 1] = ck;
            v[j + 1] = cv;
        }
    }
}
