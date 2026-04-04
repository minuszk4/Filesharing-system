package bittorrent;

import core.Contact;
import dht.KademliaNode;
import util.HashUtil;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

public class TorrentManager {
    private final PieceManager pieceManager;
    private final KademliaNode dhtNode;
    private final ExecutorService executor = Executors.newFixedThreadPool(50);
    private final MetadataStore metadataStore;
    public static final int PIECE_TIMEOUT_MS = 60000; // 60 seconds per piece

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

            // 2. Generate piece hashes (SHA-1 of each piece data)
            for (int i = 0; i < pieces.size(); i++) {
                byte[] pieceData = pieces.get(i);
                byte[] pieceHash = HashUtil.sha1Bytes(pieceData); // Compute SHA-1 hash
                torrent.addPieceHash(i, pieceHash);
            }
            torrent.generateInfoHash();
            String infoHash = torrent.getInfoHashHex();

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

        } catch (IOException e) {
            System.err.println("[seedFile] Error: " + e.getMessage());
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


    // ================== FIND PEERS ==================
    public void findPeers(String infoHash) {
        List<Contact> contacts = dhtNode.findPeers(infoHash);
        System.out.println("Found " + contacts.size() + " peers for infoHash: " + infoHash);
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

        // 2. Event-driven architecture: Lock + Condition (không polling)
        ReentrantLock lock = new ReentrantLock();
        Condition pieceAvailable = lock.newCondition();
        ConcurrentHashMap<Integer, byte[]> buffer = new ConcurrentHashMap<>();
        AtomicInteger nextToWrite = new AtomicInteger(0);
        AtomicInteger downloadedCount = new AtomicInteger(0);
        AtomicInteger failedCount = new AtomicInteger(0);
        AtomicInteger inFlightCount = new AtomicInteger(totalPieces);

        // Retry + Backpressure config
        int maxRetries = 3;
        int retryDelayMs = 500;
        int maxBufferSize = 50; // Backpressure: giới hạn buffer

        System.out.println("[TorrentManager] Streaming pieces to client...");

        // 3. Producer: Download tasks với retry + backpressure signal
        for (int i = 0; i < totalPieces; i++) {
            final int pieceIndex = i;
            executor.submit(() -> {
                byte[] piece = null;
                Exception lastError = null;

                try {
                    for (int retry = 0; retry < maxRetries; retry++) {
                        try {
                            String pieceKey = infoHash + ":" + pieceIndex;
                            piece = dhtNode.retrievePiece(pieceKey);

                            if (piece != null) {
                                String actualHash = HashUtil.sha1(piece);
                                String expectedHash = torrent.getPieces().get(pieceIndex);

                                if (actualHash.equals(expectedHash)) {
                                    break; // Success
                                } else {
                                    System.err.println("❌ Hash mismatch for piece " + pieceIndex + " (retry " + (retry + 1) + ")");
                                    piece = null;
                                }
                            }
                        } catch (Exception e) {
                            lastError = e;
                            System.err.println("⚠️ Retry " + (retry + 1) + "/" + maxRetries + " for piece " + pieceIndex + ": " + e.getMessage());
                        }

                        if (piece == null && retry < maxRetries - 1) {
                            try {
                                Thread.sleep(retryDelayMs * (retry + 1)); // Exponential backoff
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                return;
                            }
                        }
                    }

                    if (piece != null) {
                        // Backpressure: chờ buffer có space
                        while (buffer.size() >= maxBufferSize) {
                            try {
                                Thread.sleep(5);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                return;
                            }
                        }

                        // Signal producer: thêm vào buffer + notify consumer
                        lock.lock();
                        try {
                            buffer.put(pieceIndex, piece);
                            pieceAvailable.signalAll();
                        } finally {
                            lock.unlock();
                        }

                        int count = downloadedCount.incrementAndGet();
                        System.out.println("✅ Downloaded piece " + pieceIndex
                                + " (" + count + "/" + totalPieces + ") - " + piece.length + " bytes");
                    } else {
                        System.err.println("❌ Failed to download piece " + pieceIndex + " after " + maxRetries + " retries");
                        if (lastError != null) {
                            lastError.printStackTrace();
                        }
                        failedCount.incrementAndGet();
                    }
                } finally {
                    inFlightCount.decrementAndGet();
                }
            });
        }

        // 4. Consumer: Event-driven streaming - sử dụng Condition thay vì polling
        long totalBytesWritten = 0;
        long startTime = System.currentTimeMillis();

        while (nextToWrite.get() < totalPieces) {
            int idx = nextToWrite.get();

            lock.lock();
            try {
                // Timeout cho từng piece (không phải global)
                long elapsed = System.currentTimeMillis() - startTime;
                long pieceTimeout = PIECE_TIMEOUT_MS + (idx * 100L); // Tăng timeout theo index

                if (elapsed > pieceTimeout && !buffer.containsKey(idx)) {
                    // Kiểm tra xem có phải failed hay đang đợi
                    if (failedCount.get() > 0 || inFlightCount.get() == 0) {
                        throw new RuntimeException("Timeout waiting for piece " + idx + " after " + (elapsed / 1000) + "s");
                    }
                }

                // Nếu piece chưa có, await với timeout
                if (!buffer.containsKey(idx)) {
                    // Check lại lần cuối trước khi await
                    if (inFlightCount.get() == 0 && !buffer.containsKey(idx)) {
                        // Không còn piece nào đang download, piece này đã fail
                        throw new RuntimeException("Piece " + idx + " will never arrive (download failed or timed out)");
                    }

                    boolean signaled = pieceAvailable.await(100, TimeUnit.MILLISECONDS);
                    if (!signaled && !buffer.containsKey(idx)) {
                        // Timeout nhỏ, continue để check lại
                        continue;
                    }
                }

                // Lấy piece từ buffer
                byte[] piece = buffer.remove(idx);
                if (piece != null) {
                    outputStream.write(piece);
                    outputStream.flush();
                    totalBytesWritten += piece.length;
                    System.out.println("📤 Streamed piece " + idx + "/" + totalPieces
                            + " (" + piece.length + " bytes) - Total: " + totalBytesWritten + " bytes");
                    nextToWrite.incrementAndGet();
                }

            } catch (InterruptedException e) {
                // Handle interrupted gracefully - client disconnected or timeout
                System.out.println("⚠️ [TorrentManager] Stream interrupted at piece " + idx);
                Thread.currentThread().interrupt();
                break; // Exit streaming loop gracefully
            } finally {
                lock.unlock();
            }
        }

        outputStream.flush();

        // 5. Verify completion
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
    }
}
