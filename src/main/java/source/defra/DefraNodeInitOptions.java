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
 * Configuration used to create a {@link DefraNode}.
 *
 * <p>The fields mirror DefraDB's node, store, database, P2P, HTTP, document
 * ACP, and node ACP options. Duration fields use milliseconds.</p>
 *
 * <p>P2P runs over pinc, DefraDB's only transport: a node binds one UDP
 * address, and peers are named {@code <peer id>@<udp address>}, the form
 * {@link DefraNode#getP2PInfo()} lists.</p>
 */
public class DefraNodeInitOptions {

    /** Filesystem path for the database store. */
    public String dbPath;
    /**
     * The UDP address the pinc endpoint binds, one {@code ip:port} such as
     * {@code "127.0.0.1:0"}. Empty binds loopback on a port the OS picks, so
     * only this host can connect; {@code "0.0.0.0:<port>"} listens on every
     * interface.
     */
    public String listeningAddresses;
    /** Comma-separated whole seconds between replicator retries, the last one repeating; empty for the default. */
    public String replicatorRetryIntervals;
    /** Comma-separated pinc addresses ({@code <peer id>@<udp address>}) of peers to connect to once started. */
    public String peers;
    /** Identity used by the node, or {@code null} if unspecified. */
    public DefraIdentity identity;
    /** Whether the database store runs in memory. */
    public boolean inMemory;
    /** Whether P2P networking is disabled. */
    public boolean disableP2P;
    /**
     * Has no effect: the embedded node does not serve the HTTP API.
     *
     * @deprecated the embedded node never starts the HTTP API server
     */
    @Deprecated
    public boolean disableAPI;
    /** Whether node access control is enabled. */
    public boolean enableNodeACP;
    /**
     * Whether the node runs in development mode, as
     * {@code defradb start --development}: only then does it serve
     * {@code printDump} and {@code ACPPurgeNAC}, and, on a node without node
     * access control, {@code basicExport} and {@code basicImport} (with it,
     * those need the {@code backup-export} and {@code backup-import}
     * permissions instead). Off by default.
     */
    public boolean enableDevelopment;
    /** Maximum number of retries per transaction; zero uses the DefraDB default. */
    public int maxTransactionRetries;
    /** Store implementation: {@code regolith} (the default) or {@code memory}; {@code badger}, the Go name, means {@code regolith}. */
    public String storeType;
    /** The store's compaction output target in bytes (the Go Badger value log file size); 0 for the default. */
    public long badgerFileSize;
    /** 32-byte key encrypting the store at rest, or {@code null} if encryption is disabled. */
    public byte[] badgerEncryptionKey;
    /**
     * Has no effect: blocks are signed by default.
     *
     * @deprecated use {@link #disableSigning} to turn block signing off
     */
    @Deprecated
    public boolean enableSigning;
    /** 32-byte key used for searchable encryption, or {@code null} if disabled. */
    public byte[] searchableEncryptionKey;
    /** Milliseconds a P2P block sync may take before it is abandoned; 0 for the default (30 s). */
    public long p2pBlockSyncTimeoutMs;
    /** Lens runtime pool size. Not supported yet: must be 0. */
    public int lensPoolSize;
    /** Blockstore chunk size; zero uses the DefraDB default. */
    public int chunkSize;
    /** Has no effect: a pinc node always runs topics, through {@link #pincHubs}. Kept from the Go GossipSub switch. */
    public boolean enablePubSub;
    /**
     * Has no effect: a pinc node reaches a peer behind a NAT only through a
     * hub started with {@code defradb hub --relay}. Kept from the Go relay
     * client switch, and reported back as set.
     */
    public boolean enableRelay;
    /** Clear dial backoff before retrying a replicator. Not supported yet: must be false. */
    public boolean enableClearBackoffOnRetry;
    /**
     * The Ed25519 private key (its 32-byte seed, or seed and public key) the
     * node's peer identity uses for this start, or {@code null} for the
     * node's stored key. It is never recorded in the store.
     */
    public byte[] p2pPrivateKey;
    /** HTTP API address. Not supported: must be empty. */
    public String httpAddress;
    /** Comma-separated CORS origins. Not supported. */
    public String httpAllowedOrigins;
    /** HTTP TLS certificate path. Not supported. */
    public String tlsCertPath;
    /** HTTP TLS private key path. Not supported. */
    public String tlsKeyPath;
    /** HTTP read timeout in milliseconds. Not supported. */
    public long httpReadTimeoutMs;
    /** HTTP write timeout in milliseconds. Not supported. */
    public long httpWriteTimeoutMs;
    /** HTTP idle timeout in milliseconds. Not supported. */
    public long httpIdleTimeoutMs;
    /** Document ACP: {@code local} (the default). */
    public String documentACPType;
    /** Not supported: document ACP lives in the node's store. Must be empty. */
    public String documentACPPath;
    /** Unsupported remote ACP option: must be empty. */
    public String remoteDACLogID;
    /** Unsupported remote ACP option: must be empty. */
    public String remoteDACGRPCAddress;
    /** Unsupported remote ACP option: must be empty. */
    public String remoteDACCometRPCAddress;
    /** Not supported: node ACP lives in the node's store. Must be empty. */
    public String nodeACPPath;
    /** Run without signing blocks. Signing is on by default, with the node identity or a generated key. */
    public boolean disableSigning;
    /** Unsupported remote ACP option: must be empty. */
    public String veraChainID;
    /** Unsupported remote ACP option: must be null. */
    public byte[] veraSignerKey;
    /**
     * Comma-separated pinc hubs topics run through, each
     * {@code <peer id>@<udp address>}, at most four. Topic broadcasts and the
     * KMS key exchange reach peers only through a hub.
     */
    public String pincHubs;
    /** Comma-separated peer IDs (64 lowercase hex characters each) allowed to open an inbound connection; empty admits every peer. */
    public String pincAllowedPeers;
    /** Most DAG fetches in flight at once; 0 for the default. */
    public long maxConcurrentDAGFetches;
    /** Most pushes to peers in flight at once; 0 for the default. */
    public long maxConcurrentPushTasks;
    /** Most document IDs one document sync request may name; 0 for the default (1000). */
    public long maxDocSyncRequestDocIDs;
    /** Per-peer rate limit burst; 0 for the default. */
    public int rateLimitBurst;
    /** Per-peer rate limit refill rate, in tokens per second; 0 for the default (50). */
    public double rateLimitRate;
    /** Decides which replicated documents the node keeps; null keeps them all. */
    public DefraReplicationFilter replicationFilter;
    /**
     * Keeps the node's peer key in a keystore the application owns instead of
     * in the store, or {@code null} for the store. A store started with a
     * keyring is refused without one, and a store that already holds a
     * plaintext peer key is refused with one. {@link #p2pPrivateKey}, when
     * set, wins and leaves the keyring alone.
     */
    public DefraPeerKeyring peerKeyring;
    /**
     * A radio the node runs P2P over as local links to nearby devices, or
     * {@code null} for none; it needs P2P. On Android,
     * {@code source.defra.proximity.DefraProximity} sets it.
     */
    public DefraLinkHost linkHost;
    /** Most local links open at once, 1 to 16; 0 for the default (4). */
    public int maxLinks;
    /**
     * Seconds a query or mutation may spend preparing its inputs, and again
     * on each attempt at running it; a commit already handed over when an
     * attempt is stopped still lands. 0 for the default (30); negative for no
     * limit.
     */
    public long queryTimeoutSecs;
    /**
     * The DID that owns node access control, which the node enables at
     * startup without holding the owner's key, or {@code null} for none.
     * Setting it enables node access control whatever {@link #enableNodeACP}
     * says. The owner is set only the first time node access control is set
     * up on the store: a later start naming another keeps the first one.
     */
    public String nodeACPOwner;

    /** Creates options initialized to the native client's default values. */
    public DefraNodeInitOptions() {
        this.dbPath = "";
        this.listeningAddresses = "";
        this.replicatorRetryIntervals = "";
        this.peers = "";
        this.identity = null;
        this.inMemory = false;
        this.disableP2P = true;
        this.disableAPI = true;
        this.enableNodeACP = false;
        this.enableDevelopment = false;
        this.maxTransactionRetries = 0;
        this.storeType = "";
        this.badgerFileSize = 0;
        this.badgerEncryptionKey = null;
        this.enableSigning = false;
        this.searchableEncryptionKey = null;
        this.p2pBlockSyncTimeoutMs = 0;
        this.lensPoolSize = 0;
        this.chunkSize = 0;
        this.enablePubSub = false;
        this.enableRelay = false;
        this.enableClearBackoffOnRetry = false;
        this.p2pPrivateKey = null;
        this.httpAddress = "";
        this.httpAllowedOrigins = "";
        this.tlsCertPath = "";
        this.tlsKeyPath = "";
        this.httpReadTimeoutMs = 0;
        this.httpWriteTimeoutMs = 0;
        this.httpIdleTimeoutMs = 0;
        this.documentACPType = "";
        this.documentACPPath = "";
        this.remoteDACLogID = "";
        this.remoteDACGRPCAddress = "";
        this.remoteDACCometRPCAddress = "";
        this.nodeACPPath = "";
        this.veraChainID = "";
        this.pincHubs = "";
        this.pincAllowedPeers = "";
        this.queryTimeoutSecs = 0;
        this.nodeACPOwner = null;
    }
    
}
