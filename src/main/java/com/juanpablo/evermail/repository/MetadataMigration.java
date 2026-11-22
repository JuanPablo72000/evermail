package com.juanpablo.evermail.repository;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.dao.*;
import com.juanpablo.evermail.exception.EvermailException;
import com.juanpablo.evermail.service.KeyStoreService;
import com.juanpablo.evermail.util.SecurityUtil;
import java.util.*;

/** Resumable, atomic per message. Never deletes messages or modifies provider delivery state. */
public final class MetadataMigration {
    private final TransactionManager transactions;
    private final MetadataCipher metadata;
    public MetadataMigration(TransactionManager transactions, SecurityUtil security, KeyStoreService keys) {
        this.transactions = transactions;
        metadata = new MetadataCipher(security, keys);
    }
    public void migrate(Deadline deadline) throws EvermailException {
        for (boolean outbox : new boolean[]{false, true}) {
            String table = outbox ? "outbox_message" : "mail", idColumn = outbox ? "id_outbox" : "id_mail";
            while (true) {
                deadline.check();
                // Read only metadata, never body_cipher. One record bounds migration working memory.
                String[] row = transactions.read(c -> Sql.one(c,
                        "SELECT " + idColumn + ",id_account,subject" + (outbox ? "" : ",message_id,sender_email,sender_name")
                                + " FROM " + table + " WHERE metadata_version=0 LIMIT 1",
                        r -> outbox ? new String[]{r.getString(1),r.getString(2),r.getString(3)}
                                : new String[]{r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)}));
                if (row == null) break;
                UUID id = UUID.fromString(row[0]), account = UUID.fromString(row[1]);
                long estimate = 64 * 1024L + Arrays.stream(row).filter(Objects::nonNull).mapToLong(s -> 8L * s.length()).sum();
                var addresses = transactions.read(c -> new RecipientDAO().find(c, id, outbox));
                estimate += addresses.stream().mapToLong(r -> 2048L + 8L * (r.getEmail().length() + Objects.toString(r.getDisplayName(), "").length())).sum();
                transactions.write(estimate, c -> {
                    deadline.check();
                    var scope = metadata.account(c, account);
                    new RecipientDAO(metadata).replace(c, id, addresses, outbox);
                    if (outbox) Sql.update(c, "UPDATE outbox_message SET subject=?,metadata_version=1 WHERE id_outbox=? AND metadata_version=0",
                            scope.write(id,"outbox.subject",row[2]), id);
                    else Sql.update(c, "UPDATE mail SET subject=?,message_id=?,sender_email=?,sender_name=?,metadata_version=1 WHERE id_mail=? AND metadata_version=0",
                            scope.write(id,"mail.subject",row[2]), scope.write(id,"mail.messageId",row[3]),
                            scope.write(id,"mail.senderEmail",row[4]), scope.write(id,"mail.senderName",row[5]), id);
                    return null;
                });
            }
        }
    }
}
