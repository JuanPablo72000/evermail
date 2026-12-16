# Evermail 1.0.0 handbook

[Español](es.md) · [Technology and version inventory](tecnologias.md) · [Documentation index](../README.md)

Evermail is a Windows desktop mail client. You can authorize an account, browse its Inbox, Sent and Drafts folders, read HTML or plain text, and send a new plain-text message. The application uses Spanish screen labels. Google mail has been confirmed in use. For personal Microsoft accounts, the project still tracks IMAP and SMTP rejections after successful OAuth authorization. [Acceptance record](../pruebas/aceptacion-mvp.md)

## First run

1. Install a **JDK 21** and point `JAVA_HOME` at its directory. Run the first command below from the repository root to check the JVM. On the first build the wrapper downloads Gradle 8.13 and the dependencies.
2. Run the second command for a preview with sample data. To open your mailbox, fill in the settings for your chosen provider in your local configuration and run the third command. The repository provides a [configuration template](../../.env.example).
3. Choose your provider in Evermail, complete consent in the system browser, then return to the window. Evermail receives a code at a loopback callback, validates the identity and stores encrypted credentials. On a subsequent launch it can restore the local account before connecting to the mailbox. [OAuth setup guide in Spanish](../desarrollo/configuracion-oauth.md)

```powershell
.\gradlew.bat --version
.\gradlew.bat run --args="--preview=main"
.\gradlew.bat run
```

| Integration | Client settings |
|---|---|
| Google | Create a Desktop OAuth client. Supply `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET`. Enable People API and grant read access to contacts and other contacts to retrieve available sender photos. |
| Microsoft | Use a public desktop client and supply `MICROSOFT_CLIENT_ID`. The default return address is `http://127.0.0.1:53682/callback`. Its registered port must match `MICROSOFT_REDIRECT_PORT`. |
| External message images | Set `IMAGE_PROXY_URL` and `IMAGE_PROXY_KEY` for the HTTPS function. Plain text and supported embedded images can be read independently of the proxy. |

## Using the application

| Action and screen label | What happens |
|---|---|
| Choose Inbox, Sent or Drafts (**Bandeja de Entrada**, **Enviados**, **Borradores**) | Evermail reads the selected folder's cached headers first. A ready session refreshes up to 50 headers from that provider folder. **Cargar más** appends the preceding page. |
| Open a message | Double-click or press Enter. The header appears, followed by the body. **Anterior/Siguiente** moves through the loaded pages of this folder. Opening marks the message read locally. Prefetch leaves its read state alone. |
| Change external images (**Configuración**) | Automatic loading starts enabled. Turn it off to load images manually per message. Switching to text cancels outstanding requests. Returning to HTML can resume them when automatic loading is enabled. The choice persists in `image-settings.properties`. |
| Inspect a provider draft | Refreshing invalidates old bodies of drafts inspected again. The local compose form is separate. It survives folder changes and loses unsent text when the application closes. |
| Compose and send | Enter To, CC or BCC, a subject and text. Separate addresses with commas or semicolons. The active account supplies the sender. The Sent view reads the provider's IMAP folder independently of Evermail's durable SMTP submission record. |
| Attach files (**Adjuntar**) | Drag one or more files from File Explorer and drop them anywhere in the **Adjuntos** rectangle. The area highlights when it can accept the files. You can also select files with **Adjuntar**. Each tile shows the icon and filename. Use **×** to remove a file, or scroll the row to see more. Press **Enviar** when the message is ready. |
| Look up a sender photo | Evermail matches an exact email address in Google contacts and other contacts. Initials remain when a photo is unavailable. If consent is missing, the window offers reauthorization. |

You can add up to **20 files and 15 MiB total** per email. Keep the source files in place until sending finishes. PDF, Word, Excel, PowerPoint, TXT, and Markdown have dedicated icons. LibreOffice equivalents use the Office icons. ZIP, 7z, and RAR share an archive icon. Other formats use a generic icon. [Sending and recovery (Spanish)](../arquitectura/envio-y-recuperacion.md)

To save a PDF, JPG, PNG, GIF or WebP attachment, click **Descargar** in the reader. Downloads require a connection and are limited to 25 MiB per file. Evermail saves the file in Downloads without opening it and adds a number if the name is taken. Verify the sender before opening the file. Format checks do not detect malware.

Calendar, reply, forwarding, editing remote drafts and the installer are outside the features available in this version. [Mailbox guide](../desarrollo/enviados-y-borradores.md) · [Image preferences](../desarrollo/configuracion-imagenes.md) · [Sender photos](../desarrollo/fotos-remitentes.md)

## Where each responsibility lives

Packages are under `com.juanpablo.evermail`. To trace a change, start with the user action and follow the request to the component that confirms its outcome. [Source tree](../../src/main/java/com/juanpablo/evermail) · [Package diagrams](../arquitectura/README.md)

| Package | Responsibility and starting point |
|---|---|
| root | `App` selects the live window or preview. `Launcher` delegates to the JavaFX application. |
| `ui` | `MailWindow` connects FXML, events and state. `MailCell` and `AvatarImage` render rows and photos. `SafeMailBody` applies the prepared document to the WebView. |
| `presentation` | `MailPresenter` accepts user actions and drops obsolete results. `MailViewState` describes the screen. `CoordinatedPresentationBackend` binds requests to the current account. |
| `navigation` | `NavigationRules` chooses login, loading, list, reader or recovery based on session state. All three folders share the list route. |
| `application` | `ApplicationCoordinator` schedules work, cancels operations and tracks session versions. `BackendAccess` owns the live window backend's startup and shutdown. |
| `service` | `BackendContext` assembles the services. `AuthService` manages the account, `InboxService` reads folders, `MailSendService` coordinates SMTP, and `AvatarService` loads photos. Network and key-store adapters live here. |
| `model` | `InboxCursor`, `RemoteMailId`, `MailHeader`, `MailContent` and `SendResult` carry pagination, identity, content and outcomes across layers. |
| `repository` | `MailRepository` reconciles pages and bodies. `OutboxRepository` records send attempts. `TransactionManager` manages transactions and disk reservations. The package also owns migrations and cache eviction. |
| `dao` | `MailDAO`, `InboxStateDAO`, `RecipientDAO` and the account/outbox DAOs execute SQL. `MetadataCipher` protects private fields and recipient indexes. |
| `config` | `EnvConfig`, `ImageSettings`, `Deadline` and `StorageBudget` resolve client settings, image preferences, time budgets and available disk space. |
| `util` | `HybridMime`, `HtmlMail`, `MailCss` and `InlineImages` transform message content. `SecurityUtil` encrypts and authenticates local fields. |
| `exception` | Domain exceptions carry an `ErrorCode`. The application layer translates it to a message suitable for display. |
| `facade` and `controller` | JavaFX `Task` adapters and the standalone `MailReaderPane` reader. The main window uses `MailPresenter`. |
| `diagnostics` | Separate entry points for account checks, message read timings and sender photo diagnostics. |

FXML, CSS, fonts and images live together in the UI resources. Database creation and migration SQL have their own directory. [UI resources](../../src/main/resources/com/juanpablo/evermail) · [Database SQL](../../src/main/resources/db)

## Three paths through the code

**Open the next message.** `MailViewState.adjacentMail` locates a neighbor in display order. The presenter requests the header and body through the adapter. `InboxService.loadContent` checks SQLite, reserves space if it needs IMAP and saves the encrypted result. The adapter prepares the first view and marks the message read locally. Images arrive later in batches. Session versions and request identity keep late images from replacing the newly selected message. [Reading sequence](../arquitectura/lectura-y-cache.md)

**Switch folders.** `selectFolder` cancels the previous list, reader, images and photo lookups. `mailboxChanged` clears queued prefetch. `ImapFolders` resolves the special-use attribute or a known full mailbox name. A remote identity consists of the account, logical folder, remote name, UIDVALIDITY and UID. If the generation changes, `saveMailboxPage` reconciles remote rows for that account and folder. [Window flows](../desarrollo/flujos-evermail.md)

**Recover a submission.** The compose form supplies a stable `submissionId`. `OutboxRepository.prepare` writes PENDING and checks that repeated requests have the same content. After SMTP authentication, `claim` moves the attempt to SENDING. Persisted acceptance lets Evermail save the local sent message and RECORDED in one transaction. A confirmed rejection produces FAILED. An uncertain transmission produces UNKNOWN. On restart, recovery finishes ACCEPTED records and maps interrupted SENDING records to UNKNOWN without retransmission. [Delivery states and sequence](../arquitectura/envio-y-recuperacion.md)

```mermaid
flowchart TD
    send["Send a message"] --> smtp["SMTP submission"]
    smtp -->|Accepted and recorded| local["Local sent copy linked to outbox"]
    browse["Open Sent"] --> imap["Read the provider's Sent folder via IMAP"]
    imap --> list["Display provider headers by UID"]
```

## Persistence, concurrency and privacy

- **Local data.** The database is `%APPDATA%\Evermail\evermail.db`. Schema 7 adds encrypted storage for archived mail. Opening the database with this release upgrades it automatically. Older versions cannot open the upgraded database. The database stores an encrypted fingerprint for each submission's attachments. The structural migration preserves encrypted bodies. Previously unprotected metadata is migrated one record at a time. [ER model and data dictionary](../datos/diagramas/er-diagram.md)
- **Encryption.** A per-account key in the OS credential store protects tokens, bodies, photos and private mail metadata with AES-256-GCM. The authenticated context includes the account, record and field. Account identity, folders, timestamps, UIDs, state and the outbox SMTP message ID remain visible. [Persistence and security](../arquitectura/persistencia-y-seguridad.md)
- **Background work.** JavaFX applies results. One account worker serializes operations and prefetches one body per turn. Separate workers handle presentation and sender photos, with up to three concurrent message image downloads. An active IMAP operation can delay the next open. [Session lifecycle](../arquitectura/sesion-y-concurrencia.md)
- **Remote content.** IMAPS uses TLS, READ_ONLY, PEEK and bounded input ahead of the Angus parser. The WebView receives sanitized HTML with JavaScript disabled and a resource policy. The image proxy hides the client's IP from the image origin. A tracking URL may still identify the recipient. Google photo downloads use allowed hosts and do not carry the user's access token. [Security verification](../pruebas/correcciones-seguridad-2026-11-13.md)

### Reading the SQLite tables

| Table | Question it answers |
|---|---|
| `account` | Which provider identity owns this account and where is its key reference? |
| `inbox_state` | Which UID range has been inspected for this account, folder and generation? |
| `mail` | What is the header, is its body cached, and does it have a remote UID or a local submission ID? |
| `mail_recipient` | Which recipients and roles belong to the stored message? |
| `outbox_message` | What is the last durable outcome for this submission? |
| `outbox_recipient` | Which recipients were recorded for the attempt? |
| `avatar_cache` | Is an encrypted thumbnail or a cached absence still valid for this account and sender? |

### Local data lifecycle

| Event | Local effect |
|---|---|
| Storage pressure | The 2,000,000,000-byte limit covers installation, runtime and data. All folders share a cap of 100 remote bodies. Photos are evicted first, then eligible remote bodies. Headers, the selected message, active reservations and locally recorded sends are protected during eviction. |
| Close and reopen the window | Evermail retains the account, keys, downloaded mail, cursors, local read flags, photos, and outgoing records. Recoverable bodies remain subject to the cache limits. |
| Log out (**Cerrar sesión**) | Evermail removes the account's local data and keys, including its locally recorded sent messages. The provider's originals stay in the mailbox. |

## Verification and troubleshooting

```powershell
.\gradlew.bat check assemble javadoc
```

`check` runs JUnit and `verifyMailRuntime`, which exercises HTML/CSS and native window integration on the module path. `assemble` builds the Gradle artifacts. Open `build/reports/tests/test/index.html` for test results and `build/docs/javadoc/index.html` to browse searchable packages, classes, signatures and internal contracts. Both reports are generated from the current source. [Automated tests](../../src/test/java/com/juanpablo/evermail)

On the [English overview](../../build/docs/javadoc/en/index.html), **Browse types** opens the class and interface index. The **Types by package** chart counts each type with its own reference page, including nested types. Select a package name or its bar to open the package reference.

Under **Explore the code**, **Read a message** leads to a Java example and a diagram of how the reader opens a message. **Send a message** shows the SMTP flow, **Mail models** groups the type diagrams and **Local storage** leads to the SQLite schema. The `MailWindow` class includes an expandable screenshot of the inbox with test data. Each figure has an explanation and a full-size link.

To jump to a declaration, type `MailRepository` or `saveMailboxPage` in **Search classes or methods**. Choose a result with the arrow keys and press Enter. Use Tab to reach **Skip to content**, links and expandable figures. **Español** opens the same page in Spanish and keeps the selected method.

When updating the reference, use the Java comments as the source for the English edition and review the [Spanish translation catalog](../../tools/javadoc/api-es.tsv). When an embedded diagram changes, export the corresponding Mermaid block to the [Javadoc figures directory](../javadoc/figures) and review its [English labels](../../tools/javadoc/figures-en.tsv). The sources are the [models](../arquitectura/diagramas/uml-model.md), [SQLite](../datos/diagramas/er-diagram.md), [reading](../arquitectura/lectura-y-cache.md) and [sending](../arquitectura/envio-y-recuperacion.md) guides.

| Symptom or question | Where to start |
|---|---|
| A UID is present in two folders or a cursor becomes invalid | `MailboxRepositoryTest` and `MailboxServiceTest` exercise identity and pagination. Refresh the selected folder after `CURSOR_INVALID` to obtain a new cursor. |
| Delivery is uncertain | `OutboxRestartIntegrationTest` exercises recovery. Check the provider mailbox before deciding to compose another submission. |
| An image is missing | Check HTML mode, image preferences and proxy configuration. `MailPresenterTest` and `MailHtmlLayoutTest` cover presentation behavior. |
| Remote access fails | `diagnoseMail` uses saved accounts, may renew credentials, and checks IMAP and SMTP authentication. `diagnoseAvatars` queries People API when a Google account is available. |
| Investigating performance | `measureMailReads` measures up to three first reads and reopens and saves encrypted bodies. `measureUiMemory` measures heap in a simulated session. Backend timing and Java heap cover different quantities from time to final screen paint and total process memory. |

[Integration tests](../pruebas/integracion.md) · [Read timings](../pruebas/tiempos-lectura.md) · [Memory measurements](../pruebas/consumo-ram-2026-11-16.md) · [MIT license](../../LICENSE)
