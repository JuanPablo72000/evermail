package com.juanpablo.evermail.application;

import com.juanpablo.evermail.exception.*;

/** Safe user-facing information. Never exposes exception messages, credentials or mail bodies. */
public record OperationError(ErrorCode code, String message) {
    public static OperationError from(Exception failure) {
        ErrorCode code = failure instanceof EvermailException domain ? domain.getErrorCode()
                : failure instanceof InterruptedException ? ErrorCode.CANCELLED : null;
        if (code == null) return new OperationError(null, "No se pudo completar la operación.");
        if (code == ErrorCode.IMAP_CONNECTION_FAILED || code == ErrorCode.IMAP_FETCH_FAILED) {
            return new OperationError(code, inboxMessage(failure, code));
        }
        if (code == ErrorCode.SMTP_CONNECTION_FAILED) {
            return new OperationError(code, smtpMessage(failure));
        }
        String message = switch (code) {
            case GOOGLE_CONFIGURATION_MISSING -> "Falta la configuración de Google para este usuario de Windows. Pide al administrador que configure Google en Evermail.";
            case OAUTH_CLIENT_REJECTED -> "El proveedor rechazó las credenciales de la aplicación. Revisa el registro OAuth de Evermail.";
            case OAUTH_PROVIDER_ERROR -> "El proveedor no concedió acceso. Vuelve a iniciar sesión y comprueba los permisos de la cuenta.";
            case OAUTH_CONNECTION_FAILED -> "No se pudo conectar con el servicio de inicio de sesión. Revisa tu conexión e inténtalo de nuevo.";
            case OAUTH_TOKEN_EXCHANGE_FAILED -> "El proveedor no pudo completar el inicio de sesión después de la autorización. Vuelve a intentarlo.";
            case OAUTH_REFRESH_FAILED -> "No se pudo renovar el acceso al correo. Inténtalo más tarde o vuelve a autorizar la cuenta.";
            case OAUTH_TOKEN_INVALID, OAUTH_USERINFO_FAILED -> "No se pudo verificar tu identidad. Comprueba la fecha y hora del equipo y vuelve a iniciar sesión.";
            case OAUTH_BROWSER_UNAVAILABLE -> "No se pudo abrir el navegador. Comprueba el navegador predeterminado de Windows.";
            case OAUTH_STATE_MISMATCH -> "La respuesta no corresponde al inicio de sesión actual. Cierra la pestaña y vuelve a intentarlo.";
            case OAUTH_MAIL_PERMISSION_MISSING -> "El proveedor no concedió los permisos de correo necesarios. Vuelve a iniciar sesión y autoriza el acceso al buzón y el envío.";
            case CANCELLED -> "La operación fue cancelada.";
            case LOCAL_TIMEOUT, NETWORK_TIMEOUT, OAUTH_TIMEOUT -> "La operación superó el tiempo de espera.";
            case REAUTH_REQUIRED, OAUTH_INVALID_CREDENTIALS, OAUTH_TOKEN_EXPIRED -> "Vuelve a autorizar tu cuenta.";
            case CONFIG_INVALID -> "Revisa la configuración del proveedor de correo.";
            case INVALID_RECIPIENT -> "Revisa los destinatarios y los campos del correo.";
            case ATTACHMENT_NOT_FOUND -> "No se pudo leer un adjunto. Comprueba que los archivos sigan disponibles o vuelve a seleccionarlos.";
            case ATTACHMENT_TOO_LARGE -> "Los adjuntos superan el límite total de 15 MiB por correo.";
            case ATTACHMENT_COUNT_EXCEEDED -> "Puedes adjuntar hasta 20 archivos por correo.";
            case ATTACHMENT_INVALID_NAME -> "Un adjunto tiene un nombre inválido. Cámbiale el nombre y vuelve a seleccionarlo.";
            case ATTACHMENT_CHANGED -> "Un adjunto cambió durante la lectura. Cierra el programa que lo está editando y vuelve a enviar.";
            case IDEMPOTENCY_CONFLICT -> "El correo cambió desde el intento anterior. Si modificaste un archivo, quítalo y vuelve a adjuntarlo.";
            case DELIVERY_UNKNOWN -> "No se pudo confirmar el envío. Comprueba el correo antes de volver a enviarlo.";
            case LOCAL_SAVE_PENDING -> "El guardado local está pendiente. No vuelvas a enviar el correo.";
            case SESSION_UNAVAILABLE -> "La sesión no está disponible para esta operación.";
            case MAIL_NOT_FOUND -> "El correo ya no está disponible.";
            case IMAP_FOLDER_NOT_FOUND -> "El proveedor no expone una carpeta identificable para esta vista. Comprueba su disponibilidad por IMAP.";
            case CURSOR_INVALID -> "La carpeta cambió en el proveedor. Pulsa Actualizar para volver a cargarla.";
            case STORAGE_LIMIT_REACHED -> "No hay espacio suficiente dentro del límite de 2 GB de Evermail o en el disco. No se guardaron datos nuevos. Libera espacio y vuelve a intentarlo.";
            case DB_CONNECTION_FAILED, DB_QUERY_FAILED, DB_MIGRATION_FAILED,
                    CRYPTO_OPERATION_FAILED, KEY_NOT_FOUND -> "No se pudo acceder al almacenamiento local.";
            default -> "No se pudo completar la operación de correo.";
        };
        return new OperationError(code, message);
    }

    private static String smtpMessage(Exception failure) {
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof jakarta.mail.AuthenticationFailedException)
                return "El servidor rechazó la autorización para enviar. Revisa los permisos de correo y que la cuenta permita SMTP con OAuth.";
            if (cause instanceof jakarta.mail.NoSuchProviderException)
                return "Falta el componente SMTP en esta instalación de Evermail.";
            if (cause instanceof java.net.UnknownHostException)
                return "No se pudo localizar el servidor de envío. Revisa tu conexión a Internet y la configuración DNS.";
            if (cause instanceof javax.net.ssl.SSLException)
                return "No se pudo establecer una conexión segura con el servidor de envío. Revisa la fecha del equipo y la conexión.";
            if (cause instanceof java.net.SocketTimeoutException)
                return "El servidor de envío superó el tiempo de espera al conectar.";
            if (cause instanceof java.net.ConnectException)
                return "No se pudo conectar al servidor SMTP. Revisa si la red permite conexiones salientes al puerto 587.";
        }
        return "No se pudo conectar o autorizar el envío. Revisa la conexión y el acceso SMTP con OAuth de tu cuenta.";
    }

    private static String inboxMessage(Exception failure, ErrorCode code) {
        // Classify causes only; server messages may contain account data or credentials.
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof jakarta.mail.AuthenticationFailedException)
                return "El servidor rechazó el acceso al buzón. Revisa los permisos de correo y que tu cuenta permita IMAP.";
            if (cause instanceof jakarta.mail.NoSuchProviderException)
                return "Falta el componente IMAP en esta instalación de Evermail. Es necesario revisar cómo se inicia la aplicación.";
            if (cause instanceof java.net.UnknownHostException)
                return "No se pudo localizar el servidor de correo. Revisa tu conexión a Internet y la configuración DNS.";
            if (cause instanceof javax.net.ssl.SSLException)
                return "No se pudo establecer una conexión segura con el servidor de correo. Revisa el certificado, la fecha del equipo y la conexión.";
            if (cause instanceof java.net.SocketTimeoutException)
                return "El servidor de correo superó el tiempo de espera. Pulsa Actualizar para reintentar.";
            if (cause instanceof java.net.ConnectException)
                return "No se pudo conectar al servidor IMAP. Revisa la red y si el puerto 993 está bloqueado.";
        }
        return code == ErrorCode.IMAP_CONNECTION_FAILED
                ? "No se pudo abrir el buzón (IMAP_CONNECTION_FAILED). Revisa la conexión y el acceso IMAP de tu cuenta."
                : "No se pudieron descargar los correos (IMAP_FETCH_FAILED). Pulsa Actualizar para reintentar.";
    }
}
