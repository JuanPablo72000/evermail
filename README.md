<div align="center">

<img src="src/main/resources/com/juanpablo/evermail/images/Logo_Evermail.png" width="208" alt="Emblema de Evermail">

# Evermail

**Correo de escritorio para Windows con lectura sin conexión.**

[![Versión 1.0.4](https://img.shields.io/badge/versión-1.0.4-63417A?style=flat-square)](https://github.com/JuanPablo72000/evermail/tree/v1.0.4)
![Windows 10 y 11 x64](https://img.shields.io/badge/Windows-10%20%2F%2011%20x64-386799?style=flat-square)
![Java 21](https://img.shields.io/badge/Java-21-644178?style=flat-square)
[![Licencia MIT](https://img.shields.io/badge/licencia-MIT-996720?style=flat-square)](LICENSE)

[Inicio rápido](#inicio-rápido) · [Manual en español](docs/manual/es.md) · [English handbook](docs/manual/en.md) · [Documentación](docs/README.md)

</div>

Evermail reúne la lista de mensajes, el lector y el editor en una ventana de JavaFX. Puedes buscar un correo, consultar un adjunto y seguir redactando mientras cambias de carpeta. Si pierdes la conexión, sigues teniendo acceso a los mensajes que permanecen en la caché local.

## Qué puedes hacer

| Función | Cómo funciona |
| --- | --- |
| Consultar el buzón | Abre **Bandeja de Entrada**, **Enviados** o **Borradores**. Cada carpeta carga 50 mensajes por página. Los borradores del proveedor son de solo lectura. |
| Buscar | Filtra por asunto, remitente o destinatario en la carpeta activa. Sin conexión, la búsqueda se limita a los encabezados guardados. |
| Leer | Alterna entre HTML saneado y texto plano. Usa **Anterior** y **Siguiente** para recorrer los mensajes cargados. |
| Enviar | Redacta en texto plano y arrastra hasta 20 archivos al editor, con un máximo combinado de 15 MiB. Si el servidor no confirma el envío, Evermail evita repetirlo automáticamente. |
| Descargar adjuntos | Guarda PDF, JPG, PNG, GIF o WebP de hasta 25 MiB por archivo en Descargas. |

## Inicio rápido

**[El código de v1.0.4 está disponible en GitHub](https://github.com/JuanPablo72000/evermail/tree/v1.0.4).** El instalador de Windows aún no está publicado. Para explorar la interfaz con datos ficticios, instala un JDK 21, configura `JAVA_HOME` y ejecuta en PowerShell desde la raíz del proyecto.

```powershell
.\gradlew.bat run --args="--preview=main"
```

La primera ejecución descarga las dependencias de Gradle. Para usar una cuenta real desde el código fuente, configura tu `.env` local según la [plantilla](.env.example) y la [guía de OAuth](docs/desarrollo/configuracion-oauth.md). Ejecuta `.\gradlew.bat run`, elige el proveedor y completa la autorización en el navegador.

### Compatibilidad de cuentas

- **Google / Gmail** · Se ha comprobado el acceso al buzón con una cuenta real. En un equipo nuevo, Google puede requerir configuración adicional del cliente OAuth. Las fotos de contactos son opcionales.
- **Microsoft / Outlook** · La autorización está integrada. Algunas cuentas personales pueden rechazar el acceso por IMAP o SMTP después de autorizar la aplicación.

<details>
<summary><strong>Instalar, actualizar o desinstalar en Windows</strong></summary>

Si ya tienes `Evermail-1.0.4-windows-x64.exe`, abre el asistente, elige la carpeta y pulsa **Instalar**. El paquete incluye Java 21 y JavaFX. La instalación es por usuario. Windows puede mostrar una advertencia porque el ejecutable carece de firma de código.

Para actualizar, cierra Evermail antes de ejecutar el nuevo instalador. Las actualizaciones conservan los datos. La aplicación instalada y Gradle comparten el perfil de Windows. Cierra una instancia antes de abrir la otra.

Para desinstalar, abre **Configuración → Aplicaciones → Aplicaciones instaladas → Evermail → Desinstalar**. El asistente conserva los datos por defecto. Si eliges eliminarlos, también retira las credenciales y la configuración del perfil de Evermail. Los originales del proveedor y los adjuntos que guardaste se conservan. En modo silencioso, el borrado requiere `/VERYSILENT /PURGELOCALDATA`.

</details>

## Privacidad y almacenamiento

**Cerrar la ventana** conserva el correo descargado y las marcas locales de lectura. **Cerrar sesión** elimina los datos locales y la clave de esa cuenta. Los mensajes originales permanecen en el proveedor.

- **Contenido remoto** · Las imágenes externas se solicitan automáticamente mediante un proxy HTTPS. Puedes desactivar la carga en **Configuración** y decidir por mensaje.
- **Cifrado local** · Evermail cifra cuerpos, asuntos, tokens y fotos con AES-256-GCM. Las claves de cuenta se guardan en el Administrador de credenciales de Windows. En SQLite siguen visibles la identidad de la cuenta y datos operativos como fechas, carpetas y estados.
- **Caché** · Las tres carpetas comparten hasta 100 cuerpos que pueden volver a descargarse. El presupuesto de 2 GB incluye aplicación, dependencias y datos. Para liberar espacio, Evermail retira fotos y cuerpos recuperables, conservando encabezados, enviados locales y registros de envío.

<details>
<summary><strong>Ubicaciones predeterminadas</strong></summary>

| Recurso | Ruta |
| --- | --- |
| Aplicación | `%LOCALAPPDATA%\Programs\Evermail` |
| Base de datos | `%APPDATA%\Evermail\evermail.db` |

</details>

## Desarrollo

```powershell
.\gradlew.bat check assemble
.\gradlew.bat javadoc
```

El primer comando ejecuta las pruebas, comprueba el arranque modular y compila la distribución. El segundo genera la referencia bilingüe en `build/docs/javadoc/index.html`.

<details>
<summary><strong>Generar el instalador de Windows</strong></summary>

Usa un JDK 21 x64 con `jlink` y `jpackage`, sin JavaFX incorporado, e [Inno Setup 6](https://jrsoftware.org/inno-setup/downloads). Si `ISCC.exe` está en el PATH, puedes omitir `-Compiler`.

```powershell
.\installer\windows\build.ps1 -Compiler 'C:\ruta\a\ISCC.exe' -PublicOAuthFile .\.env
```

El script toma los identificadores públicos, los puertos de retorno y la URL autorizada del proxy. Genera `instaladores/Evermail-1.0.4-windows-x64.exe` localmente. El [proxy de imágenes](docs/desarrollo/proxy-imagenes.md) se despliega por separado.

</details>

### Guías técnicas

[Arquitectura](docs/arquitectura/README.md) · [Modelo de datos](docs/datos/diagramas/er-diagram.md) · [Lectura y caché](docs/arquitectura/lectura-y-cache.md) · [Envío y recuperación](docs/arquitectura/envio-y-recuperacion.md) · [Tecnologías](docs/manual/tecnologias.md)

Para [informar de un problema](https://github.com/JuanPablo72000/evermail/issues/new), incluye la versión de Evermail, la versión de Windows, el proveedor y los pasos para reproducirlo. Omite direcciones personales, mensajes privados, credenciales y archivos de configuración.

---

**Juan Pablo Rodríguez Hurtado** · [Licencia MIT](LICENSE)
