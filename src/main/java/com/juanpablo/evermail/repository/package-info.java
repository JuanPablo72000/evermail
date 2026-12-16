/**
 * Manages SQLite transactions, schema upgrades, field encryption and cache eviction.
 * <p>Closing the window preserves mail, read flags, photos and folder cursors. Signing out removes local data and keys for the selected account.
 * <p>Inbox, Sent and Drafts share a limit of 100 replaceable bodies within the overall budget of 2,000,000,000 bytes. Local sent copies and submission records are protected from eviction.
 * <p>Schema 7 links accounts through account_archive and stores converted messages in archived_mail separately from IMAP mail.
 * @see DatabaseMigrator
 * @see MailRepository
 * @see AvatarRepository
 */
package com.juanpablo.evermail.repository;
