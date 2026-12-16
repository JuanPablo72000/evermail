# Documentación de Evermail

**[Manual de Evermail en español](manual/es.md) · [Evermail handbook in English](manual/en.md)**

| Para encontrar | Abrir |
|---|---|
| Qué hace la aplicación, cómo configurarla y dónde empezar a leer el código | [Español](manual/es.md) · [English](manual/en.md) |
| JDK, dependencias, lenguajes, herramientas y versiones | [Inventario bilingüe](manual/tecnologias.md) |
| Qué clase interviene en un flujo | [Mapa de paquetes](arquitectura/README.md) · [Flujos de la ventana](desarrollo/flujos-evermail.md) |
| Campos, claves y relaciones del esquema 6 | [Modelo entidad-relación y diccionario](datos/diagramas/er-diagram.md) |
| Tipos, firmas y contratos Java | Ejecutar `.\gradlew.bat javadoc` y abrir la referencia en [español](../build/docs/javadoc/index.html) o [inglés](../build/docs/javadoc/en/index.html) |
| Alcance, pruebas y funciones aplazadas | [Requisitos](requisitos/requisitos-del-sistema.md) · [Integración](pruebas/integracion.md) · [Pendientes](requisitos/pendientes-versiones.md) |

## Diagramas de clases

- [Modelos](arquitectura/diagramas/uml-model.md)
- [DAO y filas](arquitectura/diagramas/uml-dao.md)
- [Repositorios](arquitectura/diagramas/uml-repositories.md)
- [Servicios](arquitectura/diagramas/uml-service.md)
- [Fachadas](arquitectura/diagramas/uml-facade.md)
- [Arranque y lector independiente](arquitectura/diagramas/uml-controllers.md)
- [Coordinación de aplicación](arquitectura/diagramas/uml-application.md)
- [Presentación](arquitectura/diagramas/uml-presentation.md)
- [Navegación](arquitectura/diagramas/uml-navigation.md)
- [Interfaz JavaFX](arquitectura/diagramas/uml-ui.md)
- [Diagnóstico](arquitectura/diagramas/uml-diagnostics.md)
- [Configuración](arquitectura/diagramas/uml-config.md)
- [Utilidades](arquitectura/diagramas/uml-util.md)
- [Excepciones](arquitectura/diagramas/uml-exception.md)

## Guías para usar y configurar Evermail

- [Configurar OAuth y ejecutar la aplicación](desarrollo/configuracion-oauth.md)
- [Enviados y Borradores](desarrollo/enviados-y-borradores.md)
- [Adjuntos, envío y recuperación](arquitectura/envio-y-recuperacion.md)
- [Fotos de remitentes](desarrollo/fotos-remitentes.md)
- [Configuración de imágenes externas](desarrollo/configuracion-imagenes.md)
- [Configurar el proxy de imágenes](desarrollo/proxy-imagenes.md)
- [Formato y compatibilidad del lector](desarrollo/lector-correo.md)
- [Previsualizar la interfaz](desarrollo/previsualizar-interfaz.md)
- [Descarga y limpieza de sesión](desarrollo/descarga-y-limpieza.md)
- [Medición de tiempos de lectura](pruebas/tiempos-lectura.md)
- [Aceptación del MVP y comprobación de errores](pruebas/aceptacion-mvp.md)

## Mantenimiento

Los requisitos describen comportamientos esperados; las guías explican cómo
se implementan y por qué; las pruebas aportan evidencia. Se enlazan entre sí sin copiar
todos sus detalles. Los identificadores de requisitos se conservan al editar su
redacción y no se reutilizan para comportamientos distintos.
