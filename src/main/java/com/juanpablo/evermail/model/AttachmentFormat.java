package com.juanpablo.evermail.model;

import java.util.Locale;

/** Maps the filename extension to a MIME type and a packaged file icon. */
public record AttachmentFormat(String mediaType, String icon) {
    public static AttachmentFormat forName(String name) {
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return switch (extension) {
            case "pdf" -> new AttachmentFormat("application/pdf", "pdf");
            case "doc", "dot" -> new AttachmentFormat("application/msword", "doc");
            case "docx" -> new AttachmentFormat("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "doc");
            case "dotx" -> new AttachmentFormat("application/vnd.openxmlformats-officedocument.wordprocessingml.template", "doc");
            case "docm" -> new AttachmentFormat("application/vnd.ms-word.document.macroEnabled.12", "doc");
            case "dotm" -> new AttachmentFormat("application/vnd.ms-word.template.macroEnabled.12", "doc");
            case "odt" -> openDocument("text", "doc");
            case "ott" -> openDocument("text-template", "doc");
            case "xls", "xlt" -> new AttachmentFormat("application/vnd.ms-excel", "xls");
            case "xlsx" -> new AttachmentFormat("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xls");
            case "xltx" -> new AttachmentFormat("application/vnd.openxmlformats-officedocument.spreadsheetml.template", "xls");
            case "xlsm" -> new AttachmentFormat("application/vnd.ms-excel.sheet.macroEnabled.12", "xls");
            case "xlsb" -> new AttachmentFormat("application/vnd.ms-excel.sheet.binary.macroEnabled.12", "xls");
            case "xltm" -> new AttachmentFormat("application/vnd.ms-excel.template.macroEnabled.12", "xls");
            case "ods" -> openDocument("spreadsheet", "xls");
            case "ots" -> openDocument("spreadsheet-template", "xls");
            case "ppt", "pps", "pot" -> new AttachmentFormat("application/vnd.ms-powerpoint", "ppt");
            case "pptx" -> new AttachmentFormat("application/vnd.openxmlformats-officedocument.presentationml.presentation", "ppt");
            case "ppsx" -> new AttachmentFormat("application/vnd.openxmlformats-officedocument.presentationml.slideshow", "ppt");
            case "potx" -> new AttachmentFormat("application/vnd.openxmlformats-officedocument.presentationml.template", "ppt");
            case "pptm" -> new AttachmentFormat("application/vnd.ms-powerpoint.presentation.macroEnabled.12", "ppt");
            case "ppsm" -> new AttachmentFormat("application/vnd.ms-powerpoint.slideshow.macroEnabled.12", "ppt");
            case "potm" -> new AttachmentFormat("application/vnd.ms-powerpoint.template.macroEnabled.12", "ppt");
            case "odp" -> openDocument("presentation", "ppt");
            case "otp" -> openDocument("presentation-template", "ppt");
            case "zip" -> new AttachmentFormat("application/zip", "zip");
            case "7z" -> new AttachmentFormat("application/x-7z-compressed", "zip");
            case "rar" -> new AttachmentFormat("application/vnd.rar", "zip");
            case "txt" -> new AttachmentFormat("text/plain", "txt");
            case "md", "markdown" -> new AttachmentFormat("text/markdown", "md");
            default -> new AttachmentFormat("application/octet-stream", "file");
        };
    }

    private static AttachmentFormat openDocument(String kind, String icon) {
        return new AttachmentFormat("application/vnd.oasis.opendocument." + kind, icon);
    }
}
