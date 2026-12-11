package com.juanpablo.evermail.model;

import java.util.List;

/** Bounded search results in descending mailbox order. */
public record MailSearchResult(List<MailHeader> items, boolean localOnly, boolean limited) {
    public MailSearchResult { items = List.copyOf(items); }
}
