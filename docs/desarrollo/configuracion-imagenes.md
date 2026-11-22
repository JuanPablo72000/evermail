# Configuración de imágenes externas

El menú lateral muestra Bandeja de Entrada, Enviados, Borradores, Calendario y Configuración, en ese orden. Configuración reemplaza el acceso de Notas y abre una ventana emergente.

**Descargar imágenes externas automáticamente** está activado por defecto. Al abrir un correo con imágenes externas, Evermail muestra primero el cuerpo y después solicita las imágenes mediante el proxy, con las validaciones y límites de seguridad existentes.

La casilla guarda los cambios inmediatamente; «Listo», Escape o cerrar la ventana conserva la elección. La preferencia se aplica a Evermail en este usuario de Windows y se mantiene al reiniciar o cambiar de cuenta. Se almacena en `%APPDATA%/Evermail/image-settings.properties`; no necesita cambios en `.env`.

Al desactivarla, se cancelan las solicitudes pendientes. Las imágenes ya cargadas no desaparecen y una solicitud que ya llegó al servidor no puede deshacerse. Los nuevos correos muestran «Cargar imágenes externas» para autorizar únicamente ese mensaje. Alternar entre texto y formato no descarga imágenes mientras la opción esté desactivada.

Al activarla con un correo abierto en formato HTML, se solicitan sus imágenes pendientes. Pasar a texto cancela las descargas; volver a formato las reanuda si la opción automática está activada. Si una imagen falla, se conserva el cuerpo y se permite reintentar la carga manualmente.

El proxy oculta la IP del usuario al servidor de imágenes, pero una URL de seguimiento aún puede identificar al destinatario. La opción automática prioriza la comodidad por decisión del usuario; desactivarla evita las solicitudes automáticas de seguimiento.

## Verificación

`gradlew.bat test assemble verifyMailRuntime --no-daemon`, con Java 21: **262 pruebas aprobadas**, sin fallos ni pruebas omitidas; compilación y arranque modular correctos. Se verificaron la carga automática predeterminada, la carga manual al desactivarla, la cancelación y el rechazo de resultados antiguos, el guardado entre aperturas, la conservación de la preferencia ante un fallo de escritura y el orden de los botones. Las pruebas usan preferencias temporales y no modifican `.env` ni cuentas reales.

Se revisaron visualmente las capturas del [diálogo de Configuración](../../build/ui-previews/runtime-settings.png) y del [menú reordenado](../../build/ui-previews/main-1280.png).
