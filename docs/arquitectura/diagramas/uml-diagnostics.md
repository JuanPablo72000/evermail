# Diagnóstico y medición

Referencia de la implementación revisada el 22 de noviembre de 2026. Se muestran responsabilidades y contratos seleccionados; no todos los miembros privados ni las sobrecargas. Las clases externas al paquete se incluyen solo para explicar dependencias.

```mermaid
classDiagram
    class MailDiagnostics {
        +main(String[] args) void
    }
    class ReadTimings {
        +main(String[] args) void
    }
    class AvatarDiagnostics
    AvatarDiagnostics ..> GooglePeopleClient
    AvatarDiagnostics ..> OsKeyStoreService
    class TimedGateway
    MailDiagnostics ..> BackendContext
    MailDiagnostics ..> OAuthClient
    MailDiagnostics ..> MailSessionProvider
    MailDiagnostics ..> OperationError
    ReadTimings ..> BackendContext
    ReadTimings ..> InboxService
    ReadTimings ..> MailPresentationService
    ReadTimings ..> TimedGateway
    MailGateway <|.. TimedGateway
    TimedGateway --> MailGateway : delegado
```

`TimedGateway` es un record privado anidado en `ReadTimings`. Envuelve el transporte para medir conexión y obtención MIME sin modificar el servicio normal.

`diagnoseMail` renueva tokens de cuentas guardadas, consulta metadatos IMAP y autentica SMTP **sin enviar un mensaje**. Puede actualizar credenciales locales; no es una prueba sin efectos ni demuestra entrega SMTP. Los diagnósticos muestran códigos y categorías controladas, no cuerpos ni tokens.

`measureMailReads` busca hasta tres encabezados locales sin cuerpo y mide su primera descarga y reapertura. Guarda cuerpos cifrados, no marca leído y no renderiza la ventana. Si no hay encabezados elegibles, produce cero muestras; con la limpieza de bandeja al cerrar es un caso esperable. No compara automáticamente todas las cuentas o proveedores.

`diagnoseAvatars` abre SQLite en modo de solo lectura, consulta People API y comprueba si puede obtener una miniatura. `measureUiMemory` vive entre las pruebas y utiliza una sesión simulada para medir el heap de la interfaz.

`diagnoseMail` y `measureMailReads` son puntos de entrada separados: usan `BackendContext` directamente y no recorren el ciclo de limpieza de `BackendAccess` de la ventana. Los tiempos del backend no equivalen al tiempo hasta la última imagen visible en JavaFX.

Uso e interpretación: [verificación de correo](../../desarrollo/verificacion-correo.md) y [mediciones](../../pruebas/tiempos-lectura.md). Fuente: [paquete diagnostics](../../../src/main/java/com/juanpablo/evermail/diagnostics).
