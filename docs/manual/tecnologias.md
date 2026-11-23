# Evermail 1.0.0 · Tecnologías / Technology inventory

[Manual en español](es.md) · [English handbook](en.md)

Este inventario describe el cliente que construye el repositorio. Las versiones son las declaradas o resueltas en esta revisión. El proxy tiene su propio manifiesto y ciclo de despliegue.

This inventory describes the desktop build in this repository. Versions are those declared or resolved for this revision. The image proxy has a separate manifest and deployment lifecycle.

## Plataforma y construcción / Platform and build

| Componente / Component | Versión / Version | Uso / Purpose |
|---|---|---|
| Evermail, módulo / module `com.juanpablo.evermail` | 1.0.0 | Cliente de escritorio para Windows / Windows desktop application |
| JDK, javac, Javadoc, JPMS | 21 (verificado / verified with Temurin 21.0.13) | Compilación UTF-8 con `--release 21`, módulos y referencia HTML / UTF-8 compilation, named modules and HTML reference |
| Gradle Wrapper | 8.13 | Construcción reproducible con los plugins `java` y `application` / Pinned build tool with the Java and Application plugins |
| OpenJFX | 21.0.13 | Controles, FXML y WebView / Controls, FXML loading and the embedded reader |
| `org.openjfx.javafxplugin` | 0.0.13 | Dependencias JavaFX por plataforma / Platform-specific JavaFX artifacts |
| `org.javamodularity.moduleplugin` | 1.8.15 | Ejecución y compilación modular / Module-path integration |
| `org.beryx.jlink` | 2.25.0 | Configuración de imagen de runtime / Runtime image configuration |
| `io.freefair.lombok` / Project Lombok | 8.11 / 1.18.36 | Procesamiento de anotaciones y expansión de accesores para Javadoc / Annotation processing and accessor expansion for Javadoc |
| JUnit Jupiter API y motor / API and engine | 5.12.1 | Pruebas unitarias y de integración / Unit and integration tests |
| JUnit Platform Launcher | 1.12.1 | Ejecución de JUnit mediante Gradle / JUnit execution through Gradle |

Fuentes de versión / Version sources · [Build](../../build.gradle.kts) · [Wrapper](../../gradle/wrapper/gradle-wrapper.properties) · [Module descriptor](../../src/main/java/module-info.java)

## Bibliotecas del cliente / Desktop libraries

| Biblioteca / Library | Versión / Version | Uso / Purpose |
|---|---|---|
| Eclipse Angus `jakarta.mail` | 2.0.3 | MIME, IMAPS y SMTP con XOAUTH2 / MIME and mail protocols |
| Xerial `sqlite-jdbc` | 3.54.1.0 | Adaptador JDBC y motor SQLite incluido / JDBC driver and bundled SQLite engine |
| `java-keyring` | 1.0.4 | Claves por cuenta en el almacén del sistema / Per-account keys in the OS credential store |
| JNA y / and JNA Platform | 5.13.0 | Interoperabilidad nativa y apariencia de ventana / Native integration and Windows window appearance |
| `dotenv-java` | 3.0.2 | Configuración local del cliente / Local client settings |
| Gson | 2.11.0 | Tokens, respuestas JSON y sobre de contenido / JSON responses, tokens and cached body envelopes |
| jsoup | 1.22.2 | Análisis, saneamiento y representación HTML / HTML parsing, sanitization and representation |
| ph-css / ph-commons | 7.0.4 / 11.2.0 | Análisis de CSS y biblioteca de apoyo transitiva / CSS parsing and its transitive support library |
| SLF4J API / `slf4j-nop` | 2.0.9 | API y proveedor de registro silencioso / Logging API and no-output provider |

El JDK aporta HTTP, servidor de retorno local, criptografía JCA/JCE, ImageIO y JDBC. Para ver también las dependencias transitivas resueltas para tu plataforma, ejecuta el informe desde la raíz del repositorio.

The JDK supplies HTTP, the loopback callback server, JCA/JCE cryptography, ImageIO and JDBC. Run the report from the repository root for the full platform-specific transitive dependency tree.

```powershell
.\gradlew.bat dependencies --configuration runtimeClasspath
.\gradlew.bat dependencies --configuration testRuntimeClasspath
```

## Lenguajes, formatos y herramientas / Languages, formats and tools

| Tipo / Kind | Dónde se usa / Where it is used |
|---|---|
| Java 21 | Aplicación, integración JavaFX, pruebas y diagnósticos / Application, JavaFX integration, tests and diagnostics |
| Kotlin DSL (`.gradle.kts`) | Configuración de Gradle / Gradle build configuration |
| FXML (XML) y CSS JavaFX | Composición y estilo de pantallas / Desktop screen layout and styling |
| HTML y CSS de correo / Email HTML and CSS | Documento saneado y DOM del lector / Sanitized document and reader DOM |
| SQL de SQLite | DDL, migraciones y consultas parametrizadas por JDBC / Schema, migrations and parameterized JDBC queries |
| JSON, MIME, PNG/JPEG/GIF | Intercambio, mensajes y recursos raster admitidos / Exchange formats, messages and supported raster resources |
| JavaScript (CommonJS) | Pruebas locales del proxy y función en el proyecto hermano / Local proxy tests and sibling function |
| Batch y shell / Batch and shell | Lanzadores del wrapper. Los ejemplos usan PowerShell / Wrapper launchers. Examples use PowerShell |
| Markdown, Mermaid, Javadoc | Manuales, UML, secuencias, estados, flujos, ER y referencia Java / Handbooks, diagrams and Java reference |
| Git, Maven Central | Control de versiones y resolución de dependencias / Version control and artifact repository |

Recursos / Assets · [FXML, estilos, imágenes y licencias de fuentes / FXML, styles, images and font licenses](../../src/main/resources/com/juanpablo/evermail) · [SQL](../../src/main/resources/db) · [Prueba del proxy / Proxy test](../../src/test/security/proxy-audit.cjs)

## Proxy de imágenes / External image proxy

El cliente envía por HTTPS la URL de la imagen y la clave de función al endpoint configurado. El proxy valida el destino y normaliza el raster. El visor recibe los bytes validados. Las fotos de contactos siguen una ruta independiente mediante Google People y hosts de fotos permitidos.

The client posts the image URL and function key to the configured HTTPS endpoint. The proxy validates the destination and normalizes the raster. The viewer receives validated image data. Contact photos use a separate Google People and photo-host path.

| Proyecto hermano / Sibling project | Versión local / Local version |
|---|---|
| `evermail-image-proxy` | 1.0.0 |
| Node.js | 24.x |
| Azure Functions para / for Node.js (`@azure/functions`) | 4.16.5 en el lockfile / in the lockfile |
| `ipaddr.js` / `sharp` | 2.5.0 / 0.35.5 en el lockfile / in the lockfile |

Las versiones del proxy corresponden al código local inspeccionado. Para reproducir sus pruebas se necesitan sus dependencias nativas de la plataforma. El cliente Java se construye independientemente.

Proxy versions identify the local sibling source inspected for this manual. Its tests require the native dependencies for that platform. The Java client builds independently. [Guía del proxy / Proxy integration](../desarrollo/proxy-imagenes.md) · [Plantilla de configuración / Configuration template](../../.env.example)
