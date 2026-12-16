package lsdfms;

/**
 * Progreso real de las etapas paralelas. PoolHilos reporta cuantas tareas
 * terminaron sobre el total de la etapa; la operacion en curso (si existe)
 * expone estos valores a la API/UI. Sin operacion activa no hace nada.
 */
final class Progreso {
    private Progreso() {}

    interface Oyente {
        void cambio(String etapa, int hechas, int total);
    }

    private static volatile Oyente oyente;

    static void fijarOyente(Oyente nuevo) {
        oyente = nuevo;
    }

    static void etapa(String nombre, int total) {
        Oyente o = oyente;
        if (o != null) o.cambio(nombre, 0, total);
    }

    static void avance(String nombre, int hechas, int total) {
        Oyente o = oyente;
        if (o != null) o.cambio(nombre, hechas, total);
    }
}
