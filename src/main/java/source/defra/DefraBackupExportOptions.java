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
 * Options for {@link DefraNode#basicExport(String, DefraBackupExportOptions)},
 * which writes a CAR block backup.
 *
 * <p>Every field is optional: the defaults write a plaintext, unencrypted,
 * full backup of every collection as the node's own caller. A file may be
 * encrypted with age, either to {@link #recipients} or with the passphrase in
 * {@link #passphraseFile}, never both. Whoever writes the file encrypts it, so
 * no key or passphrase is sent anywhere else.</p>
 *
 * <p>With node access control the caller needs the {@code backup-export}
 * permission; without it only a node in development mode exports. The
 * permission is checked before any file these options name is opened.</p>
 */
public class DefraBackupExportOptions {

    /** The identity the export runs as, or {@code null} for none. */
    public DefraIdentity identity;
    /** Names of the collections to export; empty exports every collection. */
    public String[] collections;
    /**
     * Whether to write encrypted documents' keys into the backup. A plaintext
     * export that reaches an encrypted document is refused without it, and the
     * keys it writes are in plaintext. An encrypted export (one with
     * {@link #recipients} or a {@link #passphraseFile}) always includes them,
     * protected by the file's own encryption.
     */
    public boolean includeKeys;
    /**
     * Paths of the parent chain, full backup first, for an incremental
     * backup; empty writes a full one. Encrypted parents are opened with
     * {@link #identityFile} or {@link #passphraseFile}.
     */
    public String[] parents;
    /**
     * age X25519 recipients ({@code age1…}) to encrypt the file to as it is
     * written; empty for none. Never set together with
     * {@link #passphraseFile}.
     */
    public String[] recipients;
    /**
     * Path of a file holding the passphrase that encrypts the file as it is
     * written, or {@code null} for none. Never set together with
     * {@link #recipients}. The same passphrase also opens encrypted
     * {@link #parents}.
     *
     * <p>When none of {@link #recipients}, this and {@link #identityFile} is
     * given, DefraDB takes the passphrase from the process's
     * {@code DEFRA_BACKUP_PASSPHRASE} instead, if it is set: in a process
     * with that variable, such an export is encrypted.</p>
     */
    public String passphraseFile;
    /**
     * Path of an age identity file ({@code AGE-SECRET-KEY-1…} lines) that
     * opens the parents of an incremental export when they are encrypted, or
     * {@code null} for none. When neither this nor {@link #passphraseFile} is
     * given, DefraDB takes the parents' keys from the process's
     * {@code DEFRA_BACKUP_IDENTITY} or {@code DEFRA_BACKUP_PASSPHRASE}, if
     * set. Only read when {@link #parents} names a file.
     */
    public String identityFile;

    /** Creates options for a plaintext, full backup of every collection. */
    public DefraBackupExportOptions() {
        this.collections = new String[0];
        this.parents = new String[0];
        this.recipients = new String[0];
    }
}
