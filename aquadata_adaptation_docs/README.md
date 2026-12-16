# AquaData LSDFMS

**AquaData LSDFMS** es un proyecto académico orientado a la administración y procesamiento de un repositorio de datos a gran escala, aplicado al caso de información de calidad del agua del río Rímac.

El sistema debe demostrar el diseño e implementación de operaciones de acceso directo, indexación y compactación, incorporando programación paralela y ejecución remota según los requisitos confirmados del curso.

> Este README describe el resultado esperado. No asumir que una característica está implementada hasta verificarla en el código y en una ejecución real.

## Objetivo

Administrar un conjunto de archivos `F1..Fn` con registros y campos de longitud variable, usando metadatos para describir su estructura y archivos de índices para localizar registros sin recorrer todo el repositorio.

Las operaciones centrales son:

- **INDEX:** construir y consultar índices persistentes basados en campos de los registros.
- **PACK:** compactar archivos eliminando registros marcados para eliminación y actualizando las referencias relacionadas.

## Caso de aplicación

El dominio es el monitoreo de calidad del agua del río Rímac. La información puede incluir mediciones, puntos de muestreo y parámetros ambientales. Estos datos dan contexto real a las operaciones de gestión de archivos; el propósito principal no es reemplazar el LSDFMS por un dashboard de indicadores.

## Experiencia de uso esperada

La interfaz utiliza la dirección visual **Ambiental / Sostenible**:

- Verde bosque, verde agua y acentos menta.
- Fondos claros, paneles limpios y jerarquía visual sencilla.
- Referencias visuales discretas al río y al entorno natural.
- Tablas legibles, gráficos sobrios y estados operativos explícitos.

### Módulos previstos

1. **Inicio:** estado general del repositorio, volumen administrado y actividad reciente.
2. **Mediciones:** consulta de datos del dominio cuando corresponda.
3. **Puntos de muestreo:** organización de ubicaciones asociadas a las mediciones.
4. **Archivos:** exploración de componentes `F1..Fn`, sus metadatos y registros.
5. **Índices:** configuración, construcción, consulta y reconstrucción de índices.
6. **Procesamiento:** ejecución de `INDEX` y `PACK`, progreso, resultado y errores.
7. **Monitoreo:** hilos/tareas, duración y recursos reales del entorno.
8. **Reportes e historial:** evidencia de ejecuciones y métricas comparables.
9. **Configuración:** parámetros de estructura, almacenamiento y entorno.

La navegación final debe corresponder a las funcionalidades efectivamente implementadas.

## Flujo funcional esperado

1. El usuario accede al sistema.
2. El sistema carga el catálogo de archivos y metadatos.
3. El usuario explora los componentes del repositorio.
4. El usuario selecciona los campos que deben indexarse, según la configuración admitida.
5. `INDEX` procesa los archivos y genera referencias persistentes.
6. El usuario consulta registros mediante los índices.
7. Los registros destinados a eliminación se marcan según la política definida.
8. `PACK` genera una versión compacta que conserva los registros activos.
9. El sistema actualiza metadatos e índices y registra el resultado.
10. El usuario consulta métricas y evidencia de la operación.

## Arquitectura esperada

La separación lógica debe permitir identificar:

- **Interfaz web:** presentación y envío de solicitudes.
- **Backend/API:** validación, coordinación de operaciones y exposición de estados.
- **Motor LSDFMS:** acceso directo, metadatos, `INDEX` y `PACK`.
- **Coordinación paralela:** particionamiento, hilos/tareas, sincronización y manejo de errores.
- **Almacenamiento:** archivos de datos, índices, metadatos y temporales.

Esta es una organización lógica objetivo. El agente debe adaptarla al lenguaje, framework y estructura que ya existan, sin iniciar una reescritura por preferencia personal.

## Procesamiento paralelo

La solución debe hacer visible qué trabajo se ejecuta en paralelo, cómo se divide, qué recursos comparte y cómo se evita la corrupción de archivos. Debe existir una comparación válida entre procesamiento serial y paralelo, usando los mismos datos y verificando equivalencia de resultados.

La topología confirmada es un servidor virtual cloud donde se ejecutan el backend y todos los hilos de INDEX y PACK (ver `proyecto-simulador/docs/DESPLIEGUE_CLOUD.md`).

## Datos y escala

Las decisiones de trabajo actuales consideran un volumen de referencia de 20 GB, cinco índices, estructura parametrizable y fuente híbrida. Son parámetros de planificación que deben validarse frente a la implementación y al entorno; no se deben presentar como exigencias literales del enunciado sin evidencia.

## Ejecución y despliegue

Los comandos exactos de instalación, compilación, ejecución, configuración y despliegue deben completarse después de inspeccionar el proyecto real. No inventar comandos, variables de entorno, puertos, servicios ni credenciales.

El README final debe incluir:
- versiones y requisitos del entorno;
- instalación de dependencias;
- configuración;
- preparación de datos;
- ejecución local;
- ejecución de pruebas E2E;
- despliegue remoto/cloud;
- ubicación de logs y artefactos;
- recuperación ante fallos conocidos.

## Evidencia de funcionamiento

La entrega debe poder demostrar:

- acceso directo a registros variables;
- consistencia del repositorio de metadatos;
- creación y consulta de índices;
- compactación sin pérdida de registros activos;
- equivalencia de resultados seriales y paralelos;
- mediciones de rendimiento;
- ejecución remota en la topología acordada;
- una interfaz conectada a resultados reales.

## Estructura del repositorio

La estructura real se documentará tras la auditoría inicial. No crear una estructura nueva por anticipado ni mover archivos sin necesidad demostrada.

## Estado del proyecto

Este documento define la experiencia y el resultado objetivo. El estado real de cada módulo debe registrarse en `ROADMAP.md` y actualizarse conforme se verifique la implementación.
