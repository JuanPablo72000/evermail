# Fotos de perfil y de remitentes de Google

La barra lateral muestra la foto de tu cuenta de Google. Evermail consulta
tu perfil directamente, aunque no tengas tu propia dirección en los contactos.
Si usas la imagen predeterminada de Google o la foto no está disponible,
verás tu inicial. Las cuentas de Microsoft conservan la inicial.

Evermail muestra las fotos disponibles de los remitentes en la bandeja y en el
lector. Si no hay foto, aparece la inicial. Esta función consulta los contactos
guardados y «Otros contactos» de tu cuenta de Google; no permite obtener la foto
de cualquier dirección ni reproduce necesariamente todas las fotos de Gmail.

## Activación

La configuración necesaria de Google está documentada en los comentarios de
[`.env.example`](../../.env.example), junto a las credenciales de Google.

Inicia Evermail y carga la bandeja. Si tu sesión anterior no tiene permiso de
contactos, aparecerá un aviso con **Volver a autorizar**. Pulsa el botón y
acepta los permisos en Google. No necesitas cerrar sesión ni borrar tu cuenta.

No hay credenciales ni variables nuevas que completar en `.env`. Reutilizamos
el cliente OAuth del proyecto. Añadir los permisos en la consola no los concede
por sí solo al token guardado: también debes aceptar la nueva autorización.
Si no aceptas contactos, puedes continuar usando el correo. Tu propia foto
depende del permiso de perfil que Evermail ya solicita al iniciar sesión.

## Comportamiento y límites

- La foto de tu cuenta tiene prioridad en la cola. Las filas visibles y el
  lector pueden solicitar fotos de hasta 100 remitentes en espera. Un trabajador
  independiente se ocupa de las fotos mientras se descargan los correos.
- Se solicitan únicamente direcciones y fotos. Se compara la dirección completa,
  sin eliminar puntos ni etiquetas `+`. Las fotos predeterminadas se omiten.
- Cada directorio de Google se pagina hasta 10 páginas de 1.000 contactos, con un
  máximo de 10.000 direcciones con foto por fuente. Una colección mayor puede
  tener remitentes sin foto en Evermail. Los directorios se renuevan aproximadamente
  cada hora al consultar; no se mantiene una sincronización continua.
- Se validan PNG, JPEG y GIF, con un máximo de 1 MiB descargado por foto y límites
  de dimensiones. Solo se conserva una miniatura PNG de 96×96, sin animación.
- Hay hasta 128 resultados en memoria y 128 filas en SQLite. Las fotos caducan
  tras un día; las ausencias, tras 10 minutos. Los errores transitorios tienen
  una espera mínima de un minuto. **Actualizar** permite volver a solicitar los
  resultados visibles respetando esas caducidades, sin reintentos continuos.
- La caché en disco se cifra con la clave de la cuenta y forma parte de los 2 GB
  totales. Bajo presión se eliminan fotos antes que cuerpos. Una foto nueva no
  elimina cuerpos para conseguir espacio; puede mantenerse la inicial si no cabe.
- Cerrar la ventana limpia la caché de fotos y bandeja. Cerrar sesión elimina los
  datos de la cuenta. Las fotos no se conservan entre ejecuciones como archivo
  personal de contactos.
- Los tokens se envían solo a `people.googleapis.com`. Las fotos se descargan
  sin token desde HTTPS de `googleusercontent.com`, sin seguir redirecciones.
  No se usan servicios externos de avatares ni el proxy de imágenes de mensajes.

## Si no aparece una foto

La persona puede no estar en tus contactos, no tener una foto accesible, usar una
dirección distinta, o devolver Google una imagen predeterminada. También puede
haber un límite de API, un fallo de conexión o falta de espacio. Se mantienen las
iniciales y la lectura sigue funcionando. Si Google indica que falta permiso,
Evermail ofrece volver a autorizar; si People API está deshabilitada, revisa la
consola de Google y después vuelve a actualizar.

Al pasar el cursor por las iniciales se indica si Google no ofrece una foto para
esa dirección, si falta autorización o si la consulta falló temporalmente.
La ausencia de coincidencias no se resuelve concediendo de nuevo los mismos permisos.

## Verificación

Las pruebas locales usan transportes simulados, cuentas de prueba y SQLite
temporal. Cubren paginación, coincidencias exactas, permisos parciales, límites,
validación raster, cifrado, aislamiento, migración desde el esquema 2, cancelación,
conservación de cuerpos y actualización de los avatares JavaFX. No consultan tus
contactos ni sustituyen la comprobación final con tu cuenta autorizada.

Verificación local con Java 21: `gradlew.bat test assemble`.
La [comprobación con Google](../pruebas/fotos-remitentes.md) distingue los permisos
concedidos de la cobertura real de fotos en una bandeja.

Referencias oficiales: [configurar consentimiento](https://developers.google.com/workspace/guides/configure-oauth-consent),
[listar contactos](https://developers.google.com/people/api/rest/v1/people.connections/list)
y [listar otros contactos](https://developers.google.com/people/api/rest/v1/otherContacts/list).

## Logos BIMI en la bandeja de entrada

Evermail solicita los indicadores BIMI en segundo plano conforme aparecen las filas visibles de la bandeja de Gmail. La foto de contacto o las iniciales sirven de respaldo mientras llega el resultado y cuando el mensaje carece de un indicador compatible.

Esta integración utiliza los indicadores incrustados en `BIMI-Indicator`. La lectura usa la conexión IMAPS autenticada de Gmail y pide solo las cabeceras necesarias con `BODY.PEEK`. El resultado de `mx.google.com` debe corresponder a la entrega SMTP de la cuenta activa, con un remitente único, DMARC y BIMI aprobados para su dominio exacto, validación de la autoridad y un sufijo SHA-256 de al menos 128 bits que coincida con el indicador. Una cabecera duplicada o un resultado ambiguo hace que se conserve el respaldo. La confianza en los resultados de la entrega depende del servidor receptor. El logo funciona como avatar visual.

Evermail dibuja una miniatura de 64×64 con trazados, formas estáticas y degradados lineales del mismo SVG. La entrada XML tiene deshabilitadas las entidades externas y se aplican límites de bytes, profundidad, segmentos, degradados y consultas. Las imágenes vinculadas, las referencias externas, los scripts, las animaciones y los estilos quedan fuera del perfil admitido. El cliente solicita el indicador incrustado al servidor IMAP y omite `BIMI-Location`. Las miniaturas se comparten por contenido en una caché acotada. La llegada de un logo solo cambia el avatar de las filas correspondientes. Salir de la bandeja cancela las consultas pendientes.

La modalidad incrustada utiliza el indicador y la validación que Gmail entrega en las cabeceras de IMAP. Las cuentas de Microsoft presentan la inicial del remitente.

[Formato y validación BIMI](https://datatracker.ietf.org/doc/draft-brand-indicators-for-message-identification/) y [confianza en resultados de autenticación](https://datatracker.ietf.org/doc/html/rfc8601).

## Descarga automática de logos publicados

Cuando la entrega de Gmail acredita DMARC para el dominio exacto del remitente, Evermail utiliza un indicador BIMI incrustado válido o consulta el registro público `default._bimi` por medio del proxy configurado. El proxy recibe el dominio, consulta BIMI y la política DMARC, y obtiene el SVG publicado mediante HTTPS. La búsqueda de varias filas comparte consultas de cabeceras y reutiliza resultados por dominio. El archivo pasa por el mismo análisis restringido de trazados que un indicador incrustado.

El descubrimiento usa el selector predeterminado. Cuando el subdominio del remitente carece de registro BIMI, el proxy consulta el dominio organizacional según la lista de sufijos públicos, incluidos los sufijos de servicios compartidos. Para mostrar el indicador se requiere una política DMARC de cuarentena o rechazo y una URL de logo `l=`. Un registro local que declina publicar se respeta. El indicador publicado se muestra como avatar. Los registros con solo `a=` y la validación de certificados de marca quedan fuera de esta modalidad. Ante una publicación ausente, un fallo o un formato incompatible, se muestran la foto del contacto o las iniciales.

La descarga automática requiere la versión del proxy que acepta `bimiDomain` en el endpoint de imágenes existente. Reutiliza la URL y clave ya configuradas. El proxy restringe los destinos a HTTPS público sin redirecciones y limita la respuesta BIMI a 32 KiB. Evermail mantiene hasta dos consultas de logos simultáneas en su propio hilo de trabajo y entrega cada resultado disponible sin esperar al resto del lote. También conserva temporalmente los resultados para evitar repetir consultas al desplazarse.

La comprobación de cabeceras `gradlew.bat diagnoseAvatars --args=--bimi` compara las consultas IMAP individuales y agrupadas con una muestra de solo lectura. Los recuentos cubren mensajería y los dominios aptos para consulta, sin revelar direcciones, cuerpos o credenciales. [Descubrimiento y validación BIMI](https://datatracker.ietf.org/doc/html/draft-brand-indicators-for-message-identification)
