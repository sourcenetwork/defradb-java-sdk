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
 * accepts channels, and moves bytes. It reports what the radio does to the
 * {@link DefraLinkEvents} it is given in {@link #attach}.</p>
 *
 * <p>The host names each link with a handle of its own, never reused (a
 * counter will do), and reports it with {@link DefraLinkEvents#opened} or
 * {@link DefraLinkEvents#accepted} once the channel can take bytes. The node
 * names only handles it was given.</p>
 *
 * <p>DefraDB calls {@link #open}, {@link #send}, {@link #close} and
 * {@link #resume} on its network thread, which never waits on Java: each must
 * return at once, be thread-safe, and must not call DefraDB (the node or
 * {@link DefraLinkEvents}) before it returns. Do that work on the host's own
 * threads.</p>
 */
public interface DefraLinkHost {

    /**
     * The node has started: report to {@code events} from now on. Called on
     * the thread that constructed the node, which may call DefraDB.
     *
     * @param events where the radio's events go
     */
    void attach(DefraLinkEvents events);

    /**
     * The node is closing: stop the radio and close every channel. Nothing
     * reported after this returns reaches the node. Called on the thread that
     * closes the node, which may call DefraDB.
     */
    void detach();

    /**
     * Opens a channel to {@code device}, a token the host gave in
     * {@link DefraLinkEvents#discovered}. Answer later, from another thread,
     * with {@link DefraLinkEvents#opened} naming {@code request}, or
     * {@link DefraLinkEvents#openFailed}.
     *
     * @param request the open request, named again in the answer
     * @param device the device to open a channel to
     */
    void open(long request, long device);

    /**
     * Queues {@code bytes} on {@code link}, without blocking. It may name a
     * link whose {@link DefraLinkEvents#opened} or
     * {@link DefraLinkEvents#accepted} has not returned yet.
     *
     * @param link the link's handle
     * @param bytes the bytes to send, owned by the host from now on
     * @return whether the bytes were queued; false when the link's queue is
     *     full or the link is gone, and the bytes are dropped
     */
    boolean send(long link, byte[] bytes);

    /**
     * Closes {@code link}; report it with {@link DefraLinkEvents#closed} once
     * it is.
     *
     * @param link the link's handle
     */
    void close(long link);

    /**
     * The node has room again for what {@code link} receives, after
     * {@link DefraLinkEvents#received} answered
     * {@link DefraLinkEvents#RECEIVED_FULL}.
     *
     * @param link the link's handle
     */
    void resume(long link);
}
