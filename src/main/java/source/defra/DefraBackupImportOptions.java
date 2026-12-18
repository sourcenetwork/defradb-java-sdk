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
 * Options for {@link DefraNode#basicImport(String, DefraBackupImportOptions)},
 * which restores a CAR block backup.
 *
 * <p>Whether the file is encrypted is read from its first bytes. An encrypted
 * file needs the age identity it was encrypted to, or its passphrase; a
 * plaintext file is refused if either is named here. A key that cannot open
 * the file is refused before anything is written.</p>
 *
 * <p>With node access control the caller needs the {@code backup-import}
 * permission; without it only a node in development mode imports. The
 * permission is checked before any file these options name is opened.</p>
 */
public class DefraBackupImportOptions {

    /** The identity the import runs as, or {@code null} for none. */
    public DefraIdentity identity;
    /**
     * Path of an age identity file ({@code AGE-SECRET-KEY-1…} lines) that
     * opens an encrypted backup, or {@code null} for none. When it is given,
     * {@link #passphraseFile} is not read.
     *
     * <p>When neither this nor a passphrase file is given, DefraDB takes the
     * key from the process's {@code DEFRA_BACKUP_IDENTITY} or, failing that,
     * {@code DEFRA_BACKUP_PASSPHRASE}, if set. A key from the environment
     * never stops a plaintext file from importing.</p>
     */
    public String identityFile;
    /**
     * Path of a file holding the passphrase that opens an encrypted backup,
     * or {@code null} for none.
     */
    public String passphraseFile;

    /** Creates options for importing a plaintext backup with no identity. */
    public DefraBackupImportOptions() {
    }
}
