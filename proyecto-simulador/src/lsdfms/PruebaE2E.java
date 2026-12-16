package lsdfms;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Prueba E2E (extremo a extremo) de AquaData LSDFMS con un escenario medio-duro:
 *
 *   generar datos del caso real -> INDEX serial (referencia) vs INDEX paralelo
 *   (equivalencia de huellas y tiempo) -> consultas por los 5 indices ->
 *   purga logica (parametro Plomo) -> PACK con fallo simulado antes del journal
 *   y recuperacion sin cambios -> PACK con fallo simulado a mitad del commit,
 *   rechazo de indices obsoletos, recuperacion roll-forward y reindexacion ->
 *   servidor de consultas concurrentes (5 campos) -> catalogo corrupto y
 *   reconstruccion -> verificacion final de consistencia (datos, catalogo, 5 indices).
 *
 * Corre sobre archivos binarios reales. Al final escribe un artefacto repetible
 * (por defecto resultados/e2e_aquadata.txt) y devuelve true solo si todo pasa.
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
            boolean genOk = cat.archivos.size() == archivos && cat.totalRegistros() > 0;
            linea(out, "PASO 1. GENERAR DATOS DEL CASO REAL (AquaData - calidad de agua Rimac)");
            linea(out, "  Archivos .................. %,d", cat.archivos.size());
            linea(out, "  Registros ................. %,d", cat.totalRegistros());
            linea(out, "  Tamano en disco ........... %s", Consola.mb(cat.tamanoDatos()));
            linea(out, "  Tiempo .................... %,d ms", (System.nanoTime() - t0) / 1_000_000);
            linea(out, "  [%s] repositorio generado en %s", genOk ? "OK" : "FALLO", dir.toAbsolutePath());
            ok &= genOk;
            linea(out, "");

            // ------------------------------------------- 2. INDEX serial vs paralelo
            long tS = System.nanoTime();
            Indexador.Resultado rSerie = Indexador.construir(dir, 1, false);
            long msSerie = (System.nanoTime() - tS) / 1_000_000;
            String huellaSerie = huellaIndices(dir);
            long tP = System.nanoTime();
            Indexador.Resultado rPar = Indexador.construir(dir, hilos, true);
            long msPar = (System.nanoTime() - tP) / 1_000_000;
            String huellaPar = huellaIndices(dir);
            boolean equivalencia = huellaSerie.equals(huellaPar) && rSerie.activos == rPar.activos;
            boolean cincoIndices = true;
            for (int c = 0; c < Formato.CAMPOS.length; c++) {
                try (Indice idx = Indice.abrir(dir, c)) {
                    cincoIndices &= idx.entradas == rPar.activos;
                } catch (IOException e) {
                    cincoIndices = false;
                }
            }
            linea(out, "PASO 2. INDEX() SERIAL (1 hilo) vs PARALELO (%d hilos)", hilos);
            linea(out, "  Registros indexados ....... %,d", rPar.activos);
            linea(out, "  Indices construidos ....... 5 (id, estacion, parametro, fecha, cuenca)");
            linea(out, "  Tiempo serial ............. %,d ms (fase 1: %,d ms, fase 2: %,d ms)",
                    msSerie, rSerie.msFase1, rSerie.msFase2);
            linea(out, "  Tiempo paralelo ........... %,d ms (fase 1: %,d ms, fase 2: %,d ms; segmentos: %d)",
                    msPar, rPar.msFase1, rPar.msFase2, rPar.segmentos);
            linea(out, "  Speedup (serial/paralelo) . %.2fx", (double) msSerie / Math.max(1, msPar));
            linea(out, "  Huella logica 5 indices ... %s", huellaPar);
            linea(out, "  Equivalencia serial/par .. %s", equivalencia ? "IDENTICA" : "DISTINTA");
            linea(out, "  [%s] indices paralelos equivalentes y completos", equivalencia && cincoIndices ? "OK" : "FALLO");
            ok &= equivalencia && cincoIndices;
            linea(out, "");

            // --------------------------------------- 3. consultas por los 5 indices
            byte[] regMuestra = primerActivo(dir);
            Registro m = Registro.decodificar(regMuestra, 0);
            long ubiMuestra = ubicacionDeRegistro(dir, m.id);
            boolean qId, qEst, qPar, qFec, qCue;
            long lecturasId;
            try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
                long ub = idx.buscar(m.id);
                lecturasId = idx.sondeos;
                qId = ub == ubiMuestra && ub >= 0;
            }
            try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ESTACION)) {
                qEst = idx.contiene(m.estacion, ubiMuestra) && idx.contar(m.estacion) > 0;
            }
            try (Indice idx = Indice.abrir(dir, Formato.CAMPO_PARAMETRO)) {
                qPar = idx.contiene(m.parametro, ubiMuestra) && idx.contar(m.parametro) > 0;
            }
            try (Indice idx = Indice.abrir(dir, Formato.CAMPO_CUENCA)) {
                qCue = idx.contiene(m.cuenca, ubiMuestra) && idx.contar(m.cuenca) > 0;
            }
            boolean rangoOk = true;
            int enRango = 0;
            try (Indice idx = Indice.abrir(dir, Formato.CAMPO_FECHA)) {
                long desde = m.ts - 2L * 24 * 3600 * 1000;
                long hasta = m.ts + 2L * 24 * 3600 * 1000;
                Indice.ResultadoRango rr = idx.buscarRango(desde, hasta, 20);
                enRango = rr.ubicaciones.n;
                for (int i = 0; i < rr.ubicaciones.n; i++) {
                    byte[] reg = Metadata.leerRegistro(dir, rr.ubicaciones.datos[i]);
                    long ts = Bytes.getLong(reg, Formato.OFF_TS);
                    if (ts < desde || ts > hasta) rangoOk = false;
                }
                Indice.ResultadoRango vacio = idx.buscarRango(Long.MAX_VALUE - 1000, Long.MAX_VALUE, 10);
                rangoOk &= enRango > 0 && vacio.ubicaciones.n == 0;
            }
            qFec = rangoOk;
            linea(out, "PASO 3. CONSULTAS DE ACCESO DIRECTO POR LOS 5 INDICES");
            linea(out, "  Registro de muestra ....... id=%d estacion=%d (%s) parametro=%d cuenca=%d",
                    m.id, m.estacion, Dominio.nombreEstacion((int) m.estacion), m.parametro, m.cuenca);
            linea(out, "  Indice id ................. ubicacion exacta en %d lectura(s) de indice -> %s", lecturasId,
                    qId ? "OK" : "FALLO");
            linea(out, "  Indice estacion ........... contiene el registro, total=%,d -> %s", contar(dir, Formato.CAMPO_ESTACION, m.estacion),
                    qEst ? "OK" : "FALLO");
            linea(out, "  Indice parametro .......... contiene el registro, total=%,d -> %s", contar(dir, Formato.CAMPO_PARAMETRO, m.parametro),
                    qPar ? "OK" : "FALLO");
            linea(out, "  Indice fecha (rango +-2d) . %d resultados, todos dentro del rango; rango futuro vacio -> %s",
                    enRango, qFec ? "OK" : "FALLO");
            linea(out, "  Indice cuenca ............. contiene el registro, total=%,d -> %s", contar(dir, Formato.CAMPO_CUENCA, m.cuenca),
                    qCue ? "OK" : "FALLO");
            boolean consultasOk = qId && qEst && qPar && qFec && qCue;
            linea(out, "  [%s] los 5 indices responden con referencias validas", consultasOk ? "OK" : "FALLO");
            ok &= consultasOk;
            linea(out, "");

            // --------------------------------------------------- 4. purga logica
            Metadata.Catalogo antesPurga = Metadata.leer(dir);
            long totalFisicoAntes = antesPurga.totalRegistros();
            long tamanoAntes = antesPurga.tamanoDatos();
            long activosAntes = antesPurga.totalActivos();
            t0 = System.nanoTime();
            Eliminador.Resultado purga = Eliminador.purgar(dir, hilos, Eliminador.Criterio.crear("parametro", "7"), true);
            long msPurga = (System.nanoTime() - t0) / 1_000_000;
            Metadata.Catalogo trasPurga = Metadata.leer(dir);
            long[] activosEsperados = huellaActivos(dir);
            boolean purgaOk = purga.marcados > 0
                    && trasPurga.totalRegistros() == totalFisicoAntes
                    && trasPurga.tamanoDatos() == tamanoAntes
                    && trasPurga.totalEliminados() == purga.marcados
                    && activosEsperados[0] == activosAntes - purga.marcados
                    && buscarEliminado(dir) != null;
            linea(out, "PASO 4. ELIMINACION LOGICA MASIVA (purgar parametro=7 Plomo)");
            linea(out, "  Criterio .................. %s", purga.criterio);
            linea(out, "  Registros marcados ........ %,d en %d archivo(s) (%s) en %,d ms",
                    purga.marcados, purga.archivosAfectados, Consola.mb(purga.bytes), msPurga);
            linea(out, "  Registros activos ......... %,d -> %,d", activosAntes, activosEsperados[0]);
            linea(out, "  Tamano en disco ........... %s (sin cambios: sigue en disco hasta PACK)", Consola.mb(trasPurga.tamanoDatos()));
            linea(out, "  Registro marcado legible .. %s", buscarEliminado(dir) != null ? "si, marca=ELIMINADO" : "no");
            linea(out, "  [%s] borrado logico consistente, pendiente de compactar", purgaOk ? "OK" : "FALLO");
            ok &= purgaOk;
            linea(out, "");

            // ---------------------------- 5. PACK con fallo antes de confirmar
            long[] generacionesAntes = generaciones(dir, archivos);
            long entradasIndiceAntes = entradasIndice(dir, Formato.CAMPO_ID);
            boolean falloPreLanzado = false;
            try {
                Compactador.compactar(dir, hilos, false, false, "pre");
            } catch (IOException e) {
                falloPreLanzado = true;
                linea(out, "PASO 5. PACK() CON FALLO SIMULADO ANTES DEL PUNTO DE CONFIRMACION");
                linea(out, "  Excepcion controlada ...... %s", e.getMessage());
            }
            Recuperador.Resultado recPre = Recuperador.reparar(dir, hilos, false);
            long[] generacionesTrasPre = generaciones(dir, archivos);
            boolean indicesIntactos = true;
            try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
                indicesIntactos = idx.entradas == entradasIndiceAntes;
            } catch (IOException e) {
                indicesIntactos = false;
            }
            boolean tmpLimpios = true;
            for (int n = 1; n <= archivos; n++) {
                tmpLimpios &= !Files.exists(dir.resolve(Metadata.nombreDatos(n) + ".tmp"));
            }
            boolean preOk = falloPreLanzado && !recPre.journalRecuperado && recPre.temporalesEliminados >= archivos
                    && java.util.Arrays.equals(generacionesAntes, generacionesTrasPre) && indicesIntactos && tmpLimpios;
            linea(out, "  Recuperacion .............. %s", recPre.detalle);
            linea(out, "  Originales e indices ...... generaciones sin cambios, indices validos, sin temporales");
            linea(out, "  [%s] fallo pre-commit recuperado sin perdida ni cambios", preOk ? "OK" : "FALLO");
            ok &= preOk;
            linea(out, "");

            // --------------------- 6. PACK con fallo a mitad + roll-forward + INDEX
            boolean falloMidLanzado = false;
            try {
                Compactador.compactar(dir, hilos, false, false, "mid");
            } catch (IOException e) {
                falloMidLanzado = true;
                linea(out, "PASO 6. PACK() CON FALLO SIMULADO A MITAD DEL COMMIT + RECUPERACION");
                linea(out, "  Excepcion controlada ...... %s", e.getMessage());
            }
            boolean journalPresente = Files.exists(dir.resolve(Compactador.JOURNAL));
            boolean obsoletoRechazado = false;
            try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
                obsoletoRechazado = false;
            } catch (IOException e) {
                String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
                obsoletoRechazado = msg.contains("obsoleto");
            }
            t0 = System.nanoTime();
            Recuperador.Resultado recMid = Recuperador.reparar(dir, hilos, true);
            long msRecMid = (System.nanoTime() - t0) / 1_000_000;
            long[] activosTrasPack = huellaActivos(dir);
            Metadata.Catalogo trasPack = Metadata.leer(dir);
            long[] generacionesTrasMid = generaciones(dir, archivos);
            boolean generacionesOk = true;
            for (int i = 0; i < archivos; i++) generacionesOk &= generacionesTrasMid[i] == generacionesAntes[i] + 1;
            boolean activosPreservados = activosTrasPack[0] == activosEsperados[0]
                    && activosTrasPack[1] == activosEsperados[1] && activosTrasPack[2] == activosEsperados[2];
            boolean fisicamenteEliminados = trasPack.totalRegistros() == activosEsperados[0]
                    && trasPack.totalEliminados() == 0 && trasPack.tamanoDatos() < tamanoAntes;
            boolean cincoTrasPack = trasPack.indices.size() == Formato.CAMPOS.length && trasPack.totalRegistros() == activosEsperados[0];
            for (int c = 0; c < Formato.CAMPOS.length; c++) {
                try (Indice idx = Indice.abrir(dir, c)) {
                    cincoTrasPack &= idx.entradas == activosEsperados[0];
                } catch (IOException e) {
                    cincoTrasPack = false;
                }
            }
            boolean midOk = falloMidLanzado && journalPresente && obsoletoRechazado && recMid.journalRecuperado
                    && recMid.archivosConfirmados == archivos && recMid.indicesReconstruidos
                    && generacionesOk && activosPreservados && fisicamenteEliminados && cincoTrasPack
                    && !Files.exists(dir.resolve(Compactador.JOURNAL));
            linea(out, "  Journal presente tras el fallo ..... %s", journalPresente ? "si" : "no");
            linea(out, "  Indice obsoleto rechazado .......... %s", obsoletoRechazado ? "si (generacion no coincide)" : "no");
            linea(out, "  Recuperacion ....................... %s (%,d ms)", recMid.detalle, msRecMid);
            linea(out, "  Generaciones ....................... todas +1 -> %s", generacionesOk ? "OK" : "FALLO");
            linea(out, "  Registros activos preservados ...... %,d (suma ids=%,d, xor=%,d) -> %s",
                    activosTrasPack[0], activosTrasPack[1], activosTrasPack[2], activosPreservados ? "IDENTICOS" : "DIFERENTES");
            linea(out, "  Eliminados fisicamente ............. total fisico %,d -> %,d; tamano %s -> %s",
                    totalFisicoAntes, trasPack.totalRegistros(), Consola.mb(tamanoAntes), Consola.mb(trasPack.tamanoDatos()));
            linea(out, "  Reindexacion ....................... 5 indices con %,d entradas cada uno -> %s",
                    activosEsperados[0], cincoTrasPack ? "OK" : "FALLO");
            linea(out, "  [%s] PACK recuperable: roll-forward + reindexacion sin perder activos", midOk ? "OK" : "FALLO");
            ok &= midOk;
            linea(out, "");

            // ------------------------------------------------ 7. servidor concurrente
            t0 = System.nanoTime();
            int hilosServidor = Math.max(2, Math.min(hilos, 16));
            ServidorConsultas.Resultado srv = ServidorConsultas.ejecutar(dir, clientes, consultas, hilosServidor, semilla);
            linea(out, "PASO 7. SERVIDOR DE CONSULTAS CONCURRENTES (5 campos, despues de PACK)");
            for (String l : ServidorConsultas.resumen(srv).split("\\R")) linea(out, "%s", l);
            linea(out, "  Tiempo de la corrida ....... %,d ms", (System.nanoTime() - t0) / 1_000_000);
            linea(out, "  [%s] respuestas verificadas contra los registros en disco", srv.correcto() ? "OK" : "FALLO");
            ok &= srv.correcto();
            linea(out, "");

            // ------------------- 8. catalogo corrupto + reconstruccion + verificar
            Files.writeString(dir.resolve(Metadata.ARCHIVO), "metadata corrupta por prueba E2E", StandardCharsets.UTF_8);
            Metadata.Catalogo recCat = Metadata.leerORecuperar(dir);
            boolean catalogoOk = recCat.archivos.size() == archivos && recCat.totalRegistros() == activosEsperados[0]
                    && recCat.indices.size() == Formato.CAMPOS.length;
            linea(out, "PASO 8. RECUPERACION DE CATALOGO Y VERIFICACION FINAL DE CONSISTENCIA");
            linea(out, "  metadata.cat corrupto ...... reconstruido desde cabeceras fisicas -> %s (archivos=%d, indices=%d)",
                    catalogoOk ? "OK" : "FALLO", recCat.archivos.size(), recCat.indices.size());
            int paso = (int) Math.max(1, Math.min(2000, Math.max(1, activosEsperados[0] / 300)));
            boolean verif = Verificador.verificar(dir, hilos, paso);
            boolean consultaPost = true;
            byte[] regPost = primerActivo(dir);
            Registro post = Registro.decodificar(regPost, 0);
            try (Indice idx = Indice.abrir(dir, Formato.CAMPO_ID)) {
                long ub = idx.buscar(post.id);
                if (ub < 0) consultaPost = false;
                else {
                    byte[] leido = Metadata.leerRegistro(dir, ub);
                    consultaPost = Bytes.getLong(leido, Formato.OFF_ID) == post.id;
                }
            }
            linea(out, "  Consulta posterior a PACK .. id=%d resuelta por indice y verificada contra disco -> %s",
                    post.id, consultaPost ? "OK" : "FALLO");
            linea(out, "  [%s] catalogo reconstruido y datos <-> 5 indices consistentes", catalogoOk && verif && consultaPost ? "OK" : "FALLO");
            ok &= catalogoOk && verif && consultaPost;
            linea(out, "");
        } catch (Exception e) {
            ok = false;
            linea(out, "EXCEPCION DURANTE LA PRUEBA: %s", e.toString());
            Consola.log("ERROR EN E2E: %s", e.toString());
        }

        pie(out, ok, salida);
        if (salida.toAbsolutePath().getParent() != null) Files.createDirectories(salida.toAbsolutePath().getParent());
        Files.writeString(salida, out.toString(), StandardCharsets.UTF_8);
        Consola.log("Artefacto E2E escrito en %s", salida.toAbsolutePath());
        return ok;
    }

    /** Huella logica e independiente del particionado de los 5 indices. */
    private static String huellaIndices(Path dir) throws IOException {
        StringBuilder sb = new StringBuilder();
        byte[] buf = new byte[Formato.TAM_ENTRADA * 1024];
        for (int c = 0; c < Formato.CAMPOS.length; c++) {
            long total = 0, sumaK = 288230376151711717L, sumaU = 1469598103934665603L;
            int partes = Metadata.particionesIndice(dir, c);
            for (int p = 0; p < partes; p++) {
                try (RandomAccessFile raf = new RandomAccessFile(Metadata.rutaIndice(dir, c, p).toFile(), "r")) {
                    byte[] cab = new byte[Formato.TAM_CAB_INDICE];
                    raf.readFully(cab);
                    long n = Bytes.getLong(cab, 16);
                    long pos = 0;
                    while (pos < n) {
                        int m = (int) Math.min(1024, n - pos);
                        raf.readFully(buf, 0, m * Formato.TAM_ENTRADA);
                        for (int i = 0; i < m; i++) {
                            long k = Bytes.getLong(buf, i * 16);
                            long u = Bytes.getLong(buf, i * 16 + 8);
                            total++;
                            sumaK = (sumaK * 1099511628211L) ^ (k + (k << 17));
                            sumaU = (sumaU * 1099511628211L) ^ (u + (u << 13));
                        }
                        pos += m;
                    }
                }
            }
            if (c > 0) sb.append(';');
            sb.append(String.format(Locale.US, "%s=%,d:%016x:%016x", Formato.CAMPOS[c], total, sumaK, sumaU));
        }
        return sb.toString();
    }

    /** Huella de registros activos: {cantidad, suma de ids, xor de ids}. */
    private static long[] huellaActivos(Path dir) throws IOException {
        long count = 0, sumId = 0, xorId = 0;
        for (int num : Metadata.descubrirArchivos(dir)) {
            Path ruta = Metadata.rutaDatos(dir, num);
            CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
            try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
                byte[] b = in.buf;
                while (in.siguiente()) {
                    if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                    long id = Bytes.getLong(b, in.pos + Formato.OFF_ID);
                    count++;
                    sumId += id;
                    xorId ^= id;
                }
            }
        }
        return new long[] {count, sumId, xorId};
    }

    private static byte[] primerActivo(Path dir) throws IOException {
        for (int num : Metadata.descubrirArchivos(dir)) {
            Path ruta = Metadata.rutaDatos(dir, num);
            CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
            try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
                byte[] b = in.buf;
                while (in.siguiente()) {
                    if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                    byte[] reg = new byte[in.len];
                    System.arraycopy(b, in.pos, reg, 0, in.len);
                    return reg;
                }
            }
        }
        throw new IOException("No hay registros activos");
    }

    private static byte[] buscarEliminado(Path dir) throws IOException {
        for (int num : Metadata.descubrirArchivos(dir)) {
            Path ruta = Metadata.rutaDatos(dir, num);
            CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
            try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
                byte[] b = in.buf;
                while (in.siguiente()) {
                    if (b[in.pos + Formato.OFF_MARCA] != Formato.ELIMINADO) continue;
                    byte[] reg = new byte[in.len];
                    System.arraycopy(b, in.pos, reg, 0, in.len);
                    return reg;
                }
            }
        }
        return null;
    }

    private static long ubicacionDeRegistro(Path dir, long id) throws IOException {
        for (int num : Metadata.descubrirArchivos(dir)) {
            Path ruta = Metadata.rutaDatos(dir, num);
            CabeceraArchivo cab = CabeceraArchivo.leer(ruta);
            try (LectorSecuencial in = new LectorSecuencial(ruta, "r", cab.finDatos)) {
                byte[] b = in.buf;
                while (in.siguiente()) {
                    if (b[in.pos + Formato.OFF_MARCA] != Formato.ACTIVO) continue;
                    if (Bytes.getLong(b, in.pos + Formato.OFF_ID) == id) return Formato.ubicacion(num, in.offset);
                }
            }
        }
        return -1;
    }

    private static long contar(Path dir, int campo, long clave) throws IOException {
        try (Indice idx = Indice.abrir(dir, campo)) {
            return idx.contar(clave);
        }
    }

    private static long entradasIndice(Path dir, int campo) throws IOException {
        try (Indice idx = Indice.abrir(dir, campo)) {
            return idx.entradas;
        }
    }

    private static long[] generaciones(Path dir, int archivos) throws IOException {
        long[] g = new long[archivos];
        for (int n = 1; n <= archivos; n++) {
            g[n - 1] = CabeceraArchivo.leer(Metadata.rutaDatos(dir, n)).generacion;
        }
        return g;
    }

    private static void cabecera(StringBuilder out, String ahora, Path dir, int archivos, int mb,
            int clientes, int consultas, int hilos, long semilla) {
        linea(out, "==============================================================================");
        linea(out, " AquaData LSDFMS - PRUEBA E2E COMPLETA (INDEX, PACK recuperable, 5 indices)");
        linea(out, "==============================================================================");
        linea(out, " Fecha     : %s", ahora);
        linea(out, " Escenario : %d archivos x %d MB; INDEX 1 vs %d hilos; %d clientes x %d consultas; semilla %d",
                archivos, mb, hilos, clientes, consultas, semilla);
        linea(out, " Carpeta   : %s", dir.toAbsolutePath());
        linea(out, " Casos     : equivalencia serial/paralelo; consultas por id, estacion, parametro, fecha y cuenca;");
        linea(out, "             purga logica de parametro Plomo; fallo PACK pre-commit y mid-commit con recuperacion;");
        linea(out, "             indice obsoleto rechazado; servidor concurrente; catalogo corrupto; verificacion final.");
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
