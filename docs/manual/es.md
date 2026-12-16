# Manual de Evermail 1.0.0

[English](en.md) · [Tecnologías y versiones](tecnologias.md) · [Índice de documentación](../README.md)

Evermail es un cliente de escritorio para Windows. Permite autorizar una cuenta, consultar Entrada, Enviados y Borradores de su proveedor, leer en HTML o texto y enviar correo nuevo en texto plano. La interfaz y los mensajes de operación están en español. El uso con Google está confirmado en el proyecto. En Microsoft personal sigue pendiente resolver el rechazo de IMAP/SMTP observado tras autorizar la cuenta. [Estado de aceptación](../pruebas/aceptacion-mvp.md)

## Primer uso

1. Instala un **JDK 21** y apunta `JAVA_HOME` a su directorio. Desde la raíz del proyecto, comprueba la JVM con el primer comando de abajo. El wrapper obtiene Gradle 8.13 y las dependencias en la primera construcción.
2. Para la vista previa con datos ficticios, ejecuta el segundo comando. Para usar tu buzón, completa en tu configuración local los valores del proveedor que uses y ejecuta el tercero. El proyecto documenta los campos en la [plantilla](../../.env.example).
3. Elige el proveedor en Evermail. Termina el consentimiento en el navegador y vuelve a la ventana. Evermail recibe el código en la dirección de retorno local, valida la identidad y guarda las credenciales cifradas. En aperturas posteriores puede restaurar la cuenta antes de consultar el buzón. [Configuración OAuth paso a paso](../desarrollo/configuracion-oauth.md)

```powershell
.\gradlew.bat --version
.\gradlew.bat run --args="--preview=main"
.\gradlew.bat run
```

| Integración | Configuración del cliente |
|---|---|
| Google | Cliente OAuth de escritorio. Completa `GOOGLE_CLIENT_ID` y `GOOGLE_CLIENT_SECRET`. People API y los permisos de lectura de contactos y otros contactos permiten obtener fotos disponibles. |
| Microsoft | Cliente público de escritorio. Completa `MICROSOFT_CLIENT_ID`. El retorno predeterminado es `http://127.0.0.1:53682/callback`. El puerto registrado debe coincidir con `MICROSOFT_REDIRECT_PORT`. |
| Imágenes externas | `IMAGE_PROXY_URL` y `IMAGE_PROXY_KEY` identifican la función HTTPS. El cuerpo en texto y los recursos incrustados admitidos se pueden leer independientemente del proxy. |

## Guía de uso

| Acción | Qué ocurre |
|---|---|
| Elegir una carpeta | Aparece primero la lista disponible en caché. En una sesión lista se actualiza con hasta 50 encabezados de esa carpeta del proveedor. **Cargar más** añade la página anterior. |
| Abrir un mensaje | Doble clic o Intro abre el lector. Aparece el encabezado y después el cuerpo. **Anterior/Siguiente** recorre solo las páginas cargadas de esa carpeta. Abrir marca visto en Evermail. La precarga conserva la marca anterior. |
| Cambiar la carga de imágenes | En **Configuración**, la carga automática está activada inicialmente. Al desactivarla, cada mensaje ofrece carga manual. Elegir texto cancela las peticiones pendientes. Volver a HTML puede reanudarlas si la opción automática está activada. La elección se conserva en `image-settings.properties`. |
| Consultar Borradores | Muestra la versión almacenada por el proveedor. Al reinspeccionar un borrador se invalida su cuerpo anterior. El editor propio de Evermail conserva su texto al cambiar de carpeta y lo pierde al cerrar la aplicación. |
| Redactar y enviar | Introduce Para, CC o CCO, asunto y texto. Las direcciones pueden separarse con comas o punto y coma. El remitente procede de la cuenta activa. Enviados consulta la carpeta IMAP del proveedor, independientemente del registro local del intento SMTP. |
| Adjuntar archivos | Arrastra uno o varios archivos desde el Explorador y suéltalos en cualquier punto del rectángulo **Adjuntos**. La zona se resalta cuando puede recibirlos. También puedes seleccionarlos con **Adjuntar**. Cada tarjeta muestra el icono y el nombre. Usa **×** para retirar un archivo o desplaza la fila para ver los demás. Cuando el correo esté listo, pulsa **Enviar**. |
| Ver fotos de remitentes | Evermail busca coincidencias exactas en contactos Google y otros contactos. Muestra iniciales si no dispone de foto. Si faltan permisos, la ventana permite volver a autorizar. |

Puedes añadir hasta **20 archivos y 15 MiB en total** por correo. Conserva los archivos en su ubicación hasta que termine el envío. PDF, Word, Excel, PowerPoint, TXT y Markdown tienen iconos propios. Los equivalentes de LibreOffice usan los iconos de Office y los comprimidos ZIP, 7z y RAR comparten uno. Los demás formatos aparecen con un icono genérico. [Envío y recuperación](../arquitectura/envio-y-recuperacion.md)

Para guardar un PDF o una imagen JPG, PNG, GIF o WebP, pulsa **Descargar** junto al nombre en el lector. Necesitas conexión y puedes descargar hasta 25 MiB por archivo. Evermail guarda el archivo en Descargas sin abrirlo y añade un número si ya existe. Comprueba el remitente antes de abrirlo. La comprobación del formato no detecta malware.

Calendario, respuesta, reenvío, edición de borradores remotos y el instalador se encuentran fuera de las funciones disponibles en esta versión. [Carpetas](../desarrollo/enviados-y-borradores.md) · [Imágenes externas](../desarrollo/configuracion-imagenes.md) · [Fotos de remitentes](../desarrollo/fotos-remitentes.md)

## Dónde está cada responsabilidad

Todos los paquetes de la tabla están bajo `com.juanpablo.evermail`. Una forma de estudiar el proyecto es seguir un caso concreto desde el gesto en la ventana hasta la operación que lo confirma. [Árbol de fuentes](../../src/main/java/com/juanpablo/evermail) · [Diagramas por paquete](../arquitectura/README.md)

| Paquete | Qué encontrarás y por dónde entrar |
|---|---|
| raíz | `App` elige ventana real o vista previa. `Launcher` delega en la aplicación JavaFX. |
| `ui` | `MailWindow` conecta eventos, FXML y estado. `MailCell` y `AvatarImage` dibujan filas y fotos. `SafeMailBody` aplica el documento preparado al WebView. |
| `presentation` | `MailPresenter` acepta acciones y descarta resultados viejos. `MailViewState` describe lo visible. `CoordinatedPresentationBackend` conecta cada solicitud con la cuenta activa. |
| `navigation` | `NavigationRules` resuelve acceso, carga, lista, lector o recuperación según la sesión. Las tres carpetas comparten la ruta de lista. |
| `application` | `ApplicationCoordinator` programa trabajos, cancela e identifica sesiones. `BackendAccess` administra el arranque y el cierre del backend de la ventana. |
| `service` | `BackendContext` reúne los servicios. `AuthService` gestiona la cuenta, `InboxService` consulta carpetas, `MailSendService` coordina SMTP y `AvatarService` obtiene fotos. Aquí están los adaptadores de red y claves. |
| `model` | `InboxCursor`, `RemoteMailId`, `MailHeader`, `MailContent` y `SendResult` representan continuaciones, identidades, contenido y resultados que cruzan capas. |
| `repository` | `MailRepository` reconcilia páginas y cuerpos. `OutboxRepository` registra intentos. `TransactionManager` protege transacciones y reservas. Aquí se aplican migraciones y política de caché. |
| `dao` | `MailDAO`, `InboxStateDAO`, `RecipientDAO` y sus equivalentes de cuenta y outbox ejecutan SQL. `MetadataCipher` protege campos privados e índices de destinatarios. |
| `config` | `EnvConfig`, `ImageSettings`, `Deadline` y `StorageBudget` resuelven credenciales de cliente, preferencias, plazos y espacio disponible. |
| `util` | `HybridMime`, `HtmlMail`, `MailCss` e `InlineImages` transforman contenido para el lector. `SecurityUtil` cifra y autentica datos locales. |
| `exception` | Las excepciones de dominio llevan un `ErrorCode`. La capa de aplicación lo traduce a un mensaje apto para la interfaz. |
| `facade` y `controller` | Adaptadores `Task` de JavaFX y el lector independiente `MailReaderPane`. La ventana principal usa `MailPresenter`. |
| `diagnostics` | Puntos de entrada para diagnosticar una cuenta, medir lecturas de correo y consultar fotos. |

Los FXML, CSS, fuentes e imágenes están en los recursos de interfaz. El SQL de creación y actualización tiene su propio directorio. [Recursos visuales](../../src/main/resources/com/juanpablo/evermail) · [Esquema y migraciones](../../src/main/resources/db)

## Tres recorridos para leer el código

**Abrir el siguiente mensaje.** `MailViewState.adjacentMail` busca el vecino en el orden visible. El presentador solicita encabezado y cuerpo mediante el adaptador. `InboxService.loadContent` consulta SQLite, reserva espacio si necesita IMAP y guarda el resultado cifrado. El adaptador prepara la primera presentación y marca visto localmente. Las imágenes llegan después en grupos. La versión de sesión y la identidad de la solicitud impiden que aparezcan imágenes de un mensaje anterior. [Secuencia de lectura](../arquitectura/lectura-y-cache.md)

**Cambiar de carpeta.** `selectFolder` cancela la lista, el lector, las imágenes y las fotos anteriores. `mailboxChanged` vacía la precarga pendiente. `ImapFolders` resuelve el atributo de uso especial o un nombre completo conocido. La identidad incluye cuenta, carpeta lógica, nombre remoto, UIDVALIDITY y UID. Ante cambio de generación, `saveMailboxPage` reconcilia exclusivamente las filas remotas de esa cuenta y carpeta. [Flujos de la ventana](../desarrollo/flujos-evermail.md)

**Recuperar un envío.** El formulario aporta un `submissionId` estable. `OutboxRepository.prepare` guarda PENDING y comprueba la igualdad del contenido ante un intento repetido. Tras autenticar SMTP, `claim` cambia a SENDING. Una aceptación persistida permite registrar el enviado y RECORDED en una transacción. Un rechazo confirmado da FAILED. Si se pierde la confirmación, el resultado es UNKNOWN. Al reiniciar se completa el registro de ACCEPTED y se convierte SENDING en UNKNOWN, sin retransmitir. [Estados y secuencia de envío](../arquitectura/envio-y-recuperacion.md)

```mermaid
flowchart TD
    enviar["Enviar un mensaje"] --> smtp["Transmisión SMTP"]
    smtp -->|Aceptado y registrado| local["Copia local vinculada al intento de envío"]
    consultar["Abrir Enviados"] --> imap["Leer por IMAP la carpeta Enviados del proveedor"]
    imap --> lista["Mostrar encabezados del proveedor por UID"]
```

## Persistencia, concurrencia y privacidad

- **Datos locales.** SQLite se ubica en `%APPDATA%\Evermail\evermail.db`. El esquema 7 incorpora el archivo cifrado de correo antiguo. Al abrir la base con esta versión se actualiza automáticamente y las versiones anteriores no podrán abrirla. Se conserva una huella cifrada de los adjuntos de cada envío. La migración estructural conserva los cuerpos cifrados. Los registros antiguos pendientes de protección de metadatos se procesan uno por uno. [Modelo ER y diccionario](../datos/diagramas/er-diagram.md)
- **Cifrado.** Una clave por cuenta en el almacén del sistema protege tokens, cuerpos, fotos y metadatos privados con AES-256-GCM. El contexto autenticado incorpora cuenta, registro y campo. La identidad de cuenta, carpetas, fechas, UID, estados e ID SMTP de outbox siguen visibles. [Persistencia y seguridad](../arquitectura/persistencia-y-seguridad.md)
- **Trabajo en segundo plano.** JavaFX aplica resultados. Un trabajador de cuenta serializa operaciones y precarga un cuerpo por turno. Otros trabajadores atienden la presentación y las fotos, con hasta tres descargas de imágenes de mensaje en paralelo. Una operación IMAP en curso puede retrasar la próxima apertura. [Sesión, concurrencia y cierre](../arquitectura/sesion-y-concurrencia.md)
- **Contenido remoto.** IMAPS usa TLS, READ_ONLY, PEEK y un filtro acotado antes del parser de Angus. El WebView recibe HTML saneado, con JavaScript desactivado y restricciones de recursos. El proxy de imágenes oculta al origen la IP del cliente. Una URL de seguimiento todavía puede identificar al destinatario. Las fotos Google se descargan de hosts permitidos sin enviarles el token. [Protecciones verificadas](../pruebas/correcciones-seguridad-2026-11-13.md)

### Cómo leer las tablas de SQLite

| Tabla | Pregunta que responde |
|---|---|
| `account` | ¿A qué identidad del proveedor pertenece esta cuenta y dónde está la referencia a su clave? |
| `inbox_state` | ¿Qué intervalo de UID se ha inspeccionado para esta cuenta, carpeta y generación? |
| `mail` | ¿Cuál es el encabezado, hay un cuerpo en caché y se identifica por UID remoto o por intento de envío local? |
| `mail_recipient` | ¿Qué destinatarios y roles corresponden al mensaje guardado? |
| `outbox_message` | ¿Cuál es el último resultado duradero de este intento de envío? |
| `outbox_recipient` | ¿Qué destinatarios se registraron para ese intento? |
| `avatar_cache` | ¿Hay una miniatura cifrada o una ausencia de foto cacheada todavía vigente para ese remitente y cuenta? |

### Ciclo de vida local

| Suceso | Efecto local |
|---|---|
| Presión de espacio | El límite de 2.000.000.000 bytes abarca instalación, runtime y datos. Las tres carpetas comparten un máximo de 100 cuerpos remotos. Primero se retiran fotos, después cuerpos regenerables. Se conservan encabezados y se protegen el seleccionado, las reservas activas y los envíos locales. |
| Cerrar y volver a abrir la ventana | Evermail conserva la cuenta, sus claves, el correo descargado, los cursores, los vistos locales, las fotos y los registros de envío. Los cuerpos regenerables siguen sujetos a los límites de caché. |
| Cerrar sesión | Se retiran los datos locales y las claves de esa cuenta, incluidos sus enviados locales. Los originales del proveedor permanecen en el buzón. |

## Verificación y diagnóstico

```powershell
.\gradlew.bat check assemble javadoc
```

`check` ejecuta la suite JUnit y `verifyMailRuntime`, que comprueba el arranque modular de las rutas de HTML/CSS y apariencia de ventana. `assemble` construye los artefactos de Gradle. Abre `build/reports/tests/test/index.html` para los resultados y `build/docs/javadoc/index.html` para buscar paquetes, clases, firmas y contratos internos. Ambos informes se regeneran desde el código. [Pruebas automatizadas](../../src/test/java/com/juanpablo/evermail)

El Javadoc abre en español. En [la portada](../../build/docs/javadoc/index.html), **Consultar tipos** abre el índice de clases e interfaces. La gráfica **Tipos por paquete** cuenta cada tipo que tiene una página propia, incluidos los tipos anidados. Selecciona el nombre o la barra de un paquete para abrir su documentación.

En **Explorar el código**, **Leer un correo** lleva a un ejemplo Java y al diagrama de apertura. **Enviar un mensaje** muestra el recorrido por SMTP, **Modelos de correo** reúne los diagramas de tipos y **Almacenamiento local** lleva al esquema de SQLite. En la clase `MailWindow` puedes desplegar una captura de la bandeja con datos de prueba. Cada figura incluye una explicación y un enlace para ampliarla.

Para ir directamente a una declaración, escribe `MailRepository` o `saveMailboxPage` en **Buscar clases o métodos**. Elige un resultado con las flechas y pulsa Intro. Con Tab puedes llegar a **Saltar al contenido**, a los enlaces y a las figuras desplegables. **English** abre la misma página en inglés y conserva el método seleccionado.

Al actualizar la referencia, conserva los comentarios Java como fuente de la edición inglesa y revisa su [catálogo de traducciones](../../tools/javadoc/api-es.tsv). Si cambia uno de los diagramas integrados, exporta de nuevo el bloque Mermaid correspondiente a [las figuras del Javadoc](../javadoc/figures) y revisa sus [etiquetas en inglés](../../tools/javadoc/figures-en.tsv). Las fuentes están en [modelo](../arquitectura/diagramas/uml-model.md), [SQLite](../datos/diagramas/er-diagram.md), [lectura](../arquitectura/lectura-y-cache.md) y [envío](../arquitectura/envio-y-recuperacion.md).

| Si necesitas investigar… | Primer punto de comprobación |
|---|---|
| Un UID aparece en dos carpetas o se invalida un cursor | `MailboxRepositoryTest` y `MailboxServiceTest` reproducen aislamiento y paginación. Ante `CURSOR_INVALID`, actualiza la carpeta para obtener un cursor vigente. |
| Un envío terminó con resultado incierto | `OutboxRestartIntegrationTest` cubre recuperación. Comprueba el buzón del proveedor antes de decidir si redactas otro envío. |
| Una imagen no aparece | Revisa la vista HTML, la preferencia y la configuración del proxy. `MailPresenterTest` y `MailHtmlLayoutTest` cubren el flujo de presentación. |
| Falla el acceso remoto | `diagnoseMail` usa cuentas guardadas, puede renovar credenciales y comprueba IMAP y autenticación SMTP. `diagnoseAvatars` consulta People API si hay cuenta Google. |
| Quieres medir recursos | `measureMailReads` mide hasta tres primeras lecturas y reaperturas, y guarda cuerpos cifrados. `measureUiMemory` mide heap con sesión simulada. Las cifras de backend y heap tienen un alcance distinto del tiempo total de pantalla y de la RAM total del proceso. |

[Pruebas de integración](../pruebas/integracion.md) · [Mediciones de lectura](../pruebas/tiempos-lectura.md) · [Mediciones de memoria](../pruebas/consumo-ram-2026-11-16.md) · [Licencia MIT](../../LICENSE)
