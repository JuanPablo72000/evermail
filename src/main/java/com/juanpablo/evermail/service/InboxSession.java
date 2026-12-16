package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.EvermailException;
import com.juanpablo.evermail.exception.ErrorCode;
import com.juanpablo.evermail.exception.MailFetchException;
import com.juanpablo.evermail.model.*;
import java.util.List;
import java.util.Map;

/** Read-only access to one provider mailbox. Paging and body fetches use that mailbox's UID generation. */
public interface InboxSession extends AutoCloseable {
    RemoteInboxPage fetchLatest(int size, Deadline deadline) throws EvermailException;
    RemoteInboxPage fetchBefore(InboxCursor cursor, int size, Deadline deadline) throws EvermailException;
    default List<RemoteMessage> search(String query, int limit, Deadline deadline) throws EvermailException {
        throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Search is unavailable for this transport");
    }
    default String download(RemoteMailId id, MailAttachment file, Deadline deadline) throws EvermailException {
        throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Attachments unavailable");
    }
    RemoteMailContent fetchContent(RemoteMailId id, Deadline deadline) throws EvermailException;
    default Map<RemoteMailId, SenderLogo> fetchBimi(Map<RemoteMailId, String> senders, Deadline deadline) throws EvermailException {
        return Map.of();
    }
    @Override
    void close();
}
