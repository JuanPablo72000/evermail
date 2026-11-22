-- Executed in the migration transaction after the v1-v3 column upgrades.
CREATE TABLE mail_v5 (
    id_mail TEXT PRIMARY KEY,
    id_account TEXT NOT NULL REFERENCES account(id_account) ON DELETE CASCADE,
    direction TEXT NOT NULL CHECK (direction IN ('INBOX', 'SENT', 'DRAFTS')),
    remote_uid INTEGER,
    uid_validity INTEGER,
    message_id TEXT,
    outbound_id TEXT UNIQUE REFERENCES outbox_message(id_outbox) ON DELETE RESTRICT,
    sender_email TEXT,
    sender_name TEXT,
    subject TEXT NOT NULL,
    occurred_at INTEGER NOT NULL,
    body_cipher TEXT,
    body_format INTEGER NOT NULL DEFAULT 0 CHECK (body_format IN (0, 1)),
    metadata_version INTEGER NOT NULL DEFAULT 0 CHECK (metadata_version IN (0, 1)),
    is_read INTEGER NOT NULL CHECK (is_read IN (0, 1)),
    mailbox_name TEXT NOT NULL DEFAULT 'INBOX',
    CHECK (
        (remote_uid IS NOT NULL AND remote_uid > 0 AND uid_validity IS NOT NULL AND uid_validity > 0 AND outbound_id IS NULL)
        OR (direction = 'SENT' AND remote_uid IS NULL AND uid_validity IS NULL AND outbound_id IS NOT NULL)
    )
);

INSERT INTO mail_v5 (id_mail, id_account, direction, remote_uid, uid_validity, message_id,
                     outbound_id, sender_email, sender_name, subject, occurred_at, body_cipher,
                     body_format, metadata_version, is_read)
SELECT id_mail, id_account, direction, remote_uid, uid_validity, message_id,
       outbound_id, sender_email, sender_name, subject, occurred_at, body_cipher,
       body_format, metadata_version, is_read
FROM mail;

CREATE TABLE mail_recipient_v5 (
    id_mail TEXT NOT NULL REFERENCES mail_v5(id_mail) ON DELETE CASCADE,
    address_key TEXT NOT NULL,
    email TEXT NOT NULL,
    display_name TEXT,
    recipient_type TEXT NOT NULL CHECK (recipient_type IN ('TO', 'CC', 'BCC')),
    PRIMARY KEY (id_mail, address_key)
);

INSERT INTO mail_recipient_v5 (id_mail, address_key, email, display_name, recipient_type)
SELECT id_mail, address_key, email, display_name, recipient_type FROM mail_recipient;

DROP TABLE mail_recipient;
DROP TABLE mail;
ALTER TABLE mail_v5 RENAME TO mail;
ALTER TABLE mail_recipient_v5 RENAME TO mail_recipient;

CREATE TABLE inbox_state_v5 (
    id_account TEXT NOT NULL REFERENCES account(id_account) ON DELETE CASCADE,
    uid_validity INTEGER NOT NULL CHECK (uid_validity > 0),
    oldest_fetched_uid INTEGER,
    newest_fetched_uid INTEGER,
    has_more INTEGER NOT NULL CHECK (has_more IN (0, 1)),
    last_synced_at INTEGER,
    folder TEXT NOT NULL DEFAULT 'INBOX' CHECK (folder IN ('INBOX', 'SENT', 'DRAFTS')),
    mailbox_name TEXT NOT NULL DEFAULT 'INBOX',
    PRIMARY KEY (id_account, folder)
);

INSERT INTO inbox_state_v5 (id_account, uid_validity, oldest_fetched_uid, newest_fetched_uid,
                            has_more, last_synced_at)
SELECT id_account, uid_validity, oldest_fetched_uid, newest_fetched_uid, has_more, last_synced_at
FROM inbox_state;

DROP TABLE inbox_state;
ALTER TABLE inbox_state_v5 RENAME TO inbox_state;
