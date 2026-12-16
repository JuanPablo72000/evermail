# Evermail

Evermail es un cliente de correo de escritorio para Windows. Permite consultar tu buzón, leer correo descargado sin conexión y redactar y enviar mensajes de texto plano. Utiliza JavaFX, OAuth 2.0, IMAP y SMTP.

## Instalar en Windows

Evermail 1.0.2 está en pruebas como instalador para Windows 10 y 11 de 64 bits en equipos x64. El archivo generado está en `instaladores/` dentro del proyecto. [Abrir el instalador local de Evermail](instaladores/Evermail-1.0.2-windows-x64.exe)

1. Abre `Evermail-1.0.2-windows-x64.exe` y pulsa **Siguiente**.
2. Acepta la carpeta propuesta o elige una carpeta de instalación. Pulsa **Instalar**.
3. Deja seleccionada la opción **Abrir Evermail** y pulsa **Finalizar**. Después podrás abrirlo desde el menú Inicio.

El asistente instala Evermail para tu usuario de Windows e incluye Java 21, JavaFX y las demás dependencias. Puede completarse sin Internet ni permisos de administrador. El binario generado localmente carece de firma de código y Windows puede mostrar un aviso de SmartScreen. El archivo de `instaladores/` es un artefacto local de compilación.

### Primera apertura

Elige tu proveedor y autoriza el acceso en el navegador. El instalador público 1.0.2 usa OAuth con PKCE y una sesión temporal para las imágenes externas. No necesitas preparar un archivo de configuración. Antes de distribuirlo, comprueba el acceso y la renovación de ambos proveedores y publica las rutas de sesión del proxy en Azure. El primer arranque actualiza la base al esquema 7, incompatible con Evermail 1.0.1. [Configuración de la instalación](docs/desarrollo/configuracion-oauth.md#aplicación-instalada-en-windows)

### Actualizar o reinstalar

Cierra Evermail, abre el instalador de la versión que quieras instalar y sigue el asistente. Si encuentra una instalación previa, propone su misma carpeta. Los datos están en el perfil de Windows y se conservan al actualizar. Una reinstalación con el mismo usuario de Windows recupera la cuenta y la caché conservadas junto con sus claves. Si el proveedor solicita renovar el acceso, elige **Volver a autorizar**.

### Desinstalar

Abre **Desinstalar Evermail** en el menú Inicio o abre Evermail en **Configuración → Aplicaciones → Aplicaciones instaladas** para desinstalarlo. Cierra la ventana de Evermail antes de continuar.

- **Desinstalar solo Evermail y conservar mis datos locales** guarda la cuenta, el correo descargado, las preferencias, la configuración y las claves para reinstalar con el mismo usuario. Es la opción predeterminada.
- **Desinstalar Evermail y eliminar mis datos locales** también elimina la base de datos, las preferencias, la configuración cifrada, el `.env` del perfil anterior si existe y las claves asociadas. El correo original permanece en el proveedor.

La desinstalación silenciosa conserva los datos. Para solicitar su borrado explícito en modo silencioso, ejecuta el desinstalador con `/VERYSILENT /PURGELOCALDATA`.

## Qué puedes hacer

- Autorizar Google o Microsoft mediante el navegador. Gmail está confirmado en uso real. Las cuentas personales de Microsoft siguen en diagnóstico por rechazos de acceso en IMAP y SMTP.
- Consultar **Bandeja de Entrada**, **Enviados** y **Borradores** del proveedor. Cada carpeta muestra hasta 50 mensajes inicialmente y permite cargar otros 50. Usa **Anterior** y **Siguiente** para recorrer los mensajes cargados.
- La próxima actualización añade búsqueda por asunto, remitente y destinatario en la carpeta activa, incluida la copia local cuando no hay conexión.
- Leer correo en HTML saneado o texto plano. Cambia la carga automática de imágenes externas en **Configuración** o cárgalas manualmente por mensaje. Google puede mostrar fotos de remitentes que estén disponibles en tus contactos y cuya consulta hayas autorizado.
- Redactar mensajes de texto plano con adjuntos y consultar el resultado del envío. Arrastra archivos desde el Explorador a cualquier punto del rectángulo **Adjuntos** o elígelos con **Adjuntar**. Puedes añadir hasta 20 archivos y 15 MiB en total por correo. Evermail recupera los intentos interrumpidos a partir de su registro local. Cuando la aceptación SMTP es incierta, Evermail evita repetir el envío automáticamente.

Borradores permite consultar el contenido guardado por el proveedor. La edición de borradores remotos queda para futuras versiones. En el lector, pulsa **Descargar** para guardar un PDF o una imagen JPG, PNG, GIF o WebP en Descargas (hasta 25 MiB por archivo).

## Correo descargado y límite de 2 GB

Cerrar la ventana o reiniciar Evermail conserva el correo descargado, los encabezados, los cursores y las marcas locales de visto. Así puedes volver a leer los cuerpos que sigan en caché aunque el proveedor esté temporalmente inaccesible. **Cerrar sesión** elimina los datos locales y la clave de esa cuenta. Ambas acciones conservan los mensajes originales en Gmail u Outlook.

El presupuesto de **2.000.000.000 bytes** incluye el programa instalado, Java, las dependencias, los datos locales y el espacio de operación. Entrada, Enviados y Borradores comparten un tope de 100 cuerpos regenerables. Cuando hace falta espacio, Evermail retira primero las fotos prescindibles y luego cuerpos que puede volver a descargar, conservando sus encabezados. Los enviados locales y los registros de envío están protegidos. Si el espacio disponible impide continuar de forma segura, Evermail lo indica.

La instalación se guarda por defecto en `%LOCALAPPDATA%\Programs\Evermail`. La base de datos del perfil está en `%APPDATA%\Evermail\evermail.db`. Evermail cifra los cuerpos, tokens, fotos, asuntos y otros datos privados con AES-256-GCM. Guarda las claves por cuenta en el Administrador de credenciales de Windows. SQLite conserva legibles la identidad de cuenta y metadatos operativos como carpetas, UID, fechas y estados. El acceso al correo usa TLS y la autorización emplea OAuth 2.0 con PKCE y validación OIDC. [Modelo de datos](docs/datos/diagramas/er-diagram.md) · [Lectura y caché](docs/arquitectura/lectura-y-cache.md) · [Seguridad de OAuth](docs/desarrollo/configuracion-oauth.md)

## Desarrollar desde el código fuente

Configura `JAVA_HOME` con un JDK 21. Para usar cuentas reales desde Gradle, completa tu `.env` en la raíz del repositorio según `.env.example`. La primera ejecución de Gradle puede descargar sus dependencias. El código fuente y la aplicación instalada comparten la base de datos del perfil de Windows y la política de persistencia. Cierra una instancia antes de abrir la otra. [Plantilla de configuración](.env.example)

```powershell
.\gradlew.bat --version
.\gradlew.bat check assemble
.\gradlew.bat run
```

`check` ejecuta JUnit y verifica el arranque modular de las dependencias. Si quieres explorar la interfaz con datos ficticios, ejecuta `.\gradlew.bat run --args="--preview=main"`. Para generar la referencia Java bilingüe, ejecuta `.\gradlew.bat javadoc` y abre `build/docs/javadoc/index.html`.

### Generar el instalador

Desde Windows, usa un JDK 21 x64 con `jlink` y `jpackage`, como Eclipse Temurin. El JDK debe venir sin JavaFX incorporado, porque Gradle aporta los módulos de JavaFX del proyecto. Usa también el compilador `ISCC.exe` de Inno Setup 6. Si está en `PATH`, puedes omitir `-Compiler`. [Inno Setup](https://jrsoftware.org/inno-setup/downloads) · [Guía de jpackage](https://docs.oracle.com/en/java/javase/21/jpackage/basic-packaging.html)

```powershell
.\installer\windows\build.ps1 -Compiler 'C:\ruta\a\ISCC.exe' -PublicOAuthFile .\.env
```

El script genera `instaladores/Evermail-1.0.2-windows-x64.exe` a partir de la versión de Gradle. `-PublicOAuthFile` toma solo los identificadores públicos y los puertos locales del archivo indicado. Puedes añadir `-Offline` cuando la caché de Gradle ya tenga las dependencias. El ejecutable se puede compartir por separado para instalar Evermail en otro equipo.

## Documentación

- [Manual en español](docs/manual/es.md) y [English handbook](docs/manual/en.md).
- [Arquitectura y diagramas](docs/arquitectura/README.md). JavaFX y el presentador conectan con las capas de coordinación, servicios y repositorios de SQLite.
- [Flujos de la aplicación](docs/desarrollo/flujos-evermail.md), [aceptación inicial del MVP](docs/pruebas/aceptacion-mvp.md) y [tecnologías](docs/manual/tecnologias.md).
- [Índice de documentación](docs/README.md).

**Juan Pablo Rodríguez Hurtado** · [Licencia MIT](LICENSE)
