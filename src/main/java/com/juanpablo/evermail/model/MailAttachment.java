package com.juanpablo.evermail.model;

/** MIME part coordinates within a message and a safe, single-component download name. */
public record MailAttachment(String path, String name) {
    @Override public String toString() { return "MailAttachment"; }
}
