# AquaData LSDFMS — Especificación de adaptación

## 1. Propósito de este documento

Este documento guía la evolución del proyecto **AquaData LSDFMS** a partir de los archivos y programas que ya existen. No describe un desarrollo desde cero ni autoriza reemplazar la implementación actual por otra arquitectura sin justificación.

El objetivo académico principal es estudiar, analizar, diseñar e implementar una solución de computación paralela para optimizar el rendimiento de un **Large Scale Data File Management System (LSDFMS)** mediante las operaciones `INDEX()` y `PACK()`, asociándola a un caso real de aplicación.

## 2. Orden de autoridad de las fuentes

Al tomar decisiones, aplicar este orden:

1. Enunciado del trabajo de aplicación **“Indexación y Compactación de Datos a Gran Escala”**.
2. Indicaciones y materiales del curso incluidos en la carpeta de referencia del profesor.
3. Código fuente, datos y demostraciones ya existentes en el repositorio local.
4. Decisiones de diseño registradas en este documento.
5. Propuestas nuevas del agente, que deben identificarse como propuestas y no como requisitos del profesor.

No convertir ejemplos de clase en requisitos obligatorios si el enunciado no los establece. Si dos fuentes parecen contradecirse, documentar la diferencia y solicitar confirmación en vez de resolverla mediante una suposición.

## 3. Enunciado académico: requisitos confirmados

El material del trabajo de aplicación establece que:

- Un LSDFMS puede considerarse una sucesión de archivos `F1, F2, F3, ... FN`.
- Los archivos se organizan en modo de **acceso directo**.
- La longitud de los campos y de los registros es variable.
- La gestión se realiza mediante información establecida en un repositorio de metadatos.
- Cada archivo es un componente del LSDFMS y dispone de una estructura de índices.
- Los registros pueden ser accedidos aleatoriamente mediante referencias de índices.
- Un índice contiene referencias a las posiciones de los datos ordenados según un campo de información.
- La compactación elimina registros marcados para eliminación para optimizar el almacenamiento.
- La solución debe estudiar, analizar, diseñar e implementar una alternativa de **computación paralela** para optimizar el LSDFMS mediante:
  - `INDEX()`: indexación del LSDFMS.
  - `PACK()`: compactación del LSDFMS.
- La solución debe asociarse a un proyecto de asignatura que evidencie un caso real.

No reducir el problema a ordenar una colección cargada completamente en memoria. La orientación del material es el procesamiento de repositorios/archivos y el acceso directo.

## 4. Contexto del caso de aplicación

El proyecto AquaData utiliza como caso de aplicación información de calidad del agua del río Rímac. La interfaz y los datos de dominio pueden presentar mediciones, puntos de muestreo y parámetros ambientales, pero el núcleo académico debe seguir siendo la administración de archivos a gran escala y las operaciones `INDEX` y `PACK`.

La fuente de datos se ha definido como **híbrida** en las decisiones actuales del proyecto. Inspeccionar su implementación real antes de cambiarla y documentar qué datos provienen de cada fuente. No reemplazar datos existentes por datos ficticios sin autorización.

## 5. Decisiones actuales del proyecto (no confundir con requisitos del profesor)

Las siguientes decisiones se han venido utilizando como objetivos de diseño:

- Volumen objetivo de referencia: **20 GB**.
- Cantidad de índices prevista: **5**.
- Definición de la estructura de registro: **parametrizable**.
- Fuente de datos: **híbrida**.
- Despliegue cloud: se está evaluando como requisito de ejecución remota; no asumir proveedor ni topología multi-nodo sin confirmación explícita.

Estos valores son decisiones de trabajo, no condiciones literales del enunciado. Antes de implementarlos, comprobar si el código actual ya los soporta y si son alcanzables en el entorno disponible. El ejemplo de 20 GB no debe tratarse como obligación académica si las indicaciones del profesor no lo establecen expresamente.

## 6. Material del curso que debe revisarse

En el paquete local proporcionado se encuentran, entre otros:

- `TRABAJO DE APLICACIÓN - Indexación y Compactación de Datos a Gran Escala.docx`
- `NOTAS DE CLASE PROG_ CONCURRENTE PARALELA.docx`
- `SILABO 2026-2 P2018y2023-C08-20W0805-PROGRAMACION CONCURRENTE Y PARALELA (1).docx`
- `EP - PCP.docx`
- `TRABAJO DE APLICACION 1.docx`
- `Demo_RAF2.java`
- `Create_RAF.java`
- `DataIndex.java`
- `SynchronizedQueue.java`
- `ClusterComputing_1.java`
- `MultiThreading_UbiGeo_1.java`, `MultiThreading_UbiGeo_2.java`, `MultiThreading_UbiGeo_3.java`
- `SO_Tools.java`, `PP_Library.java`, `Global.java`
- `UbiGeo.txt`, `CCPP.txt`, `Configuracion.txt`, `PPCCPP.DAT`, `DATA.TXT`
- `TRABAJO DE APLICACIÓN...` y otros archivos de demostración.

El agente debe inspeccionar el contenido completo de los documentos relevantes y contrastarlo con el código. No asumir que todas las prácticas y evaluaciones del curso forman parte del alcance de AquaData.

## 7. Estado inicial conocido: código que debe auditarse

El paquete contiene implementaciones y ejemplos relacionados con:

- Conversión de archivos secuenciales TXT a archivos de acceso directo DAT mediante `Create_RAF.java`.
- Lectura con `RandomAccessFile` y posicionamiento con `seek()` en `Demo_RAF2.java`.
- Una implementación de indexación sobre `PPCCPP.DAT` en `DataIndex.java`.
- Colas de solicitudes y respuestas usando `BlockingQueue` y `LinkedBlockingQueue` en `SynchronizedQueue.java`.
- Detección de host/IP y asignación de datos por dirección IP en `ClusterComputing_1.java`, con `Configuracion.txt`.
- Procesamiento multihilo de información geográfica en las clases `MultiThreading_UbiGeo_*`.
- Utilidades compartidas en `SO_Tools.java` y `PP_Library.java`.

Esto es un inventario inicial, no una certificación de que las clases compilen, estén completas o satisfagan los requisitos finales. Verificar dependencias, entradas, salidas, errores, concurrencia y comportamiento real.

## 8. Requisitos funcionales objetivo

### RF-01 — Repositorio LSDFMS
Administrar un conjunto configurable de archivos `F1..Fn` como componentes del repositorio. Mantener metadatos suficientes para identificar cada archivo, su estructura, sus campos, sus registros y el estado de sus operaciones.

### RF-02 — Acceso directo
Permitir localizar y leer registros mediante posiciones/referencias de archivo sin recorrer obligatoriamente todo el archivo desde el inicio.

### RF-03 — Registros y campos variables
Representar registros y campos de longitud variable. La definición de estructura debe poder parametrizarse. No imponer un formato fijo nuevo hasta haber inspeccionado los formatos existentes y definido una migración compatible.

### RF-04 — Metadatos
Mantener un repositorio de metadatos que describa los archivos y la estructura necesaria para interpretar sus registros y sus índices.

### RF-05 — INDEX
Construir índices basados en campos seleccionados, almacenando referencias válidas a las posiciones de los registros. Debe ser posible consultar registros usando dichos índices. La implementación debe ser propia y comprensible, no una llamada opaca a una biblioteca que resuelva el algoritmo central.

### RF-06 — PACK
Eliminar físicamente los registros marcados para eliminación y generar un repositorio compacto consistente. Preservar los registros activos, actualizar metadatos e índices afectados y manejar interrupciones/errores sin dejar el repositorio en un estado incoherente.

### RF-07 — Procesamiento paralelo
Implementar el trabajo paralelo con mecanismos explícitos y verificables. La distribución de tareas debe respetar dependencias, sincronización y seguridad de acceso a archivos. Comparar resultados con una referencia serial cuando corresponda y medir tiempos de ejecución.

### RF-08 — Observabilidad
Mostrar el estado de las operaciones, progreso, duración, resultado, errores y métricas relevantes. No presentar cifras simuladas como si fueran métricas reales.

### RF-09 — Interfaz AquaData
Conservar la identidad visual seleccionada: **Ambiental / Sostenible**, con verde bosque, verde agua, fondos claros, acentos menta y referencias visuales discretas al río Rímac. La interfaz debe priorizar claridad y uso operativo, no decoración.

### RF-10 — Despliegue remoto
Preparar el sistema para ejecutarse en el entorno remoto/cloud que finalmente se confirme. Distinguir entre ejecutar varios hilos en un único servidor virtual y distribuir procesos entre varios nodos. No declarar que un despliegue local equivale a cloud.

## 9. Requisitos no funcionales

- Mantener integridad de datos y consistencia entre archivos, índices y metadatos.
- Evitar cargar el repositorio completo en memoria cuando el volumen objetivo exceda la memoria disponible.
- Manejar errores de E/S, archivos ausentes, registros inválidos, fallos durante `PACK` y operaciones concurrentes.
- Evitar condiciones de carrera y escrituras simultáneas no coordinadas.
- Mantener trazabilidad de operaciones y resultados reproducibles.
- Conservar compatibilidad con la estructura y los datos existentes siempre que sea viable.
- Documentar límites reales de volumen y rendimiento del entorno de ejecución.
- No añadir complejidad distribuida que no aporte al requisito confirmado.

## 10. Arquitectura: principios de adaptación

1. **Inspeccionar antes de modificar.** Crear un mapa de módulos, clases, dependencias, puntos de entrada y formatos de datos.
2. **Reutilizar antes de reemplazar.** Aprovechar código existente si su comportamiento es correcto y puede mantenerse.
3. **Cambios pequeños.** Separar las modificaciones en etapas que puedan ejecutarse y revisarse.
4. **Núcleo académico visible.** La implementación de acceso directo, indexación, compactación y coordinación paralela debe poder explicarse y rastrearse.
5. **Interfaz separada del motor.** La UI debe consumir operaciones del backend; no implementar `INDEX` o `PACK` dentro de componentes visuales.
6. **Persistencia en disco.** El procesamiento debe operar sobre archivos y buffers acotados, de acuerdo con el volumen.
7. **Paralelismo justificado.** Definir unidades de trabajo, coordinación, sincronización y manejo de errores.
8. **Migración explícita.** Si se requiere cambiar formatos, crear una estrategia de compatibilidad, conversión y recuperación.

## 11. Cloud y topología

La documentación de clase contempla conceptos de memoria compartida/distribuida, paso de mensajes y computación distribuida. El ejemplo `ClusterComputing_1.java` identifica equipos mediante IP y distribuye datos según `Configuracion.txt`; es una demostración de procesamiento coordinado en red, no una especificación de un proveedor cloud.

Hasta que el profesor confirme el nivel requerido, tratar estas alternativas como opciones distintas:

- **Opción A:** un servidor virtual cloud que ejecuta el backend y varios hilos/procesos locales.
- **Opción B:** varios nodos cloud que intercambian tareas/resultados por red.

No asumir que A satisface definitivamente la expectativa de Cloud Computing ni imponer B sin confirmación. Mantener el diseño adaptable y registrar la decisión pendiente.

## 12. Límites de alcance

No incorporar automáticamente como requisitos del producto:
- El examen parcial de paralelismo orientado a tareas y su modelo de ocho procesos.
- El ejercicio de aprendizaje no supervisado.
- La descomposición QR o multiplicación de matrices de otras prácticas.
- La demostración de colas como funcionalidad obligatoria del LSDFMS, salvo que el enunciado o el profesor confirme su integración.

Estos materiales pueden orientar conceptos y técnicas, pero deben mantenerse separados del alcance principal cuando no exista una relación demostrada.

## 13. Criterios de aceptación

El proyecto estará listo cuando se pueda demostrar, con datos reales o justificadamente representativos:

- La estructura del repositorio y sus metadatos.
- La lectura aleatoria de registros de longitud variable.
- La creación y consulta de los índices configurados.
- La ejecución de `PACK` preservando todos los registros activos y eliminando los marcados.
- La consistencia de los índices y metadatos después de `PACK`.
- El procesamiento paralelo con coordinación segura.
- Una comparación válida frente a la versión serial, incluyendo equivalencia de resultados y tiempos.
- La ejecución desde la interfaz y la consulta del estado real de las operaciones.
- El funcionamiento en el entorno cloud finalmente acordado.
- La documentación de cómo ejecutar y verificar la aplicación.

## 14. Pendientes que requieren confirmación o inspección

- Topología cloud requerida: un servidor virtual o varios nodos.
- Volumen real alcanzable y si 20 GB es un objetivo o una exigencia.
- Formato definitivo de registros y metadatos.
- Semántica exacta de los cinco índices previstos y campos que indexan.
- Contrato de `PACK`: marcado lógico, política de recuperación y reemplazo de archivos.
- Estrategia de autenticación/autorización, si el alcance del curso la requiere.
- Tecnologías actuales del frontend/backend y método de despliegue.

No inventar respuestas para estos puntos. Registrar evidencia, decisión y responsable.
