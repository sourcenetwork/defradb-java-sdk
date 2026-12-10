import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import source.defra.DefraException;
import source.defra.DefraLinkHost;
import source.defra.DefraLinkEvents;
import source.defra.DefraNode;
import source.defra.DefraNodeInitOptions;

/**
 * Two nodes that know nothing of each other's addresses, joined by an
 * in-memory radio through the Java link API: they prove each other over a
 * link and connect over it, which each one's peer details name. Run as the
 * other desktop tests are: {@code java -cp build/libs/defradb.jar:test-out DefraLinksTest}.
 */
public class DefraLinksTest {

    /** A radio that carries out what its node asks on the test's pump thread, never inside a call. */
    static final class Host implements DefraLinkHost {
        final ConcurrentLinkedQueue<long[]> opens = new ConcurrentLinkedQueue<>();
        final ConcurrentLinkedQueue<Object[]> sends = new ConcurrentLinkedQueue<>();
        final ConcurrentLinkedQueue<Long> closes = new ConcurrentLinkedQueue<>();
        final Deque<Object[]> held = new ArrayDeque<>();
        final Map<Long, Long> pairs = new ConcurrentHashMap<>();
        volatile DefraLinkEvents links;
        volatile boolean detached;
        // The last link handle this host gave out.
        long handles;

        @Override
        public void attach(DefraLinkEvents links) {
            this.links = links;
        }

        @Override
        public void detach() {
            detached = true;
        }

        @Override
        public void open(long request, long device) {
            opens.add(new long[] {request, device});
        }

        @Override
        public boolean send(long link, byte[] bytes) {
            sends.add(new Object[] {link, bytes});
            return true;
        }

        @Override
        public void close(long link) {
            closes.add(link);
        }

        @Override
        public void resume(long link) {
            // Held sends are offered again on every pass.
        }
    }

    static void pump(Host[] hosts) {
        for (int me = 0; me < 2; me++) {
            Host mine = hosts[me];
            Host theirs = hosts[1 - me];
            long[] open;
            while ((open = mine.opens.poll()) != null) {
                // The channel takes bytes at both ends before either node
                // hears of it, each end under its own host's handle.
                long us = ++mine.handles;
                long them = ++theirs.handles;
                mine.pairs.put(us, them);
                theirs.pairs.put(them, us);
                check(theirs.links.accepted(1, them), "the far end was refused");
                check(mine.links.opened(open[0], us), "the near end was refused");
                check(!theirs.links.accepted(2, them), "a handle already open was taken again");
            }
            Object[] send;
            while ((send = mine.sends.poll()) != null) {
                mine.held.add(send);
            }
            while ((send = mine.held.peek()) != null) {
                Long them = mine.pairs.get((Long) send[0]);
                if (them != null) {
                    byte[] bytes = (byte[]) send[1];
                    if (theirs.links.received(them, bytes) == DefraLinkEvents.RECEIVED_FULL) {
                        break;
                    }
                }
                mine.held.poll();
            }
            Long close;
            while ((close = mine.closes.poll()) != null) {
                Long them = mine.pairs.get(close);
                if (them != null) {
                    mine.links.closed(close);
                    theirs.links.closed(them);
                }
            }
        }
    }

    static DefraNode start(Host host) throws DefraException {
        DefraNodeInitOptions options = new DefraNodeInitOptions();
        options.inMemory = true;
        options.disableP2P = false;
        options.disableSigning = true;
        options.listeningAddresses = "127.0.0.1:0";
        options.linkHost = host;
        return new DefraNode(options);
    }

    static String peerID(DefraNode node) throws DefraException {
        String info = node.getP2PInfo();
        int start = info.indexOf('"') + 1;
        int at = info.indexOf('@', start);
        check(start > 0 && at - start == 64, "no P2P address in " + info);
        return info.substring(start, at);
    }

    static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] args) throws Exception {
        Host[] hosts = {new Host(), new Host()};
        DefraNode[] nodes = {start(hosts[0]), start(hosts[1])};
        check(hosts[0].links != null && hosts[1].links != null, "a host was not attached");
        String[] ids = {peerID(nodes[0]), peerID(nodes[1])};

        Thread radio = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                pump(hosts);
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "test-radio");
        radio.setDaemon(true);
        radio.start();

        // A malformed peer ID is ignored, and changes nothing.
        hosts[0].links.discovered(2, "not a peer id");
        for (int me = 0; me < 2; me++) {
            hosts[me].links.discovered(1, ids[1 - me]);
        }

        for (int me = 0; me < 2; me++) {
            long deadline = System.currentTimeMillis() + 20_000;
            String details = "";
            while (System.currentTimeMillis() < deadline) {
                details = nodes[me].getPeerDetails(ids[1 - me], null);
                if (details.contains("\"path\":\"link\"")) {
                    break;
                }
                Thread.sleep(20);
            }
            check(details.contains("\"path\":\"link\""), "node " + me + " has " + details);
        }

        radio.interrupt();
        radio.join();
        DefraLinkEvents links = hosts[0].links;
        for (DefraNode node : nodes) {
            node.close();
        }
        check(hosts[0].detached && hosts[1].detached, "a host was not detached");
        check(links.received(1, new byte[1]) == DefraLinkEvents.RECEIVED_UNKNOWN,
                "links answered after their node closed");
        System.out.println("Test passed.");
    }
}
