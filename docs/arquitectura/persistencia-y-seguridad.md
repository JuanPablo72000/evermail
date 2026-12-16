# Persistencia, identidad y seguridad

Esta guía conecta cuatro decisiones que suelen resultar confusas al estudiar el código: separar DAO y repositorios, almacenar claves fuera de SQLite, distinguir OAuth de protocolos de correo y conservar estados intermedios recuperables.

## DAO, repositorio y transacción no son lo mismo

Un DAO sabe consultar filas JDBC. Un repositorio sabe qué cuenta y qué objeto representan, cuándo cifrar y qué cambios deben ser atómicos. `TransactionManager` posee el acceso serializado a una conexión y confirma o revierte el bloque de escritura.

Por ejemplo, guardar una página de bandeja implica encabezados, destinatarios y cobertura de UID. Si se guardara la cobertura antes de terminar los destinatarios, una interrupción podría hacer creer que una página incompleta ya está disponible. El bloque transaccional evita ese estado parcial.

La red se realiza fuera de las transacciones SQL. Sin embargo, puede estar dentro del bloqueo por cuenta de `AccountCoordinator`; son protecciones diferentes. Una evita cambios SQL parciales, la otra evita operaciones incompatibles sobre la cuenta.

El código también usa `Sql` directamente desde repositorios. La separación no significa que cada sentencia tenga obligatoriamente un método de DAO. Los detalles físicos y los límites de los CHECK están en el [ER](../datos/diagramas/er-diagram.md).

## Qué se cifra y por qué importa el contexto

Evermail usa AES-256-GCM para tokens, cuerpos, fotos y metadatos privados de mensajes y destinatarios. La identidad de cuenta, las fechas, carpetas, UID, estados y el ID SMTP generado para outbox siguen visibles. Los índices de destinatarios protegidos se calculan con HMAC-SHA-256 por cuenta y registro.

GCM produce datos cifrados y una etiqueta que permite detectar alteraciones. Cada operación utiliza un nonce aleatorio de 12 bytes. `CryptoContext` aporta datos autenticados adicionales: cuenta, registro y campo. Si se copia el cuerpo cifrado de un correo a otro identificador, la verificación no debería aceptarlo como contenido del segundo.

Por esa razón `commitSent` no copia literalmente el ciphertext de outbox a mail: descifra y vuelve a cifrar para el contexto del registro SENT. Las versiones del sobre permiten distinguir formatos; un error de autenticidad no se interpreta automáticamente como un formato antiguo.

`KeyStoreService` ofrece crear, leer y eliminar una clave identificada por `key_ref`. `OsKeyStoreService` adapta ese contrato al almacén del sistema. La clave no se sustituye silenciosamente si falta: una clave nueva no podría recuperar datos cifrados con la anterior. Renovar OAuth o reautorizar la misma identidad conserva la clave de cuenta.

## OAuth no es IMAP ni SMTP

OAuth obtiene autorización y tokens. OIDC valida la identidad mediante ID token: emisor, audiencia, firma, expiración y nonce. PKCE vincula el código al intento que lo inició, y state protege la correspondencia del callback. El navegador del sistema realiza el acceso; Evermail no pide la contraseña del correo en un formulario propio.

Después, IMAP y SMTP utilizan el access token mediante XOAUTH2. Haber iniciado sesión no prueba por sí solo acceso al buzón ni permiso de envío. Los scopes, el tipo de cuenta y la configuración del proveedor pueden permitir una operación y rechazar otra. Por eso `MailDiagnostics` separa renovación, lectura IMAP y autenticación SMTP.

El margen de renovación es 60 s. `ensureCredentials` vuelve a comprobar credenciales bajo bloqueo de cuenta para evitar renovaciones incompatibles. Una cuenta que requiere autorización puede conservar sus claves; eso no autoriza seguir conectando con credenciales rechazadas.

La configuración paso a paso está en [OAuth](../desarrollo/configuracion-oauth.md). Esa guía explica qué debe configurar la persona; este documento explica el propósito de la arquitectura.

## Alta y eliminación recuperables

Crear una fila SQLite y crear una clave en el almacén del sistema no forman una sola transacción. El alta registra PROVISIONING, crea la clave y activa la cuenta con tokens cifrados. Si falla, intenta compensar lo creado; si la compensación queda incompleta, el arranque recupera el estado.

Logout marca DISCONNECTING antes de retirar clave y datos. Esto evita que una cuenta parcialmente desconectada se trate como ACTIVE. El arranque vuelve a procesar PROVISIONING y DISCONNECTING. El estado visible de sesión y el estado persistente de cuenta son conceptos relacionados pero distintos.

## Migración y limpieza

El esquema 7 conserva los cuerpos de las cuentas actuales. Los nuevos mensajes recibidos y enviados comparten un formato cifrado. Las copias anteriores se interpretan al leerlas. Las aplicaciones que admiten hasta el esquema 6 rechazan la nueva base.

Cuando existe correo del prototipo sin UID, la migración recupera las cuentas y convierte los mensajes de uno en uno. Cada encabezado y cuerpo queda cifrado y vinculado a la cuenta en `archived_mail`, separado de la paginación IMAP. Si se interrumpe, el siguiente arranque omite los registros ya convertidos. El esquema pasa a 7 al comprobar la cobertura del archivo. Si las tablas originales contienen estructuras adicionales, como borradores o adjuntos antiguos, se conservan para evitar pérdidas. Cerrar sesión retira los registros de esa cuenta y sus claves.

`SqliteStorage` usa journal DELETE, temporales SQL en memoria, `auto_vacuum=FULL` y `max_page_count`. La conversión de una base anterior con VACUUM necesita espacio de trabajo. `StorageBudget` mide instalación y datos. `TransactionManager` reserva y, cuando es necesario, retira fotos y cuerpos remotos. El lector activo y las reservas vigentes protegen cuerpos durante la operación. El límite total es de 2.000.000.000 bytes.

La limpieza de ventana conserva cuenta, claves y envíos; logout elimina los datos de la cuenta. Ninguna de estas operaciones borra correos originales de Google o Microsoft. Véase [sesión y cierre](sesion-y-concurrencia.md).

Fuentes: [SecurityUtil](../../src/main/java/com/juanpablo/evermail/util/SecurityUtil.java), [AuthService](../../src/main/java/com/juanpablo/evermail/service/AuthService.java), [TransactionManager](../../src/main/java/com/juanpablo/evermail/repository/TransactionManager.java), [DatabaseMigrator](../../src/main/java/com/juanpablo/evermail/repository/DatabaseMigrator.java).
