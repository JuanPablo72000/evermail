package com.juanpablo.evermail.service;

import com.juanpablo.evermail.exception.CryptoException;
import javax.crypto.SecretKey;

/** Manages the per-account encryption key referenced from SQLite. */
public interface KeyStoreService {
    void create(String keyRef) throws CryptoException;
    SecretKey read(String keyRef) throws CryptoException;
    void delete(String keyRef) throws CryptoException;
}
