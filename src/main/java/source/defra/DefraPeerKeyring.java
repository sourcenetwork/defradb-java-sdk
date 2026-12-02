// Copyright 2026 Democratized Data Foundation
//
// Use of this software is governed by the Business Source License
// included in the file licenses/BSL.txt.
//
// As of the Change Date specified in that file, in accordance with
// the Business Source License, use of this software will be governed
// by the Apache License, Version 2.0, included in the file
// licenses/APL.txt.

package source.defra;

/**
 * Keeps a node's peer key in a keystore the application owns (the Android
 * Keystore, the macOS Keychain) instead of in plaintext in the node's store.
 * Set it as {@link DefraNodeInitOptions#peerKeyring}.
 *
 * <p>The node reads its key under the name {@code peer-key} when it starts,
 * and stores a new one there on its first start. Both methods run on the
 * node's network thread while it starts: they must be quick, must not block
 * on a prompt, must be thread-safe, and must not call back into DefraDB. An
 * exception fails the node's start; it never falls back to the store. Use
 * one keyring namespace per node.</p>
 */
public interface DefraPeerKeyring {

    /**
     * The key stored under {@code name}.
     *
     * @param name the key's name, for example {@code peer-key}
     * @return the key, or {@code null} when none is stored under that name
     * @throws Exception when the keystore failed or is locked; the node does
     *     not start
     */
    byte[] get(String name) throws Exception;

    /**
     * Stores {@code key} under {@code name}, replacing any key stored there.
     *
     * @param name the key's name, for example {@code peer-key}
     * @param key the key's bytes
     * @throws Exception when the key could not be stored; the node does not
     *     start
     */
    void set(String name, byte[] key) throws Exception;
}
