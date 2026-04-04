package bittorrent.protocol;

import bittorrent.PieceManager;
import java.io.*;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.BitSet;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Full BitTorrent Wire Protocol Peer Connection.
 * Implements:
 * - Protocol handshake
 * - Message exchange (choke/unchoke, interested, bitfield, request/piece)
 * - Piece downloading
 */
public class PeerConnection implements Runnable {

    private final String ip;
    private final int port;
    private Socket socket;
    private DataInputStream in;
    private DataOutputStream out;
    private final byte[] infoHash;
    private byte[] peerId;

    // Connection state
    private volatile boolean connected = false;
    private volatile boolean running = false;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    // Peer state
    private volatile boolean amChoked = true;
    private volatile boolean amInterested = false;
    private volatile boolean peerInterested = false;
    private BitSet peerBitfield;
    private BitSet myBitfield;
    private int pieceCount;

    // Piece manager for data operations
    private PieceManager pieceManager;

    // Statistics
    private final AtomicLong bytesDownloaded = new AtomicLong(0);
    private final AtomicLong bytesUploaded = new AtomicLong(0);
    private volatile long lastMessageTime = System.currentTimeMillis();
    private volatile boolean snubbing = false;

    // Callbacks
    private PeerConnectionListener listener;

    // Pending requests using CompletableFuture (no busy-waiting)
    private final Map<Integer, CompletableFuture<byte[]>> pendingRequests = new ConcurrentHashMap<>();

    public PeerConnection(String ip, int port, byte[] infoHash, byte[] peerId) {
        this.ip = ip;
        this.port = port;
        this.infoHash = infoHash;
        this.peerId = peerId;
    }

    public void connect() throws IOException {
        socket = new Socket(ip, port);
        socket.setSoTimeout(30000);
        socket.setTcpNoDelay(true);
        in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        connected = true;
        running = true;

        // Start message reader
        executor.submit(this);
    }

    public void disconnect() {
        running = false;
        connected = false;
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException e) {
            // Ignore close errors
        }
        executor.shutdown();
    }

    @Override
    public void run() {
        try {
            // Perform handshake
            if (!performHandshake()) {
                disconnect();
                return;
            }

            // Send initial messages
            sendBitfield();
            if (myBitfield.cardinality() > 0) {
                sendMessage(BTMessage.interested());
                amInterested = true;
            }

            // Main message loop
            while (running && connected) {
                try {
                    readMessage();
                } catch (SocketTimeoutException e) {
                    if (System.currentTimeMillis() - lastMessageTime > 120000) {
                        System.out.println("[PeerConnection] Timeout, disconnecting");
                        break;
                    }
                }
            }
        } catch (IOException e) {
            if (running) {
                System.err.println("[PeerConnection] IO error: " + e.getMessage());
            }
        } finally {
            disconnect();
            if (listener != null) {
                listener.onDisconnect(this);
            }
        }
    }

    private boolean performHandshake() throws IOException {
        // Send handshake
        Handshake handshake = new Handshake(infoHash, peerId);
        out.write(handshake.toBytes());
        out.flush();

        // Read handshake response
        byte[] response = new byte[Handshake.HANDSHAKE_LENGTH];
        in.readFully(response);

        Handshake peerHandshake = Handshake.parse(response);

        // Verify info hash matches
        if (!java.util.Arrays.equals(peerHandshake.getInfoHash(), infoHash)) {
            System.err.println("[PeerConnection] Info hash mismatch!");
            return false;
        }

        this.peerId = peerHandshake.getPeerId();
        System.out.println("[PeerConnection] Handshake successful with " + getPeerId());

        return true;
    }

    private void readMessage() throws IOException {
        // Read message length (4 bytes)
        byte[] lenBytes = new byte[4];
        in.readFully(lenBytes);
        int length = ByteBuffer.wrap(lenBytes).getInt();

        if (length == 0) {
            // Keep-alive
            lastMessageTime = System.currentTimeMillis();
            return;
        }

        // Read message ID and payload
        byte[] messageData = new byte[length];
        in.readFully(messageData);
        lastMessageTime = System.currentTimeMillis();

        BTMessage message = BTMessage.parse(ByteBuffer.allocate(4 + length)
                .putInt(length).put(messageData).array());

        handleMessage(message);
    }

    private void handleMessage(BTMessage message) {
        switch (message.getType()) {
            case BTMessage.CHOKE -> handleChoke();
            case BTMessage.UNCHOKE -> handleUnchoke();
            case BTMessage.INTERESTED -> handleInterested();
            case BTMessage.NOT_INTERESTED -> handleNotInterested();
            case BTMessage.HAVE -> handleHave(message);
            case BTMessage.BITFIELD -> handleBitfield(message);
            case BTMessage.REQUEST -> handleRequest(message);
            case BTMessage.PIECE -> handlePiece(message);
            case BTMessage.CANCEL -> handleCancel(message);
            default -> System.out.println("[PeerConnection] Unknown message: " + message.getType());
        }

        if (listener != null) {
            listener.onMessage(this, message);
        }
    }

    private void handleChoke() {
        amChoked = true;
        // Clear pending requests
        pendingRequests.clear();
        snubbing = true;
        System.out.println("[PeerConnection] Choked by peer");
        if (listener != null) {
            listener.onChoked(this);
        }
    }

    private void handleUnchoke() {
        amChoked = false;
        snubbing = false;
        System.out.println("[PeerConnection] Unchoked by peer");
        if (listener != null) {
            listener.onUnchoked(this);
        }
    }

    private void handleInterested() {
        peerInterested = true;
        System.out.println("[PeerConnection] Peer is interested");
    }

    private void handleNotInterested() {
        peerInterested = false;
        System.out.println("[PeerConnection] Peer is not interested");
    }

    private void handleHave(BTMessage message) {
        int pieceIndex = message.getPieceIndex();
        if (peerBitfield == null) {
            peerBitfield = new BitSet(pieceCount);
        }
        peerBitfield.set(pieceIndex);
        System.out.println("[PeerConnection] Peer has piece " + pieceIndex);

        if (listener != null) {
            listener.onHave(this, pieceIndex);
        }
    }

    private void handleBitfield(BTMessage message) {
        peerBitfield = message.getBitfield();
        System.out.println("[PeerConnection] Received bitfield: " + peerBitfield.cardinality() + " pieces");
    }

    private void handleRequest(BTMessage message) {
        if (amChoked) {
            return; // Should not receive requests while choked
        }

        int pieceIndex = message.getPieceIndex();
        int offset = message.getPieceOffset();
        int length = message.getRequestLength();

        try {
            byte[] data = pieceManager.getBlock(pieceIndex, offset, length);
            if (data != null) {
                BTMessage pieceMsg = BTMessage.piece(pieceIndex, offset, data);
                sendMessage(pieceMsg);
                bytesUploaded.addAndGet(data.length);
            }
        } catch (IOException e) {
            System.err.println("[PeerConnection] Error reading piece: " + e.getMessage());
        }
    }

    private void handlePiece(BTMessage message) {
        int pieceIndex = message.getPieceIndex();
        int offset = message.getPieceOffset();
        byte[] data = message.getPieceData();

        CompletableFuture<byte[]> future = pendingRequests.remove(pieceIndex);
        if (future != null) {
            future.complete(data);
            bytesDownloaded.addAndGet(data.length);
            snubbing = false;
        }

        if (listener != null) {
            listener.onPieceReceived(this, pieceIndex, offset, data);
        }
    }

    private void handleCancel(BTMessage message) {
        int pieceIndex = message.getPieceIndex();
        pendingRequests.remove(pieceIndex);
    }

    public void sendMessage(BTMessage message) {
        try {
            synchronized (this) {
                out.write(message.toBytes());
                out.flush();
            }
        } catch (IOException e) {
            System.err.println("[PeerConnection] Error sending message: " + e.getMessage());
            disconnect();
        }
    }

    private void sendBitfield() {
        if (myBitfield != null && myBitfield.cardinality() > 0) {
            BTMessage bitfieldMsg = BTMessage.bitfield(myBitfield, pieceCount);
            sendMessage(bitfieldMsg);
        }
    }

    // ==================== Public API ====================

    public void setPieceManager(PieceManager pieceManager) {
        this.pieceManager = pieceManager;
    }

    public void setMyBitfield(BitSet bitfield, int pieceCount) {
        this.myBitfield = bitfield;
        this.pieceCount = pieceCount;
    }

    public void setListener(PeerConnectionListener listener) {
        this.listener = listener;
    }

    public void requestPiece(int pieceIndex, int offset, int length) throws IOException {
        if (amChoked) {
            throw new IOException("Cannot request while choked");
        }

        pendingRequests.put(pieceIndex, new CompletableFuture<>());
        BTMessage requestMsg = BTMessage.request(pieceIndex, offset, length);
        sendMessage(requestMsg);
    }

    public void cancelRequest(int pieceIndex) {
        CompletableFuture<byte[]> future = pendingRequests.remove(pieceIndex);
        if (future != null) {
            future.cancel(false);
        }
        BTMessage cancelMsg = BTMessage.cancel(pieceIndex, 0, 0);
        sendMessage(cancelMsg);
    }

    @SuppressWarnings({"PMD.DoNotUseThreads", "PMD.AvoidUsingHardCodedIP", "unused"})
    public byte[] requestPiece(@SuppressWarnings("unused") byte[] infoHash,
                               @SuppressWarnings("unused") int pieceIndex,
                               @SuppressWarnings("unused") int offset,
                               @SuppressWarnings("unused") int length) throws IOException {
        if (amChoked) {
            throw new IOException("Cannot request while choked");
        }

        // Create future for this request
        CompletableFuture<byte[]> future = new CompletableFuture<>();
        pendingRequests.put(pieceIndex, future);

        // Send request
        BTMessage requestMsg = BTMessage.request(pieceIndex, offset, length);
        sendMessage(requestMsg);

        // Wait for response using CompletableFuture (no busy-waiting)
        try {
            return future.get(30, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            pendingRequests.remove(pieceIndex);
            throw new IOException("Request timed out after 30 seconds");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pendingRequests.remove(pieceIndex);
            throw new IOException("Request interrupted");
        } catch (ExecutionException e) {
            pendingRequests.remove(pieceIndex);
            throw new IOException("Request failed: " + e.getCause().getMessage());
        }
    }

    // ==================== Getters ====================

    public String getIp() {
        return ip;
    }

    public int getPort() {
        return port;
    }

    public String getPeerId() {
        return peerId != null ? new String(peerId) : "unknown";
    }

    public boolean isConnected() {
        return connected && socket != null && !socket.isClosed();
    }

    public boolean isChoked() {
        return amChoked;
    }

    public void setChoked(boolean choked) {
        this.amChoked = choked;
    }

    public boolean isInterested() {
        return amInterested;
    }

    public boolean isPeerInterested() {
        return peerInterested;
    }

    public boolean isSnubbing() {
        return snubbing;
    }

    public BitSet getPeerBitfield() {
        return peerBitfield != null ? (BitSet) peerBitfield.clone() : new BitSet(0);
    }

    public long getBytesDownloaded() {
        return bytesDownloaded.get();
    }

    public long getBytesUploaded() {
        return bytesUploaded.get();
    }

    // ==================== Inner Classes ====================

    // ==================== Listener Interface ====================

    public interface PeerConnectionListener {
        void onConnect(PeerConnection peer);
        void onDisconnect(PeerConnection peer);
        void onChoked(PeerConnection peer);
        void onUnchoked(PeerConnection peer);
        void onHave(PeerConnection peer, int pieceIndex);
        void onPieceReceived(PeerConnection peer, int pieceIndex, int offset, byte[] data);
        void onMessage(PeerConnection peer, BTMessage message);
    }
}
