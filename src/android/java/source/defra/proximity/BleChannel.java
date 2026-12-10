// Copyright 2026 Democratized Data Foundation
//
// Use of this software is governed by the Business Source License
// included in the file licenses/BSL.txt.
//
// As of the Change Date specified in that file, in accordance with
// the Business Source License, use of this software will be governed
// by the Apache License, Version 2.0, included in the file
// licenses/APL.txt.

package source.defra.proximity;

import android.bluetooth.BluetoothSocket;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import source.defra.DefraLinkEvents;

/**
 * One L2CAP channel carrying one link: a reader thread that hands what
 * arrives to the node, pausing while the node is full, and a writer thread
 * that drains a send queue bounded in bytes. The node frames its datagrams,
 * so the channel only moves bytes.
 *
 * <p>It takes sends from the moment it exists, so the radio reports the link
 * only once the channel is made; the threads start after the node took the
 * link. Whoever closes a started channel, its reader reports the link closed
 * to the node exactly once, from its own thread; a channel never started
 * reports nothing.</p>
 */
final class BleChannel {

    /** The most bytes queued for sending; past it a send is dropped, as a full UDP buffer drops it. */
    static final long MAX_QUEUED_BYTES = 64 * 1024;
    private static final int READ_BUFFER = 4096;

    final long link;
    final String address;
    final String peerID;
    final boolean inbound;
    final long openedAtMs;

    private final BluetoothSocket socket;
    private final DefraLinkEvents events;
    private final Runnable onClosed;
    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
    private final AtomicLong queued = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Object room = new Object();
    private boolean paused;
    private final AtomicLong bytesIn = new AtomicLong();
    private final AtomicLong bytesOut = new AtomicLong();
    private Thread writer;

    BleChannel(long link, BluetoothSocket socket, String peerID, boolean inbound, DefraLinkEvents events, Runnable onClosed) {
        this.link = link;
        this.socket = socket;
        this.address = socket.getRemoteDevice().getAddress();
        this.peerID = peerID;
        this.inbound = inbound;
        this.events = events;
        this.onClosed = onClosed;
        this.openedAtMs = System.currentTimeMillis();
    }

    /** Starts the reader and writer. */
    void start() {
        Thread reader = new Thread(this::read, "defra-ble-read-" + link);
        writer = new Thread(this::write, "defra-ble-write-" + link);
        reader.setDaemon(true);
        writer.setDaemon(true);
        writer.start();
        reader.start();
    }

    /** Queues {@code bytes} without blocking; false when closed or full. */
    boolean send(byte[] bytes) {
        if (closed.get()) {
            return false;
        }
        if (queued.addAndGet(bytes.length) > MAX_QUEUED_BYTES) {
            queued.addAndGet(-bytes.length);
            return false;
        }
        queue.add(bytes);
        return true;
    }

    /** The node has room again: the reader offers what it holds. */
    void resume() {
        synchronized (room) {
            paused = false;
            room.notifyAll();
        }
    }

    /** Closes the channel; the reader then reports the link closed. Returns at once. */
    void close() {
        if (closed.compareAndSet(false, true)) {
            try {
                socket.close();
            } catch (IOException e) {
                // Closing is all that is left to do.
            }
            if (writer != null) {
                writer.interrupt();
            }
            resume();
        }
    }

    long bytesIn() {
        return bytesIn.get();
    }

    long bytesOut() {
        return bytesOut.get();
    }

    private void read() {
        byte[] buffer = new byte[READ_BUFFER];
        try {
            InputStream in = socket.getInputStream();
            while (!closed.get()) {
                int n = in.read(buffer);
                if (n < 0) {
                    break;
                }
                bytesIn.addAndGet(n);
                if (!offer(buffer, n)) {
                    break;
                }
            }
        } catch (IOException | InterruptedException e) {
            // The channel dropped or was closed.
        } finally {
            close();
            events.closed(link);
            onClosed.run();
        }
    }

    // Hands `n` bytes to the node, waiting while it has no room; false once
    // the node no longer knows the link.
    private boolean offer(byte[] buffer, int n) throws InterruptedException {
        while (!closed.get()) {
            synchronized (room) {
                paused = true;
            }
            int status = events.received(link, buffer, 0, n);
            if (status == DefraLinkEvents.RECEIVED_TAKEN) {
                return true;
            }
            if (status != DefraLinkEvents.RECEIVED_FULL) {
                return false;
            }
            synchronized (room) {
                // A resume that came while the node answered is not lost:
                // it cleared `paused` before this wait.
                while (paused && !closed.get()) {
                    room.wait();
                }
            }
        }
        return false;
    }

    private void write() {
        try {
            OutputStream out = socket.getOutputStream();
            while (!closed.get()) {
                byte[] bytes = queue.take();
                queued.addAndGet(-bytes.length);
                out.write(bytes);
                bytesOut.addAndGet(bytes.length);
            }
        } catch (IOException | InterruptedException e) {
            // The channel dropped or was closed; the reader reports it.
        } finally {
            close();
        }
    }
}
