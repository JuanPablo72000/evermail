package com.juanpablo.evermail.model;

/** Provider mailbox roles, independent of localized IMAP folder names. */
public enum MailFolder {
    INBOX("Bandeja de Entrada", null), SENT("Enviados", "\\Sent"), DRAFTS("Borradores", "\\Drafts");

    private final String title;
    private final String attribute;
    MailFolder(String title, String attribute) { this.title = title; this.attribute = attribute; }
    public String title() { return title; }
    public String attribute() { return attribute; }
    public MailDirection direction() { return MailDirection.valueOf(name()); }
}
