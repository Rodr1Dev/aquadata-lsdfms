package lsdfms;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Prueba E2E (extremo a extremo) del LSDFMS con un escenario medio-duro:
 *
 *   generar (4 archivos x 16 MB) -> INDEX() -> purga CANCEL (logica) ->
 *   PACK() + reindexacion -> SERVIDOR DE CONSULTAS CONCURRENTES (8 clientes x
 *   120 consultas, con ids/pids existentes e inexistentes) -> verificacion de
 *   consistencia datos <-> indices.
 *
 * Corre sobre archivos binarios reales y verifica cada respuesta del servidor
 * leyendo el registro apuntado directamente del disco (sin usar el indice).
 * Al final escribe un artefacto repetible en resultados/servidor_e2e.txt:
 * volver a ejecutar `java -cp out lsdfms.Main e2e` lo regenera y el codigo de
 * salida es 0 solo si todas las comprobaciones pasan.
 */
final class PruebaE2E {
    private PruebaE2E() {}

    static boolean ejecutar(Path dir, int archivos, int mb, int clientes, int consultas,
            int hilos, long semilla, Path salida) throws Exception {
        StringBuilder out = new StringBuilder();
        boolean ok = true;
        String ahora = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));

        cabecera(out, ahora, dir, archivos, mb, clientes, consultas, hilos, semilla);

        try {
            // ---------------------------------------------------------- 1. generar
            long t0 = System.nanoTime();
            Generador.generar(dir, archivos, mb * 1024L * 1024L, hilos, semilla);
            Metadata.Catalogo cat = Metadata.leer(dir);
            linea(out, "PASO 1. GENERAR DATOS DEL CASO REAL");
            linea(out, "  Archivos .................. %,d", archivos);
            linea(out, "  Registros ................. %,d", cat.totalRegistros());
            linea(out, "  Tamano en disco ........... %s", Consola.mb(cat.tamanoDatos()));
            linea(out, "  Tiempo .................... %,d ms", (System.nanoTime() - t0) / 1_000_000);
            linea(out, "  [OK] datos generados en %s", dir.toAbsolutePath());
            linea(out, "");

            // ------------------------------------------------------------ 2. INDEX
            t0 = System.nanoTime();
            Indexador.Resultado idx = Indexador.construir(dir, hilos, true);
            linea(out, "PASO 2. INDEX() PARALELO");
            linea(out, "  Registros indexados ....... %,d", idx.activos);
            linea(out, "  Tiempo total .............. %,d ms (fase 1: %,d ms, fase 2: %,d ms)",
                    idx.msTotal, idx.msFase1, idx.msFase2);
            linea(out, "  [OK] indices construidos");
            linea(out, "");

            // ------------------------------------------------------------ 3. purga
            t0 = System.nanoTime();
            long[] purga = Eliminador.purgar(dir, hilos, Formato.CANCEL, null, true);
            linea(out, "PASO 3. ELIMINACION LOGICA (purgar procesos CANCEL)");
            linea(out, "  Procesos cancelados ....... %,d", purga[0]);
            linea(out, "  Registros marcados ........ %,d (%s)", purga[1], Consola.mb(purga[2]));
            linea(out, "  Tiempo .................... %,d ms", (System.nanoTime() - t0) / 1_000_000);
            linea(out, "  [OK] quedan marcados, todavia en disco");
            linea(out, "");

            // ------------------------------------------------------ 4. PACK + INDEX
            t0 = System.nanoTime();
            Compactador.Resultado pack = Compactador.compactar(dir, hilos, false, true);
            long msPack = (System.nanoTime() - t0) / 1_000_000;
            t0 = System.nanoTime();
            Indexador.Resultado re = Indexador.construir(dir, hilos, true);
            linea(out, "PASO 4. PACK() PARALELO + REINDEXACION");
            linea(out, "  Eliminados fisicamente .... %,d registros", pack.registrosAntes - pack.registrosDespues);
            linea(out, "  Espacio recuperado ........ %s (%s -> %s)", Consola.mb(pack.bytesAntes - pack.bytesDespues),
                    Consola.mb(pack.bytesAntes), Consola.mb(pack.bytesDespues));
            linea(out, "  Tiempo de PACK ............ %,d ms", msPack);
            linea(out, "  Reindexacion .............. %,d registros en %,d ms", re.activos, re.msTotal);
            linea(out, "  [OK] posiciones cambiadas e indices reconstruidos");
            linea(out, "");

            // --------------------------------------------------------- 5. servidor
            t0 = System.nanoTime();
            ServidorConsultas.Resultado srv = ServidorConsultas.ejecutar(dir, clientes, consultas, hilos, semilla);
            linea(out, "PASO 5. SERVIDOR DE CONSULTAS CONCURRENTES (despues de PACK)");
            for (String l : ServidorConsultas.resumen(srv).split("\\R")) linea(out, "%s", l);
            linea(out, "  Tiempo de la corrida ...... %,d ms", (System.nanoTime() - t0) / 1_000_000);
            linea(out, "  [%s] respuestas verificadas contra los registros en disco", srv.correcto() ? "OK" : "FALLO");
            ok &= srv.correcto();
            linea(out, "");

            // ------------------------------------------------------- 6. verificador
            linea(out, "PASO 6. VERIFICACION DE CONSISTENCIA DATOS <-> INDICES");
            boolean verif = Verificador.verificar(dir, hilos, 2000);
            ok &= verif;
            linea(out, "  [%s] cada referencia del indice apunta al registro correcto", verif ? "OK" : "FALLO");
            linea(out, "");
        } catch (Exception e) {
            ok = false;
            linea(out, "EXCEPCION DURANTE LA PRUEBA: %s", e.toString());
            Consola.log("ERROR EN E2E: %s", e.toString());
        }

        pie(out, ok, salida);
        Files.createDirectories(salida.toAbsolutePath().getParent());
        Files.writeString(salida, out.toString());
        Consola.log("Artefacto E2E escrito en %s", salida.toAbsolutePath());
        return ok;
    }

    private static void cabecera(StringBuilder out, String ahora, Path dir, int archivos, int mb,
            int clientes, int consultas, int hilos, long semilla) {
        linea(out, "==============================================================================");
        linea(out, " LSDFMS - PRUEBA E2E DEL SERVIDOR DE CONSULTAS CONCURRENTES");
        linea(out, "==============================================================================");
        linea(out, " Fecha     : %s", ahora);
        linea(out, " Escenario : %d archivos x %d MB; %d clientes x %d consultas; %d hilos servidores",
                archivos, mb, clientes, consultas, hilos);
        linea(out, " Semilla   : %d", semilla);
        linea(out, " Carpeta   : %s", dir.toAbsolutePath());
        linea(out, " Casos     : consulta por id (existente / inexistente), por pid (historial real /");
        linea(out, "             inexistente), despues de PACK (los offsets cambiaron), varias pestanas");
        linea(out, "             de clientes a la vez sobre una cola sincronizada (respuestas fuera de orden).");
        linea(out, "------------------------------------------------------------------------------");
    }

    private static void pie(StringBuilder out, boolean ok, Path salida) {
        linea(out, "------------------------------------------------------------------------------");
        linea(out, "RESULTADO: %s", ok ? "PASS" : "FAIL");
        linea(out, "  Artefacto ....... %s", salida.toAbsolutePath());
        linea(out, "  Repetible con ... java -cp out lsdfms.Main e2e");
        linea(out, "  Codigo de salida . %d", ok ? 0 : 2);
        linea(out, "==============================================================================");
    }

    /** Imprime en consola y agrega la misma linea al artefacto. */
    private static void linea(StringBuilder out, String formato, Object... args) {
        String texto = String.format(Locale.US, formato, args);
        Consola.log("%s", texto);
        out.append(texto).append(System.lineSeparator());
    }
}
