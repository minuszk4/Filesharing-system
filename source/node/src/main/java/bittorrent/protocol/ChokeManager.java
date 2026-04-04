package bittorrent.protocol;

import bittorrent.protocol.PeerConnection;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages choke/unchoke state for BitTorrent peers.
 * Implements the standard BitTorrent choking algorithm:
 * - Unchoke top 4 downloaders
 * - Optimistically unchoke 1 random peer every 30 seconds
 * - Choke peers that are snubbing
 */
public class ChokeManager {

    public static final int UNCHOKE_COUNT = 4;
    public static final int OPTIMISTIC_UNCHOKE_INTERVAL = 30; // seconds
    public static final int SNUB_TIMEOUT = 60; // seconds

    private final Map<PeerConnection, PeerState> peerStates;
    private volatile PeerConnection optimisticUnchokePeer;
    private volatile long lastOptimisticUnchoke;
    private long lastEvaluation;

    public ChokeManager() {
        this.peerStates = new ConcurrentHashMap<>();
        this.lastOptimisticUnchoke = System.currentTimeMillis();
        this.lastEvaluation = System.currentTimeMillis();
    }

    public void registerPeer(PeerConnection peer) {
        peerStates.putIfAbsent(peer, new PeerState());
    }

    public void unregisterPeer(PeerConnection peer) {
        peerStates.remove(peer);
    }

    public void recordDownload(PeerConnection peer, int bytes) {
        PeerState state = peerStates.get(peer);
        if (state != null) {
            state.recordDownload(bytes);
        }
    }

    public void recordSnub(PeerConnection peer) {
        PeerState state = peerStates.get(peer);
        if (state != null) {
            state.setSnubbed(true);
        }
    }

    public void recordPiece(PeerConnection peer) {
        PeerState state = peerStates.get(peer);
        if (state != null) {
            state.setSnubbed(false);
            state.setLastPieceTime(System.currentTimeMillis());
        }
    }

    public void evaluateChokeState(List<PeerConnection> allPeers) {
        long now = System.currentTimeMillis();

        // Only evaluate every 10 seconds
        if (now - lastEvaluation < 10000) {
            return;
        }
        lastEvaluation = now;

        // Update optimistic unchoke
        updateOptimisticUnchoke(allPeers);

        // Calculate ranks for all peers
        List<PeerWithRank> rankedPeers = new ArrayList<>();
        for (PeerConnection peer : allPeers) {
            if (!peer.isConnected()) continue;

            PeerState state = peerStates.get(peer);
            if (state == null) {
                state = new PeerState();
                peerStates.put(peer, state);
            }

            double rank = state.calculateRank(now);
            rankedPeers.add(new PeerWithRank(peer, rank));
        }

        // Sort by rank (highest first)
        rankedPeers.sort((a, b) -> Double.compare(b.rank, a.rank));

        // Select top N peers to unchoke
        Set<PeerConnection> toUnchoke = new HashSet<>();
        int unchokeCount = Math.min(UNCHOKE_COUNT, rankedPeers.size());

        for (int i = 0; i < unchokeCount; i++) {
            toUnchoke.add(rankedPeers.get(i).peer);
        }

        // Add optimistic unchoke
        if (optimisticUnchokePeer != null && allPeers.contains(optimisticUnchokePeer)) {
            toUnchoke.add(optimisticUnchokePeer);
        }

        // Apply choke/unchoke
        for (PeerConnection peer : allPeers) {
            boolean shouldBeChoked = !toUnchoke.contains(peer);
            if (shouldBeChoked != peer.isChoked()) {
                peer.setChoked(shouldBeChoked);
                if (shouldBeChoked) {
                    peer.sendMessage(BTMessage.choke());
                } else {
                    peer.sendMessage(BTMessage.unchoke());
                }
            }
        }
    }

    private void updateOptimisticUnchoke(List<PeerConnection> allPeers) {
        long now = System.currentTimeMillis();

        // Time for new optimistic unchoke?
        if (now - lastOptimisticUnchoke >= OPTIMISTIC_UNCHOKE_INTERVAL * 1000) {
            lastOptimisticUnchoke = now;

            // Remove previous optimistic peer from unchoke set
            if (optimisticUnchokePeer != null) {
                // Will be re-evaluated in next cycle
            }

            // Select random peer that's interested and choked
            List<PeerConnection> candidates = new ArrayList<>();
            for (PeerConnection peer : allPeers) {
                if (peer.isConnected() && peer.isInterested() && peer.isChoked()) {
                    candidates.add(peer);
                }
            }

            if (!candidates.isEmpty()) {
                optimisticUnchokePeer = candidates.get(new Random().nextInt(candidates.size()));
                optimisticUnchokePeer.setChoked(false);
                optimisticUnchokePeer.sendMessage(BTMessage.unchoke());
                System.out.println("[ChokeManager] Optimistic unchoke: " + optimisticUnchokePeer.getPeerId());
            }
        }
    }

    public boolean isSnubbed(PeerConnection peer) {
        PeerState state = peerStates.get(peer);
        return state != null && state.isSnubbed();
    }

    private static class PeerWithRank {
        final PeerConnection peer;
        final double rank;

        PeerWithRank(PeerConnection peer, double rank) {
            this.peer = peer;
            this.rank = rank;
        }
    }

    private static class PeerState {
        volatile long lastPieceTime = System.currentTimeMillis();
        volatile long lastDownloadTime = 0;
        volatile long bytesDownloaded = 0;
        volatile long downloadRate = 0;
        volatile boolean snubbed = false;

        void recordDownload(int bytes) {
            lastDownloadTime = System.currentTimeMillis();
            bytesDownloaded += bytes;
            snubbed = false;
        }

        void setSnubbed(boolean snubbed) {
            this.snubbed = snubbed;
        }

        boolean isSnubbed() {
            if (!snubbed && lastPieceTime > 0) {
                long elapsed = System.currentTimeMillis() - lastPieceTime;
                if (elapsed > SNUB_TIMEOUT * 1000) {
                    snubbed = true;
                }
            }
            return snubbed;
        }

        void setLastPieceTime(long time) {
            this.lastPieceTime = time;
        }

        double calculateRank(long now) {
            if (snubbed) {
                return -1.0;
            }

            // Calculate download rate (bytes per second in last 20 seconds)
            long elapsed = now - lastDownloadTime;
            if (elapsed > 20000) {
                downloadRate = 0;
            } else if (elapsed > 0) {
                downloadRate = (bytesDownloaded * 1000) / elapsed;
            }

            // Rank = download rate
            return downloadRate;
        }
    }
}
