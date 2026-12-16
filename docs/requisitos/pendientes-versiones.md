# Pendientes para futuras versiones

Acuerdos registrados con el usuario el 27 de septiembre de 2026. Este documento conserva decisiones de alcance; no indica que las funciones estén implementadas.

## Alcance de la versión 1.0 — 4 de noviembre de 2026

- Límite total de 2 GB con limpieza automática de cuerpos antiguos de la caché local. Incluye aplicación, datos y reserva de operación; no elimina correos del proveedor ni enviados.
- Botones Anterior/Siguiente funcionales dentro de la bandeja cargada. No descargan una página adicional automáticamente.
- Las demás funciones pendientes pasan a futuras versiones. Microsoft continúa pendiente de resolver; la versión de uso personal se basa en los flujos confirmados con Google.
- No se genera todavía ejecutable `.exe` ni instalador.

## Futuras versiones

Actualización del 6 de noviembre de 2026: las fotos de remitentes disponibles en
los contactos de Google se incorporan al alcance autorizado. Véase la
[guía de fotos de remitentes](../desarrollo/fotos-remitentes.md). Las fotos de la
cuenta propia y la integración de fotos con Microsoft siguen pendientes.

- La descarga de otros formatos además de PDF, JPEG, PNG, GIF y WebP, el tamaño por tarjeta y la conservación de archivos en futuros borradores persistentes quedan pendientes. El editor de correo nuevo permite seleccionar y soltar archivos, verlos como tarjetas y quitarlos antes de enviar. [Manual de uso](../manual/es.md#guía-de-uso)
Desde el 16 de noviembre, **Enviados** y **Borradores** permiten consultar esas carpetas en el proveedor. [Funcionamiento y límites](../desarrollo/enviados-y-borradores.md)

## Fix futuro, no crítico

- Revisar el error al repetir una dirección en campos de destinatarios distintos (Para, CC y CCO). El comportamiento deseado aún está por definir.

## Conservación de datos al cerrar sesión

- No borrar inmediatamente la información local de una cuenta cuando el usuario cierre sesión, para reducir la fricción al volver a iniciar sesión.
- Contemplar un plazo de conservación por cuenta de correo: borrar los datos después de un período sin iniciar sesión con esa cuenta específica.
- Dejar por definir la duración del plazo y si la política será fija o configurable por el usuario en una versión futura. No se ha acordado todavía un plazo concreto ni la versión de implementación.
- Conservar datos no implica mantener la sesión iniciada.

## Alcance de la versión actual

- Envío de mensajes con cuerpo de texto plano y adjuntos opcionales. El rectángulo del editor acepta archivos en toda su superficie. [Requisitos del sistema](requisitos-del-sistema.md#rf-07--redactar-y-enviar-correo)
- Campos de redacción acordados: De, Para, CC, CCO, Asunto y Mensaje.
- Mostrar CC y CCO mediante botones desplegables fue una sugerencia, no una decisión confirmada.
