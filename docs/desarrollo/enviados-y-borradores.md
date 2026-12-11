# Enviados y Borradores

Desde el 16 de noviembre de 2026, el menú permite consultar **Bandeja de Entrada**, **Enviados** y **Borradores** con la misma pantalla, filas, lector y controles. La carpeta activa se destaca en el menú y aparece como título de la lista.

## Qué consulta Evermail

Cada opción abre directamente la carpeta correspondiente del proveedor mediante IMAP. No descarga la bandeja completa para buscar mensajes enviados. Si el proveedor conserva tres enviados de hace años, esos tres pueden aparecer al abrir Enviados, independientemente de cuántos correos recibidos existan.

La primera página solicita hasta 50 encabezados. **Cargar 50 más** pide la página anterior de esa misma carpeta. Los cuerpos se precargan progresivamente con el trabajador existente; las imágenes externas se solicitan al abrir el mensaje según Configuración. **Anterior/Siguiente** recorre solamente los mensajes ya cargados de la carpeta actual. El botón de regreso del lector vuelve a esa carpeta.

La identificación usa los atributos IMAP `\Sent` y `\Drafts`, independientes del idioma del nombre. Cuando faltan, se comprueban nombres exactos conocidos de Gmail y Microsoft. Si no se encuentra una carpeta inequívoca, Evermail informa del problema; no sustituye sus resultados por los de Entrada.

## Borradores y enviados locales

**Borradores muestra los mensajes guardados por el proveedor para consulta.** Abrirlos no los modifica, envía ni marca como leídos en el servidor. Todavía no permite retomar su edición ni sincroniza con el proveedor el contenido del editor de Evermail. Cambiar de carpeta conserva el texto que se estaba redactando en ese editor.

Actualizar vuelve a consultar los encabezados del proveedor. En Borradores se invalida el cuerpo previamente descargado de los mensajes inspeccionados, para recuperar el contenido actualizado. Los mensajes retirados de un intervalo consultado dejan de aparecer en la copia local.

Enviados muestra la carpeta del proveedor. Los registros de envío creados por Evermail se conservan por separado; no se insertan como duplicados en esta lista ni se presupone que SMTP cree una copia en la carpeta del proveedor.

## Búsqueda en la carpeta activa

Para buscar, escribe un asunto, nombre o dirección en la carpeta activa y pulsa **Intro** o la lupa. Evermail muestra hasta 50 coincidencias recientes de la carpeta del proveedor. Si la consulta remota falla por conexión o tiempo de espera, se buscan coincidencias en los encabezados guardados. Borra el texto o pulsa **Esc** en el buscador para volver a la lista anterior con sus páginas ya cargadas.

## Caché, aislamiento y cierre

Los identificadores y cursores incluyen cuenta, tipo de carpeta, nombre remoto, UIDVALIDITY y UID. Un cambio de generación o de carpeta remota invalida únicamente su caché. Al cambiar de vista se cancelan las solicitudes visuales anteriores, se descartan sus resultados tardíos y se vacía la cola pendiente de precarga. Una descarga que ya está activa puede tardar en terminar antes de atender la siguiente consulta.

El esquema local 5 separa los estados de las carpetas y conserva el cifrado de asuntos, remitentes, destinatarios y cuerpos. La migración mantiene las identidades, claves, registros de envío, estados y contenido cifrado existente dentro de una transacción. Los nombres de carpeta forman parte de los metadatos operativos visibles.

Cerrar y reabrir Evermail conserva los encabezados, cuerpos descargados, cursores y vistos. Las tres carpetas comparten el límite de 100 cuerpos regenerables y el presupuesto total de 2.000.000.000 bytes. La limpieza regulada por esos límites puede retirar cuerpos regenerables y conservar sus encabezados. Evermail protege los enviados locales y los envíos pendientes. Los mensajes originales se conservan en el proveedor.

No hay variables de configuración nuevas ni cambios necesarios en `.env`. No se ha generado un instalador ni un ejecutable distribuible.

## Verificación

Con Java 21.0.13, `gradlew.bat test assemble verifyMailRuntime --no-daemon`: **276 pruebas aprobadas**, sin fallos, errores ni omisiones; compilación y arranque modular correctos.

Las pruebas cubren aislamiento de UIDs entre carpetas, paginación, cambios de UIDVALIDITY y nombre remoto, borradores actualizados o eliminados, conservación de envíos locales, migración, presupuesto de cuerpos, cancelación y resultados tardíos. Las pruebas de interfaz comprueban el menú, título, controles y regreso desde el lector; las capturas están en `build/ui-previews/runtime-sent.png` y `build/ui-previews/runtime-drafts.png`.

Se usan transportes simulados y bases temporales. Esto no sustituye una comprobación de las carpetas expuestas por cada cuenta real de Gmail o Microsoft.
