package com.juanpablo.evermail.model;

import java.util.List;

/**
 * Bounded search results in descending mailbox order.
 * @param items matching headers for the selected folder
 * @param localOnly whether the results came from the local cache
 * @param limited whether more matches were found than were returned
 */
public record MailSearchResult(List<MailHeader> items, boolean localOnly, boolean limited) {
    public MailSearchResult { items = List.copyOf(items); }
}
