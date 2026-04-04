package bittorrent.protocol;

import bittorrent.PieceManager;
import bittorrent.MetadataStore;
import bittorrent.TorrentFile;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * BitTorrent Peer Wire Protocol Server.
 * Listens for incoming peer connections and manages active peer connections.
 */
public class PeerServer {

    private final int port;
    private final PieceManager pieceManager;
    private final MetadataStore metadataStore;
    private ServerSocket serverSocket;
    private final ExecutorService executor;
    private volatile boolean running = false;
    private final ChokeManager chokeManager;

    // Track active connections per torrent
    private final Map<String, Set<PeerConnection>> torrentPeers;

    // Local bitfields per torrent
    private final Map<String, BitSet> localBitfields;

    // Local peer ID
    private final byte[] peerId;

    public PeerServer(int port, PieceManager pieceManager, MetadataStore metadataStore) {
        this.port = port;
        this.pieceManager = pieceManager;
        this.metadataStore = metadataStore;
        this.executor = Executors.newFixedThreadPool(20);
        this.chokeManager = new ChokeManager();
        this.torrentPeers = new ConcurrentHashMap<>();
        this.localBitfields = new ConcurrentHashMap<>();
        this.peerId = generatePeerId();
    }

    private byte[] generatePeerId() {
        // Generate a standard BitTorrent peer ID: -FSSS0001- + 12 random chars
        byte[] id = new byte[20];
        byte[] prefix = "-FSSS0001-".getBytes();
        System.arraycopy(prefix, 0, id, 0, prefix.length);
        new Random().nextBytes(Arrays.copyOfRange(id, prefix.length, 20));
        return id;
    }

    public void start() throws IOException {
        if (running) {
            throw new IllegalStateException("Peer server already running");
        }

        serverSocket = new ServerSocket(port);
        serverSocket.setReuseAddress(true);
        running = true;

        System.out.println("[PeerServer] Started on port " + port);

        executor.submit(() -> {
            while (running) {
                try {
                    Socket clientSocket = serverSocket.accept();
                    clientSocket.setTcpNoDelay(true);
                    executor.submit(() -> handleIncomingConnection(clientSocket));
                } catch (SocketException e) {
                    if (running) {
                        System.err.println("[PeerServer] Socket error: " + e.getMessage());
                    }
                } catch (IOException e) {
                    if (running) {
                        System.err.println("[PeerServer] Accept error: " + e.getMessage());
                    }
                }
            }
        });

        // Start choke manager evaluation
        executor.submit(this::runChokeManager);
    }

    @SuppressWarnings({"PMD.DoNotUseThreads", "BusyWait"})
    private void runChokeManager() {
        while (running) {
            try {
                Thread.sleep(10000); // Evaluate every 10 seconds

                for (Set<PeerConnection> peers : torrentPeers.values()) {
                    List<PeerConnection> peerList = new ArrayList<>(peers);
                    chokeManager.evaluateChokeState(peerList);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {
            // Ignore close errors
        }

        // Close all peer connections
        for (Set<PeerConnection> peers : torrentPeers.values()) {
            for (PeerConnection peer : peers) {
                peer.disconnect();
            }
        }

        executor.shutdown();
        System.out.println("[PeerServer] Stopped");
    }

    private void handleIncomingConnection(Socket socket) {
        PeerConnection connection = null;
        try {
            connection = new PeerConnection(
                    socket.getInetAddress().getHostAddress(),
                    socket.getPort(),
                    null, // infoHash will be set after handshake
                    peerId
            );

            connection.setPieceManager(pieceManager);
            connection.setListener(new PeerConnectionHandler(connection));

            // Wait for and process handshake
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                 DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()))) {

                // Read handshake
                byte[] handshakeData = new byte[Handshake.HANDSHAKE_LENGTH];
                in.readFully(handshakeData);
                Handshake handshake = Handshake.parse(handshakeData);

                String infoHashHex = bytesToHex(handshake.getInfoHash());

                // Check if we have this torrent
                TorrentFile torrent = metadataStore.getMetadata(infoHashHex);
                if (torrent == null) {
                    System.out.println("[PeerServer] No torrent for infoHash: " + infoHashHex);
                    return;
                }

                // Update connection with infoHash
                connection.setMyBitfield(getLocalBitfield(infoHashHex), torrent.getPieceCount());

                // Send response handshake
                Handshake response = new Handshake(handshake.getInfoHash(), peerId);
                out.write(response.toBytes());
                out.flush();

                // Add to torrent peers
                String key = infoHashHex;
                torrentPeers.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet()).add(connection);
                chokeManager.registerPeer(connection);

                System.out.println("[PeerServer] New peer connection from " + socket.getInetAddress());
            }
        } catch (IOException e) {
            System.err.println("[PeerServer] Error handling connection: " + e.getMessage());
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    public PeerConnection connectToPeer(String ip, int port, String infoHashHex, TorrentFile torrent) {
        try {
            PeerConnection connection = new PeerConnection(ip, port, torrent.getInfoHash(), peerId);
            connection.setPieceManager(pieceManager);
            connection.setMyBitfield(getLocalBitfield(infoHashHex), torrent.getPieceCount());
            connection.setListener(new PeerConnectionHandler(connection));

            // Connect and handshake
            connection.connect();

            // Add to torrent peers
            torrentPeers.computeIfAbsent(infoHashHex, k -> ConcurrentHashMap.newKeySet()).add(connection);
            chokeManager.registerPeer(connection);

            return connection;
        } catch (IOException e) {
            System.err.println("[PeerServer] Failed to connect to peer " + ip + ":" + port);
            return null;
        }
    }

    public void broadcastHave(String infoHashHex, int pieceIndex) {
        Set<PeerConnection> peers = torrentPeers.get(infoHashHex);
        if (peers == null) return;

        BTMessage haveMsg = BTMessage.have(pieceIndex);
        for (PeerConnection peer : peers) {
            if (peer.isConnected()) {
                peer.sendMessage(haveMsg);
            }
        }
    }

    public void updateLocalBitfield(String infoHashHex, int pieceIndex) {
        BitSet bitfield = localBitfields.computeIfAbsent(infoHashHex, k -> new BitSet());
        bitfield.set(pieceIndex);
    }

    private BitSet getLocalBitfield(String infoHashHex) {
        return localBitfields.getOrDefault(infoHashHex, new BitSet());
    }

    public int getPeerCount(String infoHashHex) {
        Set<PeerConnection> peers = torrentPeers.get(infoHashHex);
        return peers != null ? peers.size() : 0;
    }

    public List<PeerConnection> getPeers(String infoHashHex) {
        Set<PeerConnection> peers = torrentPeers.get(infoHashHex);
        return peers != null ? new ArrayList<>(peers) : Collections.emptyList();
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private class PeerConnectionHandler implements PeerConnection.PeerConnectionListener {

        PeerConnectionHandler(PeerConnection peer) {
        }

        @Override
        public void onConnect(PeerConnection peer) {
            System.out.println("[PeerServer] Peer connected: " + peer.getPeerId());
        }

        @Override
        public void onDisconnect(PeerConnection peer) {
            System.out.println("[PeerServer] Peer disconnected: " + peer.getPeerId());
            chokeManager.unregisterPeer(peer);

            // Remove from all torrent peer sets
            for (Map.Entry<String, Set<PeerConnection>> entry : torrentPeers.entrySet()) {
                entry.getValue().remove(peer);
            }
        }

        @Override
        public void onChoked(PeerConnection peer) {
            chokeManager.recordSnub(peer);
        }

        @Override
        public void onUnchoked(PeerConnection peer) {
            // Peer unchoked us
        }

        @Override
        public void onHave(PeerConnection peer, int pieceIndex) {
            chokeManager.recordPiece(peer);
        }

        @Override
        public void onPieceReceived(PeerConnection peer, int pieceIndex, int offset, byte[] data) {
            chokeManager.recordDownload(peer, data.length);
        }

        @Override
        public void onMessage(PeerConnection peer, BTMessage message) {
            // Can log or process specific messages here
        }
    }
}
