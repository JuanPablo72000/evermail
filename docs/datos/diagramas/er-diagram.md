# Modelo entidad-relación de SQLite

Evermail usa diez tablas en el esquema 7. El diagrama muestra las columnas físicas y la cardinalidad que permite SQLite. Una base migrada puede conservar además tablas de archivo con el prefijo `legacy_`. [Definición SQL](../../../src/main/resources/db/schema.sql) · [Migraciones](../../../src/main/java/com/juanpablo/evermail/repository/DatabaseMigrator.java)

```mermaid
erDiagram
    account {
        TEXT id_account PK
        TEXT provider
        TEXT provider_subject
        TEXT email
        TEXT display_name
        TEXT key_ref UK
        TEXT access_token_cipher
        TEXT refresh_token_cipher
        INTEGER token_expires_at
        TEXT status
    }
    account_archive {
        TEXT id_account PK, FK
        INTEGER source_key UK
        INTEGER pending_identity
    }
    archived_mail {
        TEXT id_account PK, FK
        INTEGER source_id PK
        TEXT header_cipher
        TEXT body_cipher
    }
    avatar_cache {
        TEXT id_account PK, FK
        TEXT sender_id PK
        BLOB photo_cipher
        INTEGER expires_at
        INTEGER updated_at
    }
    inbox_state {
        TEXT id_account PK, FK
        TEXT folder PK
        TEXT mailbox_name
        INTEGER uid_validity
        INTEGER oldest_fetched_uid
        INTEGER newest_fetched_uid
        INTEGER has_more
        INTEGER last_synced_at
    }
    mail {
        TEXT id_mail PK
        TEXT id_account FK
        TEXT direction
        TEXT mailbox_name
        INTEGER remote_uid
        INTEGER uid_validity
        TEXT message_id
        TEXT outbound_id FK, UK
        TEXT sender_email
        TEXT sender_name
        TEXT subject
        INTEGER occurred_at
        TEXT body_cipher
        INTEGER body_format
        INTEGER metadata_version
        INTEGER is_read
    }
    mail_recipient {
        TEXT id_mail PK, FK
        TEXT address_key PK
        TEXT email
        TEXT display_name
        TEXT recipient_type
    }
    outbox_message {
        TEXT id_outbox PK
        TEXT id_account FK
        TEXT message_id UK
        TEXT subject
        TEXT body_cipher
        TEXT state
        INTEGER created_at
        INTEGER updated_at
        TEXT last_error_code
        INTEGER metadata_version
    }
    outbox_recipient {
        TEXT id_outbox PK, FK
        TEXT address_key PK
        TEXT email
        TEXT recipient_type
    }
    outbox_attachment_fingerprint {
        TEXT id_outbox PK, FK
        TEXT fingerprint_cipher
    }
    account ||--o| account_archive : vincula
    account ||--o{ archived_mail : archiva
    account ||--o{ avatar_cache : conserva
    account ||--o{ inbox_state : sincroniza
    account ||--o{ mail : posee
    account ||--o{ outbox_message : origina
    mail ||--o{ mail_recipient : tiene
    outbox_message ||--o{ outbox_recipient : tiene
    outbox_message ||--o| outbox_attachment_fingerprint : verifica
    outbox_message |o--o| mail : produce
```

## Diccionario y restricciones

| Tabla | Qué identifica una fila | Cómo se interpreta |
|---|---|---|
| `account` | UUID local. La pareja proveedor y sujeto es única. | Identidad, estado, referencia de clave y credenciales cifradas. Una cuenta ACTIVE exige ambos tokens y su vencimiento. |
| `avatar_cache` | Cuenta y UUID derivado de la dirección del remitente | Miniatura cifrada o ausencia cacheada. Las fechas controlan caducidad y retirada. |
| `inbox_state` | Cuenta y carpeta lógica | Nombre remoto, UIDVALIDITY, cobertura de UID, paginación y última sincronización. Puede existir una fila por cada una de las tres carpetas. |
| `mail` | UUID local | Un mensaje remoto tiene UID y generación positivos, además de carpeta y nombre de buzón. El enviado local tiene dirección SENT y un `outbound_id`. Un cuerpo NULL indica que solo se conserva el encabezado. |
| `mail_recipient` | Mensaje y clave de dirección | Dirección, nombre opcional y rol TO, CC o BCC. Para filas protegidas, la clave de búsqueda es un HMAC ligado a la cuenta y al mensaje. |
| `outbox_message` | UUID del intento de envío | ID de mensaje SMTP único y estable, asunto, cuerpo, estado duradero y último código de error. Permite terminar el registro local tras una interrupción. |
| `outbox_recipient` | Intento y clave de dirección | Dirección y rol del destinatario en el intento de envío. La aplicación exige destinatarios al preparar el intento. |
| `outbox_attachment_fingerprint` | UUID del intento | Huella cifrada para comprobar que un reintento conserva los mismos adjuntos. La fila se elimina en cascada con el intento. |

El índice único parcial de correo remoto abarca `(id_account, direction, mailbox_name, uid_validity, remote_uid)` para filas con UID. Un mismo UID puede aparecer en dos carpetas. Las referencias a cuenta y a destinatarios usan borrado en cascada. El enlace opcional y único `mail.outbound_id` usa RESTRICT para proteger el intento de envío. Los tiempos enteros se guardan en milisegundos desde la época Unix.

## Evolución del esquema y vida de los datos

| Versión | Cambio |
|---|---|
| 2 | `body_format` distingue texto anterior y sobre JSON cifrado con texto y HTML. La versión de las referencias de imágenes se guarda dentro del sobre. |
| 3 | `avatar_cache` incorpora las miniaturas y su caducidad. |
| 4 | `metadata_version` permite cifrar de forma reanudable el asunto, el remitente, el ID de mensaje recibido y los datos de destinatarios. Cada fila se confirma junto con sus destinatarios. |
| 5 | Se separan carpetas e identidades remotas y se reconstruyen las tablas afectadas dentro de una transacción, conservando los cuerpos cifrados y los envíos previos. |
| 6 | Se añade la huella de los adjuntos para los nuevos intentos que incluyan archivos. |
| 7 | El archivo de mensajes sin UID se vincula por cuenta. Sus encabezados y cuerpos se cifran por separado. La reautorización sustituye la identidad provisional. |

La identidad de cuenta, los nombres de carpeta, UID, fechas, indicadores, estados e ID SMTP de outbox siguen siendo datos operativos visibles. Las claves de cuenta se guardan en el almacén del sistema. Los índices parciales de `metadata_version=0` permiten localizar los registros por migrar. [Persistencia y seguridad](../../arquitectura/persistencia-y-seguridad.md)

El correo descargado, sus estados, los cursores y las fotos se conservan entre aperturas. Bajo presión de espacio puede retirarse el cuerpo regenerable de cualquier carpeta remota. La copia local confirmada de un envío permanece protegida. [Política de almacenamiento](../../desarrollo/descarga-y-limpieza.md)
