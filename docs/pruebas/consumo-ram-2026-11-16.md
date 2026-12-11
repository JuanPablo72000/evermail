# Revisión de RAM — 16 de noviembre de 2026

## Actualización del 10 de diciembre de 2026

`gradlew.bat --offline measureUiMemory` registra el heap de Java, el conjunto de trabajo de Windows y la memoria privada comprometida en `build/reports/memory/ui-memory.csv`. La prueba usa Java 21.0.13, una escena de 1280 × 720, 50 correos ficticios y recolección de basura previa a cada lectura. Se compararon dos procesos independientes con la misma configuración.

| Etapa | Conjunto de trabajo antes | Conjunto de trabajo después | Heap antes | Heap después |
|---|---:|---:|---:|---:|
| Pantalla de acceso | 432 MiB | 238 MiB | 128 MiB | 28 MiB |
| Bandeja con 50 correos | 472 MiB | 264 MiB | 135 MiB | 33 MiB |
| Correo en texto | 530 MiB | 275 MiB | 136 MiB | 35 MiB |
| Primer correo HTML | 554 MiB | 330 MiB | 137 MiB | 37 MiB |
| Regreso a la bandeja | 580 MiB | 329 MiB | 137 MiB | 37 MiB |

Los logos se decodifican al prepararlos para pantalla, según el tamaño del control y la escala de Windows. Los controles comparten las copias del mismo tamaño y el panel de acceso usa la misma imagen que su fondo. La vista de acceso se libera al salir de ella y el motor HTML se inicializa al abrir el primer correo con formato. El lector reutiliza el motor y limpia el documento al salir.

El conjunto de trabajo incluye páginas residentes privadas y compartidas. Las cifras dependen del estado de Windows y de lo que se haya mostrado. La prueba usa correos sin imágenes remotas y un backend simulado. La menor memoria observada corresponde a esta prueba de interfaz.

### Liberación al navegar

Evermail monta la vista correspondiente a la pantalla actual. Al salir de la bandeja conserva el borrador y los datos necesarios para restaurar la búsqueda, la selección y el desplazamiento. Al salir del lector o cambiar a texto, retira el listener de enlaces, cancela la carga del documento, limpia el motor y libera el visor HTML.

El diagnóstico extendido usa referencias débiles a las vistas descartadas, su contenido y sus visores. Después de seis aperturas HTML y regresos a la bandeja, quedaron **0 vistas y 0 visores** de los que se siguieron. El heap fue **37,41 MiB** después del primer regreso y **37,61 MiB** después del sexto. En esa ejecución el conjunto de trabajo fue **323 y 334 MiB**, respectivamente. La recolección recupera objetos Java y el total residente también depende de las bibliotecas nativas, la JVM y Windows.

Una comprobación con backend simulado observó tres hilos propios de correo, presentación y avatares al completar operaciones, cero después de 30 segundos sin trabajo y tres al ejecutar las siguientes. La conexión IMAP ociosa expira a los 30 segundos y libera sus referencias al cerrarse.

## Experimento original del 16 de noviembre de 2026

La revisión se realizó después de habilitar y verificar Enviados y Borradores. **Sí hay una oportunidad medible de reducir memoria en los recursos visuales de la interfaz.** Esta tarea deja el diagnóstico y un experimento reproducible; no cambia las imágenes ni su resolución en producción.

## Medición

Se ejecutó `gradlew.bat measureUiMemory` con Java 21.0.13, una ventana real de `MailWindow` sin mostrar, una sesión simulada sin cuenta y un backend sin acceso a red, base de datos o credenciales. Se cargan las mismas cuatro vistas que construye la aplicación. El experimento reemplaza únicamente los objetos de imagen de esa instancia de diagnóstico por imágenes decodificadas con dimensiones solicitadas de hasta 512 × 512, o 96 × 96 para el icono de Google, y comparte objetos para URLs de recurso repetidas.

| Etapa | Heap Java usado | Equivalente RGBA de imágenes en ImageView |
|---|---:|---:|
| Toolkit de JavaFX inicializado | 2,52 MiB | 0,00 MiB |
| Interfaz actual cargada | 127,67 MiB | 96,50 MiB |
| Experimento con imágenes acotadas y compartidas | 53,10 MiB | 20,88 MiB |

La diferencia observada de heap fue **74,57 MiB**, aproximadamente **58 %** en ese escenario. El equivalente RGBA se calculó como ancho × alto × 4 de objetos `Image` distintos y cubría las imágenes asignadas a los `ImageView`.

El diagnóstico solicita recolección de basura antes de medir, para reducir el efecto de objetos temporales. Su heap está configurado entre 32 y 512 MiB exclusivamente para esta tarea de Gradle. La configuración de la aplicación normal permanece intacta.

**Límites:** el heap Java no representa toda la RAM del proceso. Quedan fuera las texturas, WebKit, bibliotecas nativas, pilas y otros recursos. No se midió una sesión real con proveedores, fotos o correos complejos, ni se certificó la nitidez del experimento en todos los tamaños y escalas de Windows. Estos resultados no prueban una fuga de memoria ni prometen un ahorro idéntico en el Administrador de tareas.

## Hallazgos y prioridades

1. **Decodificar las imágenes de interfaz al tamaño necesario y compartirlas.** `FigmaImage` crea una imagen nueva a resolución completa por instancia. Varios logos tienen 2758 × 1504 píxeles, unos 15,82 MiB por superficie RGBA. El icono de Google tiene 2000 × 2000 píxeles, unos 15,26 MiB, aunque su control mide 28 × 28. Las barras laterales de bandeja y lector duplican el mismo recurso. Esta es la primera mejora a implementar; habría que elegir tamaños según el espacio visible y la escala de pantalla, evitar ampliar recursos pequeños y comprobar visualmente el resultado.

2. **Cargar vistas y WebView cuando se necesitan.** `MailWindow` conserva las vistas de acceso, carga, bandeja y lector desde su construcción; `SafeMailBody` crea el WebView antes de abrir un correo. La creación diferida puede reducir el coste inicial. Hay que medir por separado primer arranque, primera apertura de HTML y regreso a la bandeja, y conservar cancelación, aislamiento de sesión y JavaScript desactivado.

3. **Revisar el fondo de acceso.** El fondo tiene 2883 × 1623 píxeles, unos 17,85 MiB RGBA. Se usa mediante CSS y también en el panel translúcido de `LoginCard`. Su coste estático permanece en gran parte fuera del experimento de `FigmaImage`; compartirlo y ajustar su decodificación es otra posibilidad, verificando que el desenfoque y el redimensionamiento mantengan el diseño.

4. **Perfilar correos con imágenes y las actualizaciones progresivas.** `MailPresentation` mantiene el documento HTML y una representación del DOM; el lector añade el DOM de WebKit. Las imágenes en Base64 y las presentaciones parciales pueden elevar temporalmente la memoria. Una posible mejora es agrupar actualizaciones pendientes para conservar la más reciente, respetando el primer contenido visible y el descarte de resultados antiguos. No se cuantifica aquí ese ahorro.

Ya existen límites útiles: 100 cuerpos remotos en la caché de disco, 128 fotos por caché de avatares, descargas de imágenes con concurrencia y tamaño acotados, presupuesto acumulado de píxeles y consultas de encabezados que no materializan cuerpos cifrados. La precarga guarda identificadores pendientes; no conserva 100 cuerpos completos simultáneamente en una lista en RAM. Las nuevas carpetas reutilizan una sola lista visual.

El presupuesto de **2 GB** controla almacenamiento local, no RAM. Reducirlo o fijar arbitrariamente un heap pequeño no resuelve el uso de texturas y memoria nativa.

## Verificación funcional final

Comando: `gradlew.bat measureUiMemory test assemble verifyMailRuntime --no-daemon`, ejecutado con Java 21.0.13.

- **276 pruebas aprobadas**, sin fallos, errores ni omisiones.
- Compilación y arranque modular correctos.
- Capturas de Enviados y Borradores revisadas; reutilizan el diseño de Entrada.
- `git diff --check` sin errores de espacios.
- Sin cambios al `.env` original, sin envíos reales, sin instalación o publicación.
