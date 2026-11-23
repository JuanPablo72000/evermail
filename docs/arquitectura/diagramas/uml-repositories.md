# Repositorios, cifrado y transacciones

Referencia de la implementación revisada el 22 de noviembre de 2026. Se muestran responsabilidades y contratos seleccionados; no todos los miembros privados ni las sobrecargas. Las clases externas al paquete se incluyen solo para explicar dependencias.

```mermaid
classDiagram
    class AccountRepository {
        +find(UUID id) Account
        +require(UUID id) Account
        +findByIdentity(Identity identity) Account
        +list() List
        +beginProvisioning(Identity identity) Account
        +activate(Account account, OAuthCredentials credentials) void
        +readCredentials(UUID id) OAuthCredentials
        +setStatus(UUID id, AccountStatus status) void
        +deleteLocal(UUID id) void
    }
    class MailRepository {
        +readMailbox(accountId, folder, cursor, size) InboxPage
        +saveMailboxPage(accountId, page, refresh) void
        +readInbox(UUID accountId, InboxCursor cursor, int size) InboxPage
        +saveInboxPage(UUID accountId, RemoteInboxPage page) void
        +findHeader(UUID accountId, UUID mailId) MailHeader
        +readContent(UUID accountId, UUID mailId) MailContent
        +saveContent(UUID accountId, UUID mailId, RemoteMailContent content) void
        +markRead(UUID accountId, UUID mailId) void
        +discardBody(UUID accountId, UUID mailId) void
        +remove(UUID accountId, UUID mailId) void
        +clearInboxCache() void
    }
    class OutboxRepository {
        +prepare(ComposeRequest request) OutboxMessage
        +find(UUID accountId, UUID id) OutboxMessage
        +claim(UUID accountId, UUID id) boolean
        +transition(UUID accountId, UUID id, DeliveryState next, ErrorCode error) void
        +commitSent(UUID accountId, UUID id) SendResult
        +recoverable(UUID accountId) List
    }
    class TransactionManager {
        +read(DbWork work) Object
        +write(DbWork work) Object
        +close() void
    }
    class SqliteConnectionProvider {
        +close() void
    }
    class DatabaseMigrator {
        +migrate() void
    }
    class LegacyImporter {
        +importAccounts() void
        +listArchived(UUID accountId) List
        +readArchivedBody(UUID accountId, int legacyMailId) String
    }
    AccountRepository --> AccountDAO
    TransactionManager --> InboxCachePolicy
    SqliteConnectionProvider --> SqliteStorage
    SqliteStorage --> StorageBudget
    AvatarRepository --> TransactionManager
    AvatarRepository --> AccountRepository
    MetadataMigration --> MetadataCipher
    MetadataMigration --> TransactionManager
    MailRepository --> MailDAO
    MailRepository --> RecipientDAO
    MailRepository --> InboxStateDAO
    OutboxRepository --> OutboxDAO
    OutboxRepository --> MailDAO
    OutboxRepository --> RecipientDAO
    MailRepository --> AccountRepository
    OutboxRepository --> AccountRepository
    AccountRepository --> TransactionManager
    MailRepository --> TransactionManager
    OutboxRepository --> TransactionManager
    TransactionManager --> SqliteConnectionProvider
    DatabaseMigrator --> TransactionManager
    LegacyImporter --> TransactionManager
    LegacyImporter --> AccountRepository
    AccountRepository --> SecurityUtil
    MailRepository --> SecurityUtil
    OutboxRepository --> SecurityUtil
    AccountRepository --> KeyStoreService
    MailRepository --> KeyStoreService
    OutboxRepository --> KeyStoreService
```

## Responsabilidades y motivos

Los repositorios enlazan cuenta, objetos Java, cifrado y SQL. `AccountRepository.require` rechaza cuentas inexistentes o no utilizables. `readContent` devuelve `null` cuando existe el encabezado pero falta el cuerpo; una fila ausente produce `MAIL_NOT_FOUND`. Esta distinción permite descargar contenido sin confundirlo con un correo eliminado.

`TransactionManager` serializa una conexión. `write` confirma o revierte el bloque completo; `read` también serializa el acceso, pero su nombre no impone que JDBC sea de solo lectura. `DbWork` y `Object` abrevian la función y su retorno genérico. El proveedor abre la conexión en su constructor, no mediante un método público `open`.

`saveInboxPage` reconcilia el intervalo confirmado por IMAP y su `UIDVALIDITY`; no declara completos los huecos que no inspeccionó. `saveMailboxPage` limita esa reconciliación a la carpeta y al nombre remoto. En Borradores invalida los cuerpos de las filas reinspeccionadas. `discardBody` retira el cuerpo remoto regenerable y `remove` elimina su fila local. `clearInboxCache` elimina Entrada, Borradores, sus cursores y las fotos de sesión en una transacción. `auto_vacuum=FULL` devuelve las páginas liberadas. Conserva cuentas, claves, SENT y outbox.

`OutboxRepository.prepare` comprueba que un `submissionId` repetido tenga el mismo contenido. `claim` compara PENDING con SENDING en SQL. `commitSent` registra SENT y RECORDED juntos, recifrando previamente para el identificador del correo. `recoverable` devuelve filas de `OutboxDAO`, no mensajes descifrados. Véase [envío y recuperación](../envio-y-recuperacion.md).

`DatabaseMigrator` mantiene el esquema en versión 5. `MetadataMigration` cifra por registro los metadatos pendientes durante el arranque. `LegacyImporter` conserva acceso a archivos de correo antiguos en tablas `legacy_*`; no inventa UID para introducirlos en la bandeja actual. Véase [persistencia y seguridad](../persistencia-y-seguridad.md).

Fuente: [paquete repository](../../../src/main/java/com/juanpablo/evermail/repository).
