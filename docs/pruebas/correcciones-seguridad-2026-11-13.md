# Correcciones de seguridad y recursos — 13 de noviembre de 2026

Esta entrega implementa las correcciones derivadas de la auditoría del 12 de noviembre. Los cambios están en el código local de Evermail y en el proyecto hermano `evermail-image-proxy`. No se publicó una nueva versión en Azure, no se generó un ejecutable y no se modificaron `.env` ni `local.settings.json`.

**Cambio posterior solicitado por el usuario:** se restauró la descarga automática de imágenes por defecto y se añadió una ventana de Configuración para desactivarla de forma persistente. Las referencias al bloqueo predeterminado y sus pruebas en este informe describen la entrega inicial de seguridad. El comportamiento vigente se detalla en [Configuración de imágenes externas](../desarrollo/configuracion-imagenes.md); se mantienen las demás protecciones del cliente y del proxy.

## Cambios y alcance por hallazgo

| Hallazgo | Corrección aplicada | Alcance pendiente o límite |
| --- | --- | --- |
| EM-01: pila IMAP y operación pendiente | Un filtro del flujo TLS limita cada respuesta a 1 MiB, 64 niveles de listas y 4.096 listas; verifica el tamaño declarado de literales antes de que Angus los reserve. Respeta cadenas entre comillas y contenido literal. El coordinador termina la operación si un parser produce `StackOverflowError`; la sesión IMAP afectada deja de reutilizarse. | Angus sigue siendo recursivo si se invoca directamente sin el filtro. La protección se instala en las conexiones IMAPS de Evermail. No se ensayaron cuentas reales. |
| EM-02: GIF | Se comprueban todos los fotogramas, el lienzo lógico y los desplazamientos; cada fotograma debe caber en el lienzo. Se valida la decodificación bajo los límites antes de aceptar los bytes. | Un archivo inválido o demasiado complejo se omite. Las imágenes externas procesadas por el proxy se convierten a imágenes estáticas. |
| EM-03: memoria de imágenes | Presupuesto acumulado de 16.777.216 píxeles por documento, compartido entre imágenes y fondos, además de los límites comprimidos existentes. | Equivale a 64 MiB de superficies RGBA; no es un límite de la RAM total del proceso. WebView, decodificadores, texturas y copias tienen gastos adicionales. |
| EM-04: consultas de bandeja | Las consultas de encabezados y búsqueda por UID seleccionan metadatos y disponibilidad del cuerpo; no materializan `body_cipher`. La reconciliación de mensajes retirados usa SQL parametrizado sin cargar toda la franja en Java. | Abrir el cuerpo sí requiere leerlo y descifrarlo. |
| EM-05: entradas grandes | Asunto: 4.096 caracteres; cuerpo enviado: 1 MiB UTF-8; destinatarios: 500; nombres: 1.024 caracteres. Se limita también el pegado en los controles y la separación de direcciones. Las páginas guardadas admiten hasta 100 encabezados; la interfaz sigue paginando de 50 en 50. | Los encabezados remotos de presentación se recortan; colecciones excesivas se rechazan. La barrera IMAP limita también la respuesta antes de interpretar campos. |
| EM-06: metadatos legibles | Asuntos, remitentes y Message-ID de bandeja, asuntos de enviados y direcciones/nombres de destinatarios —incluido CCO— se cifran con AES-GCM. Los índices de destinatarios usan HMAC por cuenta y mensaje. Se migra el contenido anterior por registros, conservando cuerpos y estados. | No es cifrado de toda SQLite: identidad de la cuenta, fechas, estados, relaciones y otros metadatos operativos siguen visibles. No transforma copias de seguridad o tablas históricas `legacy_*`. |
| EM-07: temporales de imágenes | La validación usa `MemoryCacheImageInputStream`, incluso cuando la opción global de ImageIO permite disco. | No se promete eliminar restos históricos, copias del sistema o archivos creados por versiones anteriores. |
| EM-08: dependencias | JavaFX pasa a 21.0.13 y SQLite JDBC a 3.54.1.0. El proxy añade sharp 0.35.5, fijado con su lockfile. | Actualizar dependencias reduce exposición conocida; no constituye una prueba de ausencia de vulnerabilidades. |
| PX-01: saturación | Máximo de cuatro trabajos activos por trabajador del proxy y un límite de solicitudes con ráfaga de 24 y reposición equivalente a 120/minuto. Se añaden límites HTTP en `host.json`. Los excesos reciben 429. | La cuota en memoria es por trabajador y se reinicia con él; no es una cuota global entre instancias. Esa política requiere configuración compartida en Azure si se escala horizontalmente. |
| PX-02: entrada fuera del plazo | Streaming HTTP activado. El plazo de ocho segundos comienza antes de leer el JSON y cancela su flujo. La plaza sigue ocupada hasta que termina el trabajo real, aunque ya se haya respondido por timeout. | El tamaño máximo previo al handler debe configurarse en Azure según `.env.example`. No se verificó el despliegue activo. |
| PX-03: firma falsa | El proxy decodifica con sharp y vuelve a generar PNG/JPEG, sin reenviar los bytes originales ni sus metadatos. Limita entrada/salida a 512 KiB, dimensiones y complejidad; reduce imágenes externas a un máximo de 2048×2048 sin ampliarlas. | Los GIF externos se muestran como imagen estática; un recurso que no quepa puede omitirse. |
| PR-01: seguimiento automático | Las imágenes externas se bloquean al abrir el correo. El botón «Cargar imágenes externas» permite solicitarlas por decisión explícita para ese mensaje. Cambiar entre texto y formato no autoriza descargas; pasar a texto cancela las pendientes. | Si se autoriza la descarga, la URL aún puede identificar al destinatario. El proxy oculta su IP al origen, pero no elimina identificadores de seguimiento. |

Además, las respuestas OAuth se limitan mientras se reciben: 256 KiB para intercambio de tokens y 1 MiB para JSON de identidad/JWKS. Se conservan TLS, verificación de identidad del servidor, CSP, JavaScript desactivado, SQL parametrizado y aislamiento de sesiones.

Las versiones se comprobaron contra las [notas de JavaFX](https://gluonhq.com/products/javafx/openjfx-21-release-notes/) y la [publicación de SQLite JDBC 3.54.1.0](https://github.com/xerial/sqlite-jdbc/releases/tag/3.54.1.0); sharp 0.35.5 se verificó mediante el registro npm y se instaló desde el lockfile.

## Migración y conservación

El esquema pasa a la versión 4. Los registros antiguos se identifican mediante `metadata_version`; cada mensaje se cifra y marca en una sola transacción. La migración puede reanudarse tras un error o al agotar el plazo. Una clave ausente produce un error y conserva el registro original; no se borran enviados para completar la conversión. Los índices parciales evitan recorrer repetidamente todos los registros ya migrados.

Se mantiene la reserva de espacio y el presupuesto total de 2.000.000.000 bytes. SQLite usa `secure_delete=ON` para limpiar contenido de celdas retiradas y una caché de páginas de unos 4 MiB. Esto no garantiza borrado físico de SSD, instantáneas, copias de seguridad o archivos históricos.

La política de cierre existente continúa: durante esta etapa de pruebas se limpia la bandeja local al cerrar; se conservan cuenta, claves y enviados. No se implementó la persistencia futura de la versión `.exe`.

El cifrado no protege contra un proceso malicioso que ya tenga acceso suficiente a la misma sesión de Windows y a sus claves o memoria. No se extrajeron credenciales reales ni se cambió el modelo de autenticación.

## Optimización comprobada

| Caso sintético | Antes | Después |
| --- | --- | --- |
| Consultar encabezados de tres correos con cuerpos de 1 MiB | 4.194.717 caracteres de cuerpos cifrados materializados | 0 caracteres de cuerpos materializados; se conserva el indicador de disponibilidad |
| Documento con 24 PNG distintos de 2800×2800 | Admitía 24; superficies RGBA potenciales de 752.640.000 bytes | Admite 2; superficies RGBA potenciales de 62.720.000 bytes |
| Abrir correo con recursos externos | Solicitudes automáticas | Ninguna hasta autorizar las imágenes |

Estas cifras describen las entradas y estructuras de la prueba, no una medición de la RAM total ni de tiempos con Gmail/Outlook. La validación de imágenes conserva una caché acotada de 64 hashes y dimensiones, sin guardar imágenes ni identidades, para evitar decodificaciones repetidas en actualizaciones de presentación. No se añadieron trabajadores a la aplicación.

## Verificación

Las antiguas pruebas de caracterización se convirtieron en pruebas de rechazo, límites o recuperación. Se añadieron casos de respuesta IMAP profunda, literales gigantes, fragmentación del flujo, cadenas/literales opacos, preservación de TLS, migración de encabezados y enviados, falta de clave, autenticación del cifrado y respuestas HTTP fragmentadas. Las pruebas de presentación comprueban que no se solicitan imágenes automáticamente y que los resultados cancelados o de otra sesión se descartan.

Comandos, desde Evermail y con Java 21:

```powershell
./gradlew.bat test assemble verifyMailRuntime --no-daemon
node --test src/test/security/proxy-audit.cjs
```

Resultado final: **258 pruebas Java y 31 pruebas del proxy aprobadas**, sin fallos, errores ni pruebas omitidas. `test assemble verifyMailRuntime` terminó con `BUILD SUCCESSFUL` usando Java 21; se verificó también el arranque modular con las dependencias actualizadas. Gradle conserva un aviso de APIs obsoletas para una futura actualización a Gradle 9, sin afectar esta ejecución.

Evidencia local: [informe JUnit](../../build/reports/tests/test/index.html) y [salida TAP del proxy](../../build/security-audit/proxy-hardening.tap). Las pruebas del proxy cargan el código del proyecto hermano y su decodificador real; simulan DNS, HTTPS y tiempo. No realizan peticiones de ataque a Azure ni a servidores de terceros. Estas verificaciones no sustituyen una prueba con proveedores reales ni una revisión del servicio desplegado.

## Activación del proxy actualizado

El código y las dependencias locales del proxy ya se actualizaron. Para que el servicio activo utilice estas defensas, falta publicar esa versión y aplicar al recurso de Azure las opciones documentadas en su [.env.example](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail-image-proxy/.env.example). El [.env.example de Evermail](C:/Users/juanp/OneDrive/Escritorio/Proyectos/evermail/.env.example) también remite a esa configuración. No hace falta cambiar las credenciales existentes del `.env` del cliente para estas correcciones.

sharp incluye componentes nativos: en un despliegue Linux deben instalarse las dependencias del lockfile en Linux, mediante la construcción del despliegue o un entorno compatible. No se deben reutilizar los binarios de `node_modules` instalados en Windows. Se conservan las claves de función y el nivel de autenticación `function`; no se debilita la autenticación para facilitar la publicación.

No se verificaron los límites efectivos, el número de instancias, el registro de solicitudes ni las políticas de acceso del recurso Azure. La protección global contra abuso y la confidencialidad de esos registros requieren verificar la infraestructura, además del código.
