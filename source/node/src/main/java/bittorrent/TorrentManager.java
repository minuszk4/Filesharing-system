package bittorrent;

import core.Contact;
import dht.KademliaNode;
import util.HashUtil;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public class TorrentManager {
    private final PieceManager pieceManager;
    private final KademliaNode dhtNode;
    private final ExecutorService executor = Executors.newFixedThreadPool(50);
    private final Map<String, List<PeerConnection>> peerMap = new ConcurrentHashMap<>();
    private final MetadataStore metadataStore;
    public TorrentManager(PieceManager pieceManager, KademliaNode dhtNode, MetadataStore metadataStore) {
        this.pieceManager = pieceManager;
        this.dhtNode = dhtNode;
        this.metadataStore = metadataStore;
    }

    public TorrentFile seedFile(File file) {
        try {
            System.out.println("[seedFile] Start seeding file: " + file.getName());

            // 1. Tạo TorrentFile và chia pieces
            TorrentFile torrent = new TorrentFile(file.getName(), file.length(), 256 * 1024);
            List<byte[]> pieces = pieceManager.loadFile(file);

            System.out.println("[seedFile] File split into " + pieces.size() + " pieces");

            // 2. Generate piece hashes
            for (byte[] pieceData : pieces) {
                torrent.addPieceHash(pieceData);
            }
            torrent.generateInfoHash();
            String infoHash = torrent.getInfoHash();

            System.out.println("[seedFile] Generated infoHash: " + infoHash);

            // 3. Lưu metadata local
            metadataStore.storeMetadata(torrent);

            // 4. PHÂN TÁN PIECES THEO DHT ROUTING
            distributeViaDHT(infoHash, pieces);

            // 5. Announce file lên DHT
            dhtNode.storePeer(infoHash);
            // store metadata
            dhtNode.storeMetadataToDHT(torrent);

            System.out.println("[seedFile] Finished seeding file: " + file.getName());
            return torrent;

        } catch (Exception e) {
            System.err.println("[seedFile] Error: " + e.getMessage());
            e.printStackTrace();
            return null;
        }
    }
    private void distributeViaDHT(String infoHash, List<byte[]> pieces) {
        System.out.println("[distributeViaDHT] Distributing " + pieces.size() + " pieces via DHT");

        for (int i = 0; i < pieces.size(); i++) {
            final int pieceIndex = i;
            final byte[] pieceData = pieces.get(i);

            executor.submit(() -> {
                try {
                    String pieceKey = infoHash + ":" + pieceIndex;

                    dhtNode.storePiece(pieceKey, pieceData);

                    System.out.println("✅ Piece " + pieceIndex + " distributed via DHT");

                } catch (Exception e) {
                    System.err.println("❌ Failed to distribute piece " + pieceIndex + ": " + e.getMessage());
                }
            });
        }
    }
    // Hàm tiện ích để log byte[] dưới dạng hex
    private String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }


    // ================== FIND PEERS ==================
    public void findPeers(String infoHash) {
        List<Contact> contacts = dhtNode.findPeers(infoHash);
        List<PeerConnection> peers = new ArrayList<>();
        for (Contact c : contacts) {
            peers.add(new PeerConnection(c.getIp(), c.getPort(),metadataStore));
        }
        peerMap.put(infoHash, peers);
        System.out.println("Found " + peers.size() + " peers for infoHash: " + infoHash);
    }
    // Fetch metadata
    public TorrentFile fetchMetadata(String infoHash) {
        // 1. Kiểm tra local cache trước
        if(metadataStore.hasMetadata(infoHash)) {
            System.out.println("✅ Found metadata in local cache: " + infoHash);
            return metadataStore.getMetadata(infoHash);
        }

        System.out.println("🔍 Fetching metadata from DHT for: " + infoHash);

        // 2. Lấy metadata trực tiếp từ DHT
        TorrentFile metadata = dhtNode.getMetadataFromDHT(infoHash);

        if(metadata != null) {
            System.out.println("✅ Retrieved metadata from DHT: " + infoHash);
            metadataStore.storeMetadata(metadata);
            return metadata;
        }

        System.out.println("❌ Failed to find metadata for: " + infoHash);
        return null;
    }
    public void downloadAndStream(String infoHash, OutputStream outputStream) throws Exception {
        System.out.println("[TorrentManager] Starting streaming download: " + infoHash);

        // 1. Lấy metadata
        TorrentFile torrent = fetchMetadata(infoHash);
        if (torrent == null) {
            throw new RuntimeException("Cannot fetch metadata for: " + infoHash);
        }

        int totalPieces = torrent.getPieces().size();
        System.out.println("[TorrentManager] Total pieces: " + totalPieces);

        // 2. Download pieces song song
        ConcurrentHashMap<Integer, byte[]> downloadedPieces = new ConcurrentHashMap<>();
        CountDownLatch latch = new CountDownLatch(totalPieces);
        AtomicInteger downloadedCount = new AtomicInteger(0);
        AtomicInteger failedCount = new AtomicInteger(0);

        for (int i = 0; i < totalPieces; i++) {
            final int pieceIndex = i;
            executor.submit(() -> {
                try {
                    String pieceKey = infoHash + ":" + pieceIndex;

                    // Lấy piece từ DHT
                    byte[] piece = dhtNode.retrievePiece(pieceKey);

                    if (piece != null) {
                        // Verify hash
                        String actualHash = HashUtil.sha1(piece);
                        String expectedHash = torrent.getPieces().get(pieceIndex);

                        if (actualHash.equals(expectedHash)) {
                            downloadedPieces.put(pieceIndex, piece);
                            int count = downloadedCount.incrementAndGet();
                            System.out.println("✅ Downloaded piece " + pieceIndex
                                    + " (" + count + "/" + totalPieces + ") - " + piece.length + " bytes");
                        } else {
                            System.err.println("❌ Hash mismatch for piece " + pieceIndex);
                            failedCount.incrementAndGet();
                        }
                    } else {
                        System.err.println("❌ Failed to download piece " + pieceIndex);
                        failedCount.incrementAndGet();
                    }

                } catch (Exception e) {
                    System.err.println("❌ Error downloading piece " + pieceIndex + ": " + e.getMessage());
                    failedCount.incrementAndGet();
                } finally {
                    latch.countDown();
                }
            });
        }

        System.out.println("[TorrentManager] Streaming pieces to client...");

        // ✅ GHI TRỰC TIẾP VÀO outputStream (KHÔNG DÙNG BUFFER)
        long totalBytesWritten = 0;

        try {
            for (int i = 0; i < totalPieces; i++) {
                // Đợi piece i
                byte[] piece = null;
                int attempts = 0;
                while (piece == null && attempts < 600) { // Tăng timeout lên 60s
                    piece = downloadedPieces.get(i);
                    if (piece == null) {
                        Thread.sleep(100);
                        attempts++;
                    }
                }

                if (piece == null) {
                    throw new RuntimeException("Timeout waiting for piece " + i + " after 60s");
                }

                outputStream.write(piece);
                outputStream.flush(); // Flush ngay sau mỗi piece

                totalBytesWritten += piece.length;
                System.out.println("📤 Streamed piece " + i + "/" + totalPieces
                        + " (" + piece.length + " bytes) - Total: " + totalBytesWritten + " bytes");
            }

            outputStream.flush();

            boolean completed = latch.await(30, TimeUnit.SECONDS);

            if (!completed) {
                System.err.println("⚠️ Warning: Not all download tasks completed");
            }

            System.out.println("✅ [TorrentManager] Streaming completed");
            System.out.println("   Total bytes written: " + totalBytesWritten);
            System.out.println("   Expected file size: " + torrent.getFileSize());
            System.out.println("   Downloaded pieces: " + downloadedCount.get() + "/" + totalPieces);
            System.out.println("   Failed pieces: " + failedCount.get());

            if (totalBytesWritten != torrent.getFileSize()) {
                System.err.println("⚠️ WARNING: File size mismatch!");
            }

            if (failedCount.get() > 0) {
                throw new RuntimeException("Download completed with " + failedCount.get() + " failed pieces");
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Streaming interrupted", e);
        }
    }


}
