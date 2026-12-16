# Envío, idempotencia y resultados inciertos

SMTP y SQLite no comparten una transacción. El servidor puede aceptar un correo y la aplicación perder la conexión o fallar antes de guardar esa confirmación. Ese intervalo explica la mayor parte de la complejidad del envío.

## Qué representa un intento

`ComposeDraft` conserva el texto y las rutas seleccionadas. `ComposeController` añade los archivos al borrador tanto desde el botón **Adjuntar** como al soltarlos en el rectángulo completo, incluidas las tarjetas y el espacio vacío. Cuando el formulario está editable, la zona se resalta mientras el arrastre es válido. Ambos gestos pasan por `MailPresenter.addAttachments`, que agrupa rutas repetidas y aplica el límite de 20 archivos. La transmisión empieza al pulsar **Enviar**. [Manual de uso](../manual/es.md#guía-de-uso)

`ComposeRequest` incorpora la cuenta y `submissionId`. Antes de conectar a SMTP, `MailSendService` lee los archivos con un límite combinado de 15 MiB. Un archivo inaccesible o que cambie durante la lectura produce un error y conserva el borrador editable. `OutboxRepository.prepare` normaliza los destinatarios y guarda el intento PENDING con el cuerpo cifrado y, cuando hay adjuntos, una huella cifrada que cubre su orden, nombres y contenido. Los bytes de los archivos se usan en memoria durante el envío. [Modelo de datos](../datos/diagramas/er-diagram.md)

Si vuelve a recibir el mismo identificador y contenido, reutiliza el intento. Si el contenido cambió, devuelve IDEMPOTENCY_CONFLICT. Esto es idempotencia local: no constituye una garantía de que cualquier servidor SMTP elimine duplicados por Message-ID.

## Recorrido normal

```mermaid
sequenceDiagram
    participant P as MailPresenter
    participant S as MailSendService
    participant R as OutboxRepository
    participant G as MailGateway
    participant T as SmtpSession
    P->>S: ComposeRequest mediante adaptador y coordinador
    S->>S: validar, obtener bloqueo y leer adjuntos
    S->>R: prepare
    R-->>S: PENDING
    S->>G: openSmtp y autenticar
    G-->>S: sesion
    S->>R: claim PENDING a SENDING
    S->>T: submit
    T-->>S: ACCEPTED
    S->>R: persistir ACCEPTED
    S->>R: commitSent
    R-->>S: RECORDED con UUID de la copia local
    S-->>P: SendResult mediante resultado asincrono
```

La conexión y autenticación ocurren **antes de claim**. Un fallo anterior a transmitir deja PENDING y permite reintentar conscientemente el mismo intento. Después de claim, una excepción de transmisión se considera conservadoramente UNKNOWN.

## Estados y acciones seguras

| Estado   | Significado                                                | Recuperación                                          |
| -------- | ---------------------------------------------------------- | ----------------------------------------------------- |
| PENDING  | Intento preparado, todavía no reclamado para transmitir    | No se envía automáticamente al arrancar.              |
| SENDING  | Hay una transmisión reclamada cuyo resultado aún no consta | Tras reinicio se transforma en UNKNOWN.               |
| ACCEPTED | Se persistió que SMTP aceptó el mensaje                    | Se puede terminar el registro local sin repetir SMTP. |
| RECORDED | SENT y el estado del intento se confirmaron juntos         | Repetir el registro devuelve el mismo resultado.      |
| FAILED   | Rechazo confirmado sin entrega                             | Un nuevo intento requiere una acción explícita.       |
| UNKNOWN  | No hay certeza suficiente sobre el resultado               | No se reenvía automáticamente.                        |

El [diagrama de estados](diagramas/uml-service.md#estados-duraderos-del-envío) es la referencia visual de estas transiciones. ACCEPTED no significa leído por el destinatario ni siquiera llegada garantizada a su bandeja; significa aceptación del servidor SMTP.

## Dos fallos locales distintos

1. **SMTP acepta, pero falla guardar ACCEPTED.** La fila puede seguir SENDING. El servicio devuelve UNKNOWN con LOCAL_SAVE_PENDING. Al reiniciar, SENDING se recupera como UNKNOWN; repetir SMTP podría duplicar el correo.
2. **ACCEPTED se guarda, pero falla `commitSent`.** El servicio devuelve ACCEPTED con LOCAL_SAVE_PENDING. El arranque puede completar SENT y RECORDED sin enviar otra vez.

`commitSent` genera un identificador estable para SENT y recifra el cuerpo con el contexto de ese nuevo registro. Dentro de una transacción inserta el correo, sus destinatarios y cambia ACCEPTED a RECORDED. Si falla, revierte ese conjunto.

## Qué ve el usuario

Durante SENDING el formulario se bloquea. UNKNOWN o ACCEPTED con guardado pendiente conservan el texto y evitan un reenvío automático. Una operación asíncrona puede terminar sin excepción y aun así devolver UNKNOWN: la interfaz debe interpretar `SendResult`, no únicamente la finalización del futuro.

Cancelar o cerrar una ventana no puede deshacer un correo que ya llegó al servidor. Por eso el cierre espera a que el trabajador deje de usar recursos y el intento conserva un estado recuperable.

La vista Enviados consulta por IMAP la carpeta del proveedor. El registro local de `commitSent` pertenece al historial de intentos y se conserva aunque el proveedor no archive una copia. [Consulta de Enviados](../desarrollo/enviados-y-borradores.md)

El cuerpo saliente usa texto plano UTF-8. Si hay adjuntos, `SmtpMessage` construye un `multipart/mixed` con una parte por archivo y conserva los nombres y los bytes originales. CCO se incorpora al sobre SMTP. El presupuesto de la operación es de 60 s.

Fuentes: [MailSendService](../../src/main/java/com/juanpablo/evermail/service/MailSendService.java), [OutboxRepository](../../src/main/java/com/juanpablo/evermail/repository/OutboxRepository.java), [MailSessionProvider](../../src/main/java/com/juanpablo/evermail/service/MailSessionProvider.java). Pruebas: [servicios](../../src/test/java/com/juanpablo/evermail/service) y [repositorios](../../src/test/java/com/juanpablo/evermail/repository).
