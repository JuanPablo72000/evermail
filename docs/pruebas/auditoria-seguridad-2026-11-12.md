# Auditoría de seguridad de Evermail y su proxy — 12 de noviembre de 2026

Revisión iniciada el 12 de noviembre; informe cerrado el 13 de noviembre de 2026, hora de Ciudad de México.

**Estado posterior:** este documento conserva los hallazgos originales. La implementación y sus límites actuales se describen en [Correcciones del 13 de noviembre](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/docs/pruebas/correcciones-seguridad-2026-11-13.md); las pruebas de caracterización se actualizaron a regresiones.

## Resultado y alcance

Se encontraron defectos reproducibles de disponibilidad, límites de recursos y privacidad. No se demostró extracción remota de tokens, ejecución remota de código, inyección SQL ni acceso a redes privadas mediante el proxy en los escenarios ensayados. Esto no certifica la ausencia de otras vulnerabilidades.

Se revisaron el código de producción de Evermail —inventario de 141 archivos Java—, recursos de presentación y esquema SQL, configuración de compilación y el código local del proxy de imágenes. La revisión cubrió autenticación OAuth/OIDC, almacenamiento de claves y tokens, IMAP/SMTP, SQL, presupuesto de almacenamiento, avatares, HTML/CSS, WebView, imágenes, concurrencia y transiciones de sesión. Los casos dinámicos se concentraron en las fronteras que reciben contenido no confiable; no se probó cada combinación posible de entrada.

Evermail se encontraba en HEAD `b91ffbb55f87eed4092579ace5e27b7e41750e8e`, con modificaciones anteriores del usuario. Se conservaron. El proxy examinado está en `C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail-image-proxy`, fuera del repositorio Git de Evermail. SHA-256 de su `src/image.js`: `e7d582eeedf05132f3e77ec8f6072fce0ea5feca043cb2c332d9ca95658a8406`.

La auditoría añadió pruebas y este informe, sin corregir código de producción. No se leyó ni modificó el contenido de `.env` ni de `local.settings.json`; no se extrajeron credenciales reales, no se abrió la base del usuario y no se atacaron Gmail, Outlook ni Azure. Se utilizaron bases temporales, claves sintéticas y transportes simulados. Es una auditoría de código con pruebas adversarias locales, no una investigación de un incidente ocurrido ni una prueba de intrusión del despliegue real.

Las prioridades indican qué conviene atender primero; no son puntuaciones CVSS. Se distingue entre el defecto observado y su posible explotación en producción.

## Hallazgos

| ID | Prioridad orientativa | Hallazgo | Evidencia y límite |
| --- | --- | --- | --- |
| EM-01 | Alta, condicionada al proveedor | Desbordamiento de pila IMAP y operación pendiente | Reproducido con el parser real y el coordinador; entrega de esa estructura por Gmail/Outlook no verificada. |
| EM-02 | Alta para límites de imágenes | El límite de GIF ignora dimensiones de fotogramas posteriores y del lienzo | GIF que supera el límite aceptado; no se provocó caída del visor. |
| EM-03 | Media | Presupuesto de imágenes comprimidas sin presupuesto de píxeles acumulados | Acepta 24 imágenes de 2800×2800; consumo RGBA potencial, no medición del proceso. |
| EM-04 | Media | Listar encabezados también carga los cuerpos cifrados | Tres mensajes materializan más de cuatro millones de caracteres innecesarios. |
| EM-05 | Media | Asuntos, composición y destinatarios sin límites propios suficientes | Se aceptan asunto de 256 KiB, texto de 2 MiB y 2.000 destinatarios. |
| EM-06 | Media, acceso local | Metadatos y destinatarios CCO sin cifrar | Recuperados directamente de una base temporal. |
| EM-07 | Baja, acceso local | ImageIO crea caché temporal sin cifrado de aplicación | Creación observada; borrado normal también verificado. |
| EM-08 | Alta como mantenimiento preventivo | Motor JavaFX/WebKit atrasado en parches | Versión comprobada; no se demostró explotación de una CVE. |
| PX-01 | Media, condicionada al despliegue | Sin límite de concurrencia/cuota en el código del proxy | Doce solicitudes simultáneas llegan al transporte simulado; límites de Azure desconocidos. |
| PX-02 | Media, condicionada al despliegue | Límite de entrada y plazo no cubren todas las fases | Temporizador empieza después de leer el JSON; protección previa del host no comprobada. |
| PX-03 | Baja, defensa incompleta | El proxy identifica imágenes solamente por su firma inicial | Ocho bytes se devuelven como PNG; el cliente mantiene validación adicional. |
| PR-01 | Media, privacidad | Carga automática permite seguimiento con URL única | Confirmado por flujo de código; ocultar IP no elimina ese identificador. |

### EM-01 — BODYSTRUCTURE recursivo puede dejar una operación sin completar

`MailSessionProvider` solicita `CONTENT_INFO` antes de ejecutar los límites de `HybridMime`. Angus interpreta `BODYSTRUCTURE` recursivamente durante esa primera fase. Una respuesta sintética con 20.000 niveles y menos de 1 MiB produce `StackOverflowError` en el parser real incluido en la aplicación.

El coordinador captura `Exception`, pero ese error no pertenece a esa jerarquía. La eliminación de la operación pendiente y la terminación de su futuro quedan fuera de un bloque de limpieza garantizada. La prueba confirma que la operación queda sin resolver incluso después de que un trabajador de reemplazo procese otra solicitud. Puede dejar la interfaz esperando y afectar la cola o la precarga; no significa que todos los hilos de la aplicación hayan dejado de funcionar.

El alcance remoto depende de que el servidor IMAP entregue una estructura suficientemente anidada. No se comprobó si Gmail u Outlook rechazan, normalizan o limitan un correo así. La precarga de cuerpos hace que, si esa entrada llega al parser, no necesariamente requiera abrir manualmente el mensaje.

Código: [MailSessionProvider.java:309](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/java/com/juanpablo/evermail/service/MailSessionProvider.java:309), [ApplicationCoordinator.java:283](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/java/com/juanpablo/evermail/application/ApplicationCoordinator.java:283).

Pruebas: `findingImapBodystructureOverflowsBeforeApplicationMimeLimitsRun` y `findingParserErrorLeavesCoordinatorOperationUncompleted`.

### EM-02 — GIF con fotogramas grandes supera el validador

`InlineImages` toma ancho y alto del fotograma cero y multiplica esas dimensiones por el número de fotogramas. No verifica las dimensiones de cada fotograma ni del lienzo lógico del GIF.

Se construyó un GIF con primer fotograma de 1×1, segundo de 3000×3000 y lienzo de 3000×3000. Pesa menos de 512 KiB y pasa la validación, aunque el segundo fotograma tiene 9.000.000 de píxeles y excede el máximo declarado de 8.000.000. Puede llegar como imagen incrustada o descargada por el proxy. Esto demuestra el bypass del límite; no demuestra por sí solo ejecución de código ni un consumo concreto del decodificador WebKit.

Código: [InlineImages.java:23](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/java/com/juanpablo/evermail/util/InlineImages.java:23). Prueba: `findingGifChecksFirstFrameButAcceptsOversizedLaterFrame`.

### EM-03 — El tamaño comprimido no limita la memoria al renderizar

El presupuesto agregado cuenta bytes comprimidos representados como Base64. Cada imagen también tiene un límite de dimensiones, pero falta un límite agregado de píxeles. La prueba entrega 24 PNG distintos y válidos de 2800×2800: el PNG base ocupa 1.032 bytes y cada variante añade un pequeño marcador. Todos se conservan en el HTML saneado.

Si se decodifican simultáneamente a cuatro bytes por píxel, sus superficies suman **752.640.000 bytes**, antes de otras copias, texturas y estructuras. Es un cálculo de capacidad admitida, no una medición de RAM ni un `OutOfMemoryError` observado. El renderizador puede diferir cargas o gestionar sus propias cachés. El presupuesto de 2 GB de almacenamiento no equivale a un límite de memoria del proceso.

Código: [MailPresentationService.java:79](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/java/com/juanpablo/evermail/service/MailPresentationService.java:79), [HtmlMail.java:123](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/java/com/juanpablo/evermail/util/HtmlMail.java:123). Prueba: `findingCompressedImageBudgetAllowsLargeAggregateDecodedSize`.

### EM-04 — La consulta de bandeja materializa cuerpos innecesariamente

`MailDAO.page` ejecuta `SELECT *` y su mapeador obtiene `body_cipher` completo. `MailRepository.readInbox` usa después únicamente los encabezados. La paginación puede traer hasta 51 filas, incluyendo sus cuerpos cifrados y las imágenes incrustadas contenidas en ellos.

Con tres mensajes sintéticos de 1 MiB de texto cada uno, la prueba materializa **4.194.717 caracteres** de cuerpos cifrados para la consulta de encabezados. El problema escala con contenido ya descargado y puede aumentar pausas y presión de memoria al actualizar la bandeja. No se demostró agotamiento de memoria. No es una inyección SQL: es una lectura excesiva de datos legítimos.

Código: [MailDAO.java:39](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/java/com/juanpablo/evermail/dao/MailDAO.java:39), [MailRepository.java:46](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/java/com/juanpablo/evermail/repository/MailRepository.java:46). Prueba: `findingInboxHeaderQueryMaterializesEveryEncryptedBodyInThePage`.

### EM-05 — Campos y colecciones grandes se aceptan antes de proteger recursos

La validación de composición no impone máximos propios de asunto, cuerpo y cantidad de destinatarios. Se aceptaron 256 KiB de asunto, 2 MiB de texto y 2.000 destinatarios. También se guardó y recuperó un encabezado remoto con ese asunto y esa colección de destinatarios.

Hay límites de cuerpo MIME recibido y presupuesto de disco, pero no protegen todas las asignaciones previas ni el renderizado de encabezados. `MailSessionProvider` obtiene los metadatos remotos antes de persistirlos. Un límite del proveedor puede reducir el alcance remoto; la prueba alimenta los modelos directamente y no acredita que un correo de ese tamaño atraviese Gmail/Outlook. En composición, pegar contenido enorme es una entrada local. Se clasifica como falta de límites y riesgo de disponibilidad, no como acceso arbitrario a SQL.

Código: [ComposeService.java:8](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/java/com/juanpablo/evermail/service/ComposeService.java:8), [MailSessionProvider.java:291](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/java/com/juanpablo/evermail/service/MailSessionProvider.java:291). Prueba: `findingLargeSubjectsAndRecipientCollectionsAreAccepted`.

### EM-06 — Asuntos y CCO se pueden leer de la base sin la clave

El cifrado se aplica a cuerpos, tokens y fotos almacenadas, no a toda SQLite. Asuntos, identidades, remitentes y destinatarios están en columnas de texto. La prueba encuentra literalmente un asunto y un destinatario CCO sintéticos en los bytes de `test.db`, mientras que el cuerpo sintético no aparece en claro.

Una copia legible de la base revela esos metadatos sin recuperar la clave del sistema operativo. Hace falta acceso al archivo: no se demostró una vía para descargarlo desde un correo o desde el proxy. El resultado no significa que CCO se revele a los otros destinatarios durante el envío; la exposición comprobada es local.

Código: [schema.sql:45](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/resources/db/schema.sql:45), tablas `mail`, `mail_recipient` y `outbox_recipient`. Prueba: `findingMetadataIncludingBccIsReadableWithoutDecryptingBodies`.

### EM-07 — La validación de imágenes utiliza archivos temporales

`ImageIO.createImageInputStream` recibe los bytes sin cifrar. Java permite caché en disco por defecto y el código no la deshabilita. La prueba, con un directorio temporal aislado y caché habilitada, observa la creación de un archivo `imageio...` durante la validación. También verifica su eliminación al cerrar normalmente. El comportamiento predeterminado está documentado por [Java ImageIO](https://docs.oracle.com/en/java/javase/21/docs/api/java.desktop/javax/imageio/ImageIO.html#setUseCache(boolean)).

Existe una ventana de exposición local de los bytes cacheados de la imagen. No se capturaron secretos reales, no se midió la cantidad exacta de imagen escrita y no se comprobó persistencia después de una terminación forzada. No implica exposición temporal de los tokens.

Código: [InlineImages.java:15](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/java/com/juanpablo/evermail/util/InlineImages.java:15). Prueba: `findingImageValidationCreatesPlaintextTemporaryCache`.

### EM-08 — JavaFX/WebKit carece de actualizaciones posteriores

La compilación fija JavaFX **21.0.6**. Las notas oficiales enumeran versiones posteriores hasta 21.0.13 y correcciones de seguridad en WebView, gráficos y carga de recursos. Esto confirma una deuda de mantenimiento relevante para un lector de contenido externo. No demuestra que cada corrección afecte una ruta alcanzable de Evermail. [Notas oficiales de OpenJFX 21](https://gluonhq.com/products/javafx/openjfx-21-release-notes/).

JavaScript desactivado, CSP y sanitización reducen la superficie, pero siguen procesándose HTML, CSS e imágenes con código nativo. No se ejecutó un exploit de WebKit ni se atribuye una CVE específica sin prueba de alcanzabilidad.

SQLite JDBC está fijado en 3.47.1.0. También merece revisión de actualización, pero no se clasifica aquí como explotación remota demostrada: los problemas documentados por SQLite suelen exigir SQL arbitrario o una base manipulada, condiciones que no se consiguieron mediante los campos del correo. [Análisis oficial de SQLite](https://www.sqlite.org/cves.html).

Código: [build.gradle.kts:36](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/build.gradle.kts:36), líneas 49 y 52 para Angus y SQLite.

### PX-01 — El código no limita concurrencia ni consumo por cliente

El handler inicia una descarga por petición sin semáforo, cuota por identidad o rate limit propio. Doce llamadas simultáneas al handler real alcanzaron doce operaciones HTTPS simuladas. El grupo de tres trabajadores del cliente de escritorio no limita otros clientes ni varias instancias de Evermail.

El proxy declara `authLevel: "function"`: un atacante normalmente necesitaría una clave válida para llegar al handler en Azure. No se probó un bypass de esa autenticación. El `host.json` local contiene un plazo de 15 segundos, pero no un límite de cuatro solicitudes. Ese límite podría estar configurado fuera del repositorio, en Azure o en un servicio frontal; no se inspeccionó. El riesgo de saturación/coste es condicionado, no una caída de Azure observada.

Código: [image.js:209](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail-image-proxy/src/image.js:209). Prueba: `finding: application has no four-request concurrency ceiling`.

### PX-02 — La entrada queda fuera del plazo de descarga

El temporizador de ocho segundos se crea después de `await readInput(request)`. Una entrada simulada que mantiene abierto el flujo deja el handler esperando sin ese temporizador. No se afirma una espera infinita en producción: `host.json` declara un límite de función de 15 segundos y la plataforma puede imponer otros límites.

El máximo de 8 KiB se comprueba dentro del handler. El código no habilita `app.setup({ enableHttpStream: true })`, por lo que no debe asumirse que ese máximo evita el almacenamiento previo del cuerpo por el host/worker. Microsoft documenta la activación explícita de streaming y un máximo de cuerpo predeterminado de aproximadamente 100 MB; no se verificó el valor efectivo del despliegue. La exposición previa al handler es una inferencia de arquitectura, no una medición de memoria en Azure. [Referencia de Azure Functions para Node.js](https://learn.microsoft.com/en-us/azure/azure-functions/functions-reference-node#http-streams).

Código: [image.js:172](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail-image-proxy/src/image.js:172) y línea 221. Prueba: `finding: download deadline starts only after input body completes`.

### PX-03 — La firma de un archivo no demuestra que sea una imagen válida

El proxy devuelve HTTP 200 y `image/png` para un cuerpo formado solamente por la firma PNG de ocho bytes. La identificación tampoco valida dimensiones, fotogramas o contenido completo. Está comprobado el contrato débil de validación del proxy, no una ejecución de código.

Evermail aplica una segunda validación con ImageIO, por lo que este resultado no demuestra que esos ocho bytes se muestren o ejecuten en el visor. Los límites de bytes del proxy sí funcionan en las pruebas. La debilidad cobra más importancia junto con los límites incompletos del cliente descritos en EM-02 y EM-03.

Código: [image.js:72](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail-image-proxy/src/image.js:72). Prueba: `finding: signature-only validation accepts an eight-byte non-image`.

### PR-01 — El proxy oculta la IP, pero no evita identificar una descarga

Al recibir el cuerpo, `MailPresenter` solicita automáticamente las imágenes. Cambiar a modo texto no cancela por sí mismo esas solicitudes. Una URL como `https://remitente.example/pixel?id=destinatario-unico` llega al servidor de imágenes a través del proxy conservando su identificador.

Ese servidor ve la IP de salida del proxy, no la del usuario, y el código revisado no reenvía `X-Forwarded-For`, cookies ni credenciales del usuario al origen. Sin embargo, el remitente ya puede asociar la URL con el destinatario y registrar cuándo se solicitó. Es una señal de descarga, no prueba inequívoca de lectura humana. El proxy, como intermediario, sí recibe la conexión del cliente y la URL pedida; no se auditaron los registros de la infraestructura.

No es una nueva técnica de robo de contraseñas. Es una limitación de privacidad del diseño actual y también puede aplicarse a imágenes grandes o fondos, no solamente a píxeles de 1×1.

Código: [MailPresenter.java:237](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/main/java/com/juanpablo/evermail/presentation/MailPresenter.java:237), línea 272 para modo texto; [image.js:117](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail-image-proxy/src/image.js:117). Evidencia: revisión del flujo y prueba `Pins checked IP and forwards neither credentials nor client IP`.

## Contraseñas, tokens y base de datos

**Contraseña de Gmail/Outlook:** el flujo revisado usa autorización OAuth en el navegador y no almacena la contraseña de acceso al proveedor. El método `getPassword` del almacén del sistema recupera material criptográfico de Evermail; su nombre no significa que se esté guardando la contraseña de Gmail.

**Tokens guardados:** access token y refresh token se cifran con AES-GCM y contexto autenticado por cuenta, registro y campo. Con credenciales sintéticas, no apareció el access token en los bytes de SQLite. Intercambiar el ciphertext del refresh token por el del access token, cambiar cuenta/registro o alterar el ciphertext produjo error de autenticación. No se encontró una ruta desde las imágenes para leer estos valores.

**Atacante local bajo el mismo usuario:** el almacén de credenciales del sistema no es un aislamiento entre todas las aplicaciones del mismo usuario. Un proceso que ya tenga acceso suficiente a su sesión, su base y sus credenciales puede intentar recuperar la clave o leer la memoria de Evermail. Windows vincula `CredRead` con el conjunto de credenciales de la sesión del token actual. Es un límite del modelo de protección, no una extracción efectuada en esta auditoría. [Documentación de Microsoft CredRead](https://learn.microsoft.com/en-us/windows/win32/api/wincred/nf-wincred-credreada).

**SQL:** las consultas revisadas usan parámetros para los datos de entrada. Cadenas con comillas, `DROP TABLE` y condiciones `OR 1=1` permanecieron como datos, no borraron tablas y no seleccionaron otras identidades. No se demostró inyección SQL. EM-04 y EM-05 muestran que la parametrización no elimina los problemas de volumen de datos.

**Configuración y memoria:** no se inspeccionaron secretos reales en `.env`. Un secreto compartido del proxy instalado en un cliente de escritorio no puede considerarse secreto frente al propietario de ese equipo; eso importa para PX-01 al distribuir la aplicación. OAuth necesita tokens en memoria durante su uso. No se hicieron volcados de memoria ni se ensayó malware local. Las respuestas de token/JWKS se consumen como texto sin un máximo explícito de bytes; los destinos están fijados a los proveedores y no se demostró control por un remitente. Se registra como endurecimiento pendiente, sin elevarlo a explotación remota confirmada.

## Controles que resistieron las pruebas

- SQL parametrizado, rechazo de inyección CRLF en asunto/dirección y autenticación del cifrado AES-GCM.
- Rechazo de identidades OIDC con algoritmo incorrecto, emisor incorrecto, correo no verificado, `nbf` futuro, audiencias/`azp` incoherentes, clave desconocida y tokens malformados o sobredimensionados. Se incluye un token correctamente firmado como control positivo.
- Eliminación de elementos/atributos activos en HTML: scripts, iframe, SVG/MathML, formularios, `srcset`, manejadores de eventos y recursos directos de la muestra. Una muestra de 12.000 niveles HTML no produjo desbordamiento. No es fuzzing exhaustivo.
- Rechazo del cuerpo MIME de texto que supera el límite de 1 MiB.
- Proxy: rechazo de destinos privados, loopback, link-local/metadatos de Azure, respuestas DNS mixtas, esquemas/puertos no permitidos y redirecciones; conexión fijada a la IP validada. También rechaza cuerpos de imagen superiores a 2 MiB y contenido HTTP comprimido.
- El proxy crea sus propias cabeceras hacia el servidor de imágenes y no copia los tokens, cookies, clave de función o IP declarada del cliente. La prueba de `authLevel` solo verifica la declaración; la autenticación real la realiza Azure y no se ejecutó en el harness.

## Reproducción y resultados

Pruebas nuevas:

- [SecurityAuditTest.java](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/test/java/com/juanpablo/evermail/security/SecurityAuditTest.java): 15 casos de SQL, cifrado, metadatos, límites, HTML, imágenes e IMAP/coordinación.
- [OidcSecurityAuditTest.java](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/test/java/com/juanpablo/evermail/security/OidcSecurityAuditTest.java): 7 casos de validación de identidad, incluido control positivo.
- [proxy-audit.cjs](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/src/test/security/proxy-audit.cjs): 29 casos sobre el handler real, con DNS/HTTPS y reloj simulados. Requiere las dependencias ya instaladas del proxy hermano; `EVERMAIL_PROXY_SOURCE` permite indicar otra ubicación de `image.js`.

Los casos cuyo nombre empieza por `finding` pasan cuando reproducen la debilidad actual. **Que estén verdes no significa que el defecto esté corregido.** Al corregirlo habrá que convertir esas expectativas en pruebas de rechazo o recuperación segura.

Desde la raíz de Evermail, con Java 21 configurado:

```powershell
./gradlew.bat test assemble verifyMailRuntime --no-daemon
node --test --test-reporter=tap src/test/security/proxy-audit.cjs
```

No se utilizó `.env` para configurar las nuevas pruebas. La comprobación modular valida el arranque de HTML/CSS y de la apariencia nativa sin cuentas reales. No se generó un ejecutable ni instalador.

Resultados comprobados en los XML finales de JUnit: **245 pruebas Java, 0 fallos, 0 errores y 0 omitidas**, incluidas las 22 pruebas nuevas de esta auditoría. El proxy registra **29 pruebas, 29 aprobadas y 0 fallos**. En total se añadieron 51 casos de prueba. Las tareas `assemble` y `verifyMailRuntime` también completaron correctamente durante la revisión. La compilación avisa de funcionalidades de Gradle obsoletas para Gradle 9; no fue un fallo de ejecución.

El [informe HTML de JUnit](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/build/reports/tests/test/index.html) y la [salida TAP del proxy](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/build/security-audit/proxy-audit.tap) contienen los resultados de ejecución. Son artefactos regenerables dentro de `build`.

## Límites que siguen abiertos

No se verificaron IAM, red, secretos, registros, rate limits ni concurrencia efectiva de Azure; tampoco una instalación distribuida ni un atacante bajo otro usuario de Windows. No hubo entrega de correos maliciosos a proveedores reales, pruebas destructivas de RAM/disco, explotación nativa de WebKit, ni análisis exhaustivo de todas las dependencias transitivas. La revisión del código local del proxy no acredita que sea idéntico al desplegado.

El orden razonable de atención es contener EM-01, revisar los límites de imágenes EM-02/EM-03 y actualizar el motor de renderizado; después reducir materialización y tamaños de campos, definir el alcance del cifrado local y verificar los límites efectivos del proxy. Son prioridades propuestas, no cambios implementados ni una autorización nueva.
