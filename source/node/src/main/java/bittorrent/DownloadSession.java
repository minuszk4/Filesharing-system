package bittorrent;

import bittorrent.protocol.PeerConnection;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages a BitTorrent download session.
 * Coordinates piece downloading from multiple peers with rarest-first selection.
 */
public class DownloadSession {
    private final TorrentFile torrent;
    private final File outputFile;
    private final PieceManager pieceManager;
    private final Map<Integer, Set<PeerInfo>> peerPieces; // pieceIndex -> peers that have it
    private final BitSet completedPieces;
    private final BitSet requestedPieces;
    private final List<PeerConnection> activePeers;
    private final AtomicInteger downloadedCount;
    private final ExecutorService executor;
    private volatile boolean running;
    private volatile boolean completed;

    public DownloadSession(TorrentFile torrent, File outputFile, PieceManager pieceManager) {
        this.torrent = torrent;
        this.outputFile = outputFile;
        this.pieceManager = pieceManager;
        this.peerPieces = new ConcurrentHashMap<>();
        this.completedPieces = new BitSet(torrent.getPieceCount());
        this.requestedPieces = new BitSet(torrent.getPieceCount());
        this.activePeers = new CopyOnWriteArrayList<>();
        this.downloadedCount = new AtomicInteger(0);
        this.executor = Executors.newFixedThreadPool(10);
        this.running = false;
        this.completed = false;
    }

    public void start() {
        running = true;
        System.out.println("[DownloadSession] Starting download: " + torrent.getName() +
                " (" + torrent.getPieceCount() + " pieces)");
    }

    public void stop() {
        running = false;
        executor.shutdown();
        System.out.println("[DownloadSession] Download session stopped");
    }

    public synchronized void addPeer(PeerConnection peer) {
        if (!activePeers.contains(peer)) {
            activePeers.add(peer);
            updatePeerPieces(peer);
        }
    }

    public void removePeer(PeerConnection peer) {
        activePeers.remove(peer);
    }

    private void updatePeerPieces(PeerConnection peer) {
        BitSet peerHas = peer.getPeerBitfield();
        for (int i = 0; i < torrent.getPieceCount(); i++) {
            if (peerHas.get(i)) {
                peerPieces.computeIfAbsent(i, k -> ConcurrentHashMap.newKeySet()).add(new PeerInfo(peer));
            }
        }
    }

    /**
     * Selects the next piece to download using rarest-first strategy.
     */
    public int selectNextPiece() {
        int totalPieces = torrent.getPieceCount();

        for (int i = 0; i < totalPieces; i++) {
            if (!completedPieces.get(i) && !requestedPieces.get(i)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Rarest-first piece selection.
     * Returns the piece that is owned by the fewest peers.
     */
    public int selectRarestPiece() {
        int rarestPiece = -1;
        int minAvailability = Integer.MAX_VALUE;

        for (int i = 0; i < torrent.getPieceCount(); i++) {
            if (completedPieces.get(i) || requestedPieces.get(i)) {
                continue;
            }

            int availability = peerPieces.getOrDefault(i, Collections.emptySet()).size();
            if (availability > 0 && availability < minAvailability) {
                minAvailability = availability;
                rarestPiece = i;
            }
        }

        return rarestPiece;
    }

    /**
     * Downloads a single piece from available peers.
     */
    public Future<byte[]> downloadPieceAsync(int pieceIndex) {
        return executor.submit(() -> downloadPiece(pieceIndex));
    }

    public byte[] downloadPiece(int pieceIndex) {
        if (pieceIndex < 0 || pieceIndex >= torrent.getPieceCount()) {
            throw new IllegalArgumentException("Invalid piece index: " + pieceIndex);
        }

        if (completedPieces.get(pieceIndex)) {
            return pieceManager.loadPieceData(pieceIndex);
        }

        requestedPieces.set(pieceIndex);

        // Try each peer that has this piece
        Set<PeerInfo> peersWithPiece = peerPieces.get(pieceIndex);
        if (peersWithPiece == null || peersWithPiece.isEmpty()) {
            System.err.println("[DownloadSession] No peers have piece " + pieceIndex);
            requestedPieces.clear(pieceIndex);
            return null;
        }

        List<PeerInfo> peerList = new ArrayList<>(peersWithPiece);
        Collections.shuffle(peerList); // Randomize peer order

        for (PeerInfo peerInfo : peerList) {
            try {
                PeerConnection peer = peerInfo.getPeer();
                if (!peer.isConnected() || peer.isChoked()) {
                    continue;
                }

                System.out.println("[DownloadSession] Requesting piece " + pieceIndex +
                        " from " + peer.getPeerId());

                byte[] pieceData = peer.requestPiece(torrent.getInfoHash(), pieceIndex,
                        0, getPieceSize(pieceIndex));

                if (pieceData != null && verifyPiece(pieceIndex, pieceData)) {
                    pieceManager.savePieceData(pieceIndex, pieceData);
                    completedPieces.set(pieceIndex);
                    downloadedCount.incrementAndGet();
                    requestedPieces.clear(pieceIndex);
                    System.out.println("[DownloadSession] Downloaded piece " + pieceIndex +
                            " (" + downloadedCount.get() + "/" + torrent.getPieceCount() + ")");
                    return pieceData;
                }
            } catch (IOException e) {
                System.err.println("[DownloadSession] Failed to download piece " + pieceIndex +
                        " from peer: " + e.getMessage());
            }
        }

        requestedPieces.clear(pieceIndex);
        System.err.println("[DownloadSession] Failed to download piece " + pieceIndex);
        return null;
    }

    private int getPieceSize(int pieceIndex) {
        int totalSize = (int) torrent.getLength();
        int pieceLength = torrent.getPieceLength();
        int lastPieceStart = (torrent.getPieceCount() - 1) * pieceLength;
        int lastPieceSize = (int) (totalSize - lastPieceStart);

        if (pieceIndex == torrent.getPieceCount() - 1) {
            return lastPieceSize;
        }
        return pieceLength;
    }

    public boolean verifyPiece(int pieceIndex, byte[] data) {
        byte[] expectedHash = torrent.getPieceHash(pieceIndex);
        if (expectedHash == null) {
            return false;
        }

        byte[] actualHash = pieceManager.computeSha1(data);
        return Arrays.equals(expectedHash, actualHash);
    }

    public void assembleFile() throws IOException {
        System.out.println("[DownloadSession] Assembling file: " + outputFile.getName());

        File dir = outputFile.getParentFile();
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }

        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(outputFile))) {
            for (int i = 0; i < torrent.getPieceCount(); i++) {
                byte[] piece = pieceManager.loadPieceData(i);
                if (piece == null) {
                    throw new IOException("Missing piece: " + i);
                }
                out.write(piece);
            }
        }

        System.out.println("[DownloadSession] File assembled: " + outputFile.getAbsolutePath());
        completed = true;
    }

    public int getDownloadedCount() {
        return downloadedCount.get();
    }

    public int getTotalPieces() {
        return torrent.getPieceCount();
    }

    public double getProgress() {
        return (double) downloadedCount.get() / torrent.getPieceCount() * 100;
    }

    public boolean isRunning() {
        return running;
    }

    public boolean isCompleted() {
        return completed;
    }

    public List<PeerConnection> getActivePeers() {
        return new ArrayList<>(activePeers);
    }

    public int getActivePeerCount() {
        return activePeers.size();
    }

    public static class PeerInfo {
        private final PeerConnection peer;
        private volatile long bytesDownloaded;

        public PeerInfo(PeerConnection peer) {
            this.peer = peer;
        }

        public PeerConnection getPeer() {
            return peer;
        }

        public void updateResponse(long bytes) {
            this.bytesDownloaded += bytes;
        }

        public long getBytesDownloaded() {
            return bytesDownloaded;
        }
    }
}
