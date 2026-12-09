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
 * A radio that opens byte channels to nearby devices, such as Bluetooth LE
 * L2CAP channels, which a node runs P2P over as local links. Set it as
 * {@link DefraNodeInitOptions#linkHost}; on Android,
 * {@code source.defra.proximity.DefraProximity} is one ready to use.
 *
 * <p>The node decides which devices get a link, proves who is on the other
 * end, and frames its traffic: the host only finds devices, opens and
 * accepts channels, and moves bytes. It reports what the radio does through
 * the {@link DefraLinks} it is given in {@link #attach}.</p>
 *
 * <p>DefraDB calls {@link #open}, {@link #send}, {@link #close} and
 * {@link #resume} on its network thread, which never waits on Java: each must
 * return at once, be thread-safe, and must not call DefraDB (the node or
 * {@link DefraLinks}) before it returns. Do that work on the host's own
 * threads.</p>
 */
public interface DefraLinkHost {

    /** {@link #send}'s answer: the bytes were queued. */
    int SEND_QUEUED = 0;
    /** {@link #send}'s answer: the link's queue is full and the bytes were dropped. */
    int SEND_FULL = 1;
    /** {@link #send}'s answer: the link is gone. */
    int SEND_GONE = 2;

    /**
     * The node has started: report to {@code links} from now on. Called on
     * the thread that constructed the node, which may call DefraDB.
     *
     * @param links where the radio's events go
     */
    void attach(DefraLinks links);

    /**
     * The node is closing: stop the radio and close every channel. Nothing
     * reported after this returns reaches the node. Called on the thread that
     * closes the node, which may call DefraDB.
     */
    void detach();

    /**
     * Opens a channel to {@code device}, a token the host gave in
     * {@link DefraLinks#discovered}. Answer later, from another thread, with
     * {@link DefraLinks#opened} naming {@code request}, or
     * {@link DefraLinks#openFailed}.
     *
     * @param request the open request, named again in the answer
     * @param device the device to open a channel to
     */
    void open(long request, long device);

    /**
     * Queues {@code bytes} on {@code link}, without blocking. It can name a
     * link before {@link DefraLinks#opened} has returned its ID: queue those
     * bytes too.
     *
     * @param link the link
     * @param bytes the bytes to send, owned by the host from now on
     * @return {@link #SEND_QUEUED}, {@link #SEND_FULL} or {@link #SEND_GONE}
     */
    int send(long link, byte[] bytes);

    /**
     * Closes {@code link}; report it with {@link DefraLinks#closed} once it is.
     *
     * @param link the link
     */
    void close(long link);

    /**
     * The node has room again for what {@code link} receives, after
     * {@link DefraLinks#received} answered {@link DefraLinks#RECEIVED_FULL}.
     *
     * @param link the link
     */
    void resume(long link);
}
