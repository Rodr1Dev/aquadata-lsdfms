package lsdfms;

/**
 * Cola sincronizada (FIFO) implementada desde cero con una lista enlazada
 * y el monitor del objeto (synchronized / wait / notifyAll).
 * Los hilos trabajadores toman tareas de aqui; si la cola esta vacia
 * esperan, y cuando se cierra y se vacia reciben null y terminan.
 */
final class ColaSincronizada<T> {
    private static final class Nodo<T> {
        final T valor;
        Nodo<T> sig;
        Nodo(T valor) { this.valor = valor; }
    }

    private Nodo<T> ini;
    private Nodo<T> fin;
    private int tam;
    private boolean cerrada;

    synchronized void poner(T valor) {
        if (cerrada) throw new IllegalStateException("Cola cerrada");
        Nodo<T> n = new Nodo<>(valor);
        if (fin == null) ini = n; else fin.sig = n;
        fin = n;
        tam++;
        notifyAll();
    }

    /** Bloquea hasta que haya un elemento. Devuelve null si la cola se cerro y quedo vacia. */
    synchronized T tomar() throws InterruptedException {
        while (ini == null && !cerrada) wait();
        if (ini == null) return null;
        Nodo<T> n = ini;
        ini = n.sig;
        if (ini == null) fin = null;
        tam--;
        return n.valor;
    }

    synchronized void cerrar() {
        cerrada = true;
        notifyAll();
    }

    /** Descarta lo pendiente (se usa cuando una tarea falla). */
    synchronized void vaciar() {
        ini = null;
        fin = null;
        tam = 0;
    }

    synchronized int tamano() {
        return tam;
    }
}
