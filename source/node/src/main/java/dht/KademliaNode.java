package dht;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import bittorrent.MetadataStore;
import bittorrent.PeerServer;
import bittorrent.PieceManager;
import bittorrent.TorrentFile;
import core.Contact;
import core.NodeID;
import file.FileManager;

public class KademliaNode implements Serializable {
    private static final long serialVersionUID = 1L;
    private final String dataDir;
    private final String nodeIdFile;
    private final String datastoreFile;
    private final String routingTableFile;

    private final NodeID localNodeId;
    private final RoutingTable routingTable;
    private final DataStore dataStore;
    private final KademliaServer server;
    private final KademliaRPC rpc;
    private final int port;
    private final InetAddress localAddress;
    private PeerServer peerServer;
    private final int peerPort;
    private final PieceManager pieceManager;
    private MetadataStore metadataStore;

    // Piece location tracking: pieceKey -> list of nodes that have this piece
    private final Map<String, Set<Contact>> pieceLocations = new ConcurrentHashMap<>();
    public static final int ALPHA = 3;
    public static final int K = 20;
    public static final long TIMEOUT_MS = 5000;
    private final int httpPort;
    private final ExecutorService storeExecutor = Executors.newFixedThreadPool(50);
    private ScheduledExecutorService scheduler;

    public KademliaNode(int port) throws Exception {
        this.port = port;
        this.httpPort = parseHttpPort();

        String envDataPath = System.getenv("DATA_PATH");
        this.dataDir = (envDataPath != null && !envDataPath.isBlank()) ? envDataPath : "data";
        this.nodeIdFile = dataDir + "/node_id.dat";
        this.datastoreFile = dataDir + "/datastore.db";
        this.routingTableFile = dataDir + "/routing_table.dat";

        // Initialize data directory
        Files.createDirectories(Paths.get(dataDir));

        // Load or create persistent NodeID
        this.localNodeId = loadOrCreateNodeId();

        FileManager fileManager = new FileManager();
        this.pieceManager = new PieceManager(fileManager);

        // Try to get local address, fallback to loopback
        InetAddress addr;
        try {
            addr = InetAddress.getLocalHost();
        } catch (UnknownHostException e) {
            addr = InetAddress.getLoopbackAddress();
        }
        this.localAddress = addr;

        this.routingTable = new RoutingTable(localNodeId);
        this.dataStore = new DataStore();

        // Load persisted data
        loadPersistedData();

        this.server = new KademliaServer(this, port);
        this.rpc = new KademliaRPC(this, server.getSocket());
        this.peerPort = port + 1000;

        System.out.println("Kademlia Node initialized: " + localNodeId + " at " + localAddress.getHostAddress() + ":" + port);
    }

    private int parseHttpPort() {
        String envPort = System.getenv("HTTP_PORT");
        if (envPort != null && !envPort.isEmpty()) {
            try {
                return Integer.parseInt(envPort);
            } catch (NumberFormatException e) {
                System.err.println("Invalid HTTP_PORT env var: " + e.getMessage());
            }
        }
        return 8080; // default
    }

    private NodeID loadOrCreateNodeId() {
        Path nodeIdPath = Paths.get(nodeIdFile);
        try {
            if (Files.exists(nodeIdPath)) {
                byte[] bytes = Files.readAllBytes(nodeIdPath);
                if (bytes.length == NodeID.ID_LENGTH) {
                    NodeID id = new NodeID(bytes);
                    System.out.println("Loaded persistent NodeID: " + id);
                    return id;
                }
            }
        } catch (IOException e) {
            System.err.println("Failed to load NodeID from file: " + e.getMessage());
        }

        // Create new random NodeID
        NodeID newId = NodeID.random();
        try {
            Files.write(nodeIdPath, newId.getBytes());
            System.out.println("Created new persistent NodeID: " + newId);
        } catch (IOException e) {
            System.err.println("Failed to persist NodeID: " + e.getMessage());
        }
        return newId;
    }

    private void loadPersistedData() {
        // Load DataStore
        try {
            Path storePath = Paths.get(datastoreFile);
                if (Files.exists(storePath)) {
                    dataStore.load(storePath.toFile());
                    System.out.println("Loaded persisted DataStore: " + dataStore.size() + " entries");
                }
            } catch (IOException | ClassNotFoundException e) {
                System.err.println("Failed to load DataStore: " + e.getMessage());
            }

        // Load RoutingTable
        try {
            Path rtPath = Paths.get(routingTableFile);
                if (Files.exists(rtPath)) {
                    routingTable.load(rtPath.toFile());
                    System.out.println("Loaded persisted RoutingTable: " + routingTable.getTotalContacts() + " contacts");
                }
            } catch (IOException | ClassNotFoundException e) {
                System.err.println("Failed to load RoutingTable: " + e.getMessage());
            }
    }

    public void savePersistedData() {
        try {
            // Save DataStore
            Files.createDirectories(Paths.get(dataDir));
            dataStore.save(Paths.get(datastoreFile).toFile());
            System.out.println("Saved DataStore: " + dataStore.size() + " entries");

            // Save RoutingTable
            routingTable.save(Paths.get(routingTableFile).toFile());
        } catch (IOException e) {
            System.err.println("Failed to persist data: " + e.getMessage());
        }
    }

    private void startPeriodicTasks() {
        scheduler = Executors.newScheduledThreadPool(2);

        // Periodic DataStore cleanup and save
        scheduler.scheduleAtFixedRate(() -> {
            try {
                dataStore.cleanup();
            } catch (Exception e) {
                System.err.println("DataStore cleanup error: " + e.getMessage());
            }
        }, 5, 5, TimeUnit.MINUTES);

        // Periodic routing table save
        scheduler.scheduleAtFixedRate(() -> {
            try {
                routingTable.save(Paths.get(routingTableFile).toFile());
            } catch (IOException e) {
                System.err.println("RoutingTable save error: " + e.getMessage());
            }
        }, 1, 1, TimeUnit.MINUTES);

        // Periodic bucket refresh
        scheduler.scheduleAtFixedRate(() -> {
            try {
                refreshStaleBuckets();
            } catch (Exception e) {
                System.err.println("Bucket refresh error: " + e.getMessage());
            }
        }, 15, 15, TimeUnit.MINUTES);

        // JVM shutdown hook for persistence
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("JVM shutdown: saving persisted data...");
            savePersistedData();
        }));
    }

    private void refreshStaleBuckets() {
        List<KBucket> staleBuckets = routingTable.getStaleBuckets();
        for (KBucket bucket : staleBuckets) {
            NodeID targetId = bucket.getRandomNodeInBucket();
            if (targetId != null) {
                try {
                    // Send find_node to refresh bucket
                    List<Contact> contacts = routingTable.findClosestContacts(targetId, KademliaNode.ALPHA);
                    for (Contact contact : contacts) {
                        rpc.findNodeAsync(contact, targetId);
                    }
                } catch (Exception e) {
                    // Ignore refresh failures
                }
            }
        }
    }

    public int getHttp_port() { return httpPort; }

    public void startPeerServer(PieceManager pieceManager, MetadataStore metadataStore) throws IOException {
        if (peerServer != null) throw new IllegalStateException("Peer server already started");
        peerServer = new PeerServer(peerPort, pieceManager, metadataStore);
        this.metadataStore = metadataStore;
//        peerServer.start();
        System.out.println("Peer Server started on port " + peerPort);
    }

    public void stopPeerServer() {
        if (peerServer != null) {
//            peerServer.stop();
            peerServer = null;
        }
    }
    public void storePiece(String pieceKey, byte[] pieceData) {
        // 1. Store locally FIRST (this node is always responsible for pieces it distributes)
        try {
            pieceManager.savePieceData(pieceKey, pieceData);
            System.out.println("✅ Stored piece locally: " + pieceKey);
        } catch (IOException e) {
            System.err.println("❌ Failed to store locally: " + e.getMessage());
        }

        // 2. Track that this node has the piece
        Contact selfContact = new Contact(localNodeId, localAddress, port, httpPort);
        pieceLocations.computeIfAbsent(pieceKey, k -> ConcurrentHashMap.newKeySet()).add(selfContact);

        // 3. Broadcast to ALL known nodes for redundancy
        List<Contact> allNodes = new ArrayList<>(routingTable.getAllContacts());

        System.out.println("[storePiece] Broadcasting to " + allNodes.size() + " nodes for: " + pieceKey);

        for (Contact node : allNodes) {
            if (node.getNodeId().equals(localNodeId)) {
                continue; // Skip self
            }
            final Contact targetNode = node;
            storeExecutor.submit(() -> {
                boolean success = rpc.sendStorePiece(targetNode, pieceKey, pieceData);
                if (success) {
                    System.out.println("✅ Sent piece to " + targetNode.getIp() + ":" + targetNode.getPort());
                }
            });
        }
    }

    public void start() {
        server.start();
        startPeriodicTasks();
        System.out.println("Kademlia Node started on port: " + port);
    }

    public void stop() {
        savePersistedData();
        server.stop();
        rpc.shutdown();
        if (scheduler != null) {
            scheduler.shutdown();
        }
        System.out.println("Kademlia Node stopped");
    }

    public void bootstrap(String bootstrapIp, int bootstrapPort) throws Exception {
        NodeID bootstrapNodeId = NodeID.fromHash(bootstrapIp + ":" + bootstrapPort);
        Contact bootstrapContact = new Contact(bootstrapNodeId, InetAddress.getByName(bootstrapIp), bootstrapPort, httpPort);

        System.out.println("Bootstrapping to: " + bootstrapIp + ":" + bootstrapPort);
        Contact actualContact = rpc.ping(bootstrapContact);

        if (actualContact != null) {
            routingTable.addContact(actualContact);
            nodeLookup(localNodeId);
            System.out.println("Successfully bootstrapped to network");
        } else {
            throw new Exception("Failed to connect to bootstrap node");
        }
    }

    // Store generic key-value
    public void store(NodeID key, byte[] value) {
        List<Contact> closestNodes = nodeLookup(key);
        int successCount = 0;
        for (Contact contact : closestNodes) {
            if (rpc.store(contact, key, value)) successCount++;
        }
        System.out.println("Stored key " + key + " on " + successCount + " nodes");
    }

    // Find value in DHT
    public byte[] findValue(NodeID key) {
        byte[] localValue = dataStore.get(key);
        if (localValue != null) return localValue;

        Set<Contact> queried = new HashSet<>();
        Set<Contact> toQuery = new HashSet<>(routingTable.findClosestContacts(key, ALPHA));
        byte[] result = null;

        while (!toQuery.isEmpty() && result == null) {
            List<Future<FindValueResult>> futures = new ArrayList<>();
            for (Contact contact : toQuery) {
                if (!queried.contains(contact)) {
                    futures.add(rpc.findValueAsync(contact, key));
                    queried.add(contact);
                }
            }
            toQuery.clear();

            for (Future<FindValueResult> future : futures) {
                try {
                    FindValueResult fvResult = future.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (fvResult.hasValue()) {
                        result = fvResult.getValue();
                        break;
                    } else {
                        for (Contact c : fvResult.getContacts()) {
                            if (!queried.contains(c)) toQuery.add(c);
                        }
                    }
                } catch (InterruptedException | ExecutionException | TimeoutException ignored) {}
            }
        }
        return result;
    }

    // Node lookup
    public List<Contact> nodeLookup(NodeID target) {
        Set<Contact> queried = new HashSet<>();
        Set<Contact> toQuery = new HashSet<>(routingTable.findClosestContacts(target, ALPHA));
        TreeSet<Contact> closest = new TreeSet<>((a,b)-> Integer.compare(a.getNodeId().getDistance(target), b.getNodeId().getDistance(target)));
        closest.addAll(toQuery);

        while (!toQuery.isEmpty()) {
            List<Future<List<Contact>>> futures = new ArrayList<>();
            for (Contact contact : toQuery) {
                if (!queried.contains(contact)) {
                    futures.add(rpc.findNodeAsync(contact, target));
                    queried.add(contact);
                }
            }

            Set<Contact> nextToQuery = new HashSet<>();
            for (Future<List<Contact>> future : futures) {
                try {
                    List<Contact> contacts = future.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (contacts != null) {
                        for (Contact c : contacts) {
                            if (!queried.contains(c)) nextToQuery.add(c);
                        }
                    }
                } catch (InterruptedException | ExecutionException | TimeoutException e) {
                    System.err.println("Error querying node: " + e.getMessage());
                }
            }
            toQuery = nextToQuery;
        }
        return new ArrayList<>(closest).subList(0, Math.min(K, closest.size()));
    }

    public NodeID getLocalNodeId() { return localNodeId; }
    public InetAddress getLocalAddress() { return localAddress; }
    public RoutingTable getRoutingTable() { return routingTable; }
    public DataStore getDataStore() { return dataStore; }
    public int getPort() { return port; }
    public KademliaRPC getRPC() { return rpc; }

    public void storePeer(String infoHashHex) {
        try {
            byte[] infoHashBytes = hexStringToByteArray(infoHashHex);
            NodeID key = new NodeID(infoHashBytes);
            String value = getLocalIp() + ":" + port;

            List<Contact> closest = routingTable.findClosestContacts(key, K);
            for (Contact contact : closest) {
                try { rpc.store(contact, key, value.getBytes()); }
                catch (Exception e) { System.err.println("Failed to store at " + contact.getIp()); }
            }
        } catch (Exception e) {
            System.err.println("Failed to store peer: " + e.getMessage());
        }
    }

    public List<Contact> findPeers(String infoHashHex) {
        try {
            byte[] infoHashBytes = hexStringToByteArray(infoHashHex);
            NodeID key = new NodeID(infoHashBytes);
            byte[] value = findValue(key);
            if (value != null) return List.of(new Contact(localNodeId, localAddress, peerPort, httpPort));
            return nodeLookup(key);
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private String getLocalIp() {
        try { return InetAddress.getLocalHost().getHostAddress(); }
        catch (UnknownHostException e) { return "127.0.0.1"; }
    }

    private static byte[] hexStringToByteArray(String s) {
        int len = s.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte)((Character.digit(s.charAt(i),16)<<4) + Character.digit(s.charAt(i+1),16));
        }
        return data;
    }
    public byte[] retrievePiece(String pieceKey) {
        // 1. Check local first
        try {
            byte[] localData = pieceManager.loadPieceData(pieceKey);
            if (localData != null) {
                System.out.println("✅ Found piece locally: " + pieceKey);
                return localData;
            }
        } catch (IOException e) {
            // Not found locally, continue
        }

        // 2. Try known piece locations first (if tracked)
        Set<Contact> knownLocations = pieceLocations.get(pieceKey);
        if (knownLocations != null && !knownLocations.isEmpty()) {
            System.out.println("[retrievePiece] Trying " + knownLocations.size() + " known locations for: " + pieceKey);
            for (Contact node : knownLocations) {
                if (!node.getNodeId().equals(localNodeId)) {
                    try {
                        byte[] data = rpc.sendGetPiece(node, pieceKey);
                        if (data != null) {
                            System.out.println("✅ Retrieved piece from known location: " + node.getIp());
                            return data;
                        }
                    } catch (Exception e) {
                        System.err.println("⚠️ Failed to get from " + node.getIp() + ": " + e.getMessage());
                    }
                }
            }
        }

        // 3. Query ALL known nodes (not just closest - for Docker network)
        List<Contact> allNodes = new ArrayList<>(routingTable.getAllContacts());
        System.out.println("[retrievePiece] Querying ALL " + allNodes.size() + " nodes for: " + pieceKey);

        for (Contact node : allNodes) {
            if (node.getNodeId().equals(localNodeId)) {
                continue; // Skip local
            }
            try {
                byte[] data = rpc.sendGetPiece(node, pieceKey);
                if (data != null) {
                    System.out.println("✅ Retrieved piece from " + node.getIp());
                    return data;
                }
            } catch (Exception e) {
                // Continue to next node
            }
        }

        System.err.println("❌ Piece not found: " + pieceKey);
        return null;
    }

    public TorrentFile getMetadataFromDHT(String infoHash) {
        try {
            System.out.println("[DHT] Looking up metadata for: " + infoHash);

            // Tạo key cho metadata (giống như khi store)
            NodeID metadataKey =  NodeID.fromHash(infoHash+":"+"metadata" );

            List<Contact> closestNodes = routingTable.findClosestContacts(metadataKey, K);

            if (closestNodes.isEmpty()) {
                System.out.println("⚠ No nodes in routing table");
                return null;
            }

            // Query các nodes song song
            List<Future<KademliaNode.FindValueResult>> futures = new ArrayList<>();
            for (Contact contact : closestNodes) {
                futures.add(rpc.findValueAsync(contact, metadataKey));
            }

            // Đợi kết quả
            for (Future<KademliaNode.FindValueResult> future : futures) {
                try {
                    FindValueResult result = future.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);

                    if (result.value!= null) {
                        // Deserialize metadata từ bytes
                        ByteArrayInputStream bis = new ByteArrayInputStream(result.value);
                        ObjectInputStream ois = new ObjectInputStream(bis);
                        TorrentFile metadata = (TorrentFile) ois.readObject();

                        System.out.println("✅ Found metadata from DHT: " + metadata.getFileName());
                        return metadata;
                    }

                    // Nếu có thêm contacts, thêm vào routing table
                    if (result.contacts != null) {
                        result.contacts.forEach(routingTable::addContact);
                    }

                } catch (TimeoutException e) {
                    // Skip timeout nodes
                } catch (InterruptedException | ExecutionException e) {
                    System.err.println("Error querying node: " + e.getMessage());
                }
            }

            System.out.println("⚠ Metadata not found in DHT");
            return null;

        } catch (IOException | ClassNotFoundException e) {
            System.err.println("❌ Error fetching metadata from DHT: " + e.getMessage());
            return null;
        }
    }

    public static class FindValueResult {
        private final byte[] value;
        private final List<Contact> contacts;
        public FindValueResult(byte[] value, List<Contact> contacts) { this.value = value; this.contacts = contacts; }
        public boolean hasValue() { return value != null; }
        public byte[] getValue() { return value; }
        public List<Contact> getContacts() { return contacts; }
    }
    // Thêm vào KademliaNode.java


    public PieceManager getPieceManager() {
        return pieceManager;
    }


    public MetadataStore getMetadataStore() {
        return metadataStore;
    }

    public void storeMetadataToDHT(TorrentFile torrent) {
        // 1. Lưu local
        metadataStore.storeMetadata(torrent);

        try {
            NodeID key = NodeID.fromHash(torrent.getInfoHashHex());
            List<Contact> closestNodes = routingTable.findClosestContacts(key, K);

            // Batching: gửi metadata trong các job async (kích thước batch = 5)
            int batchSize = 5;
            for (int i = 0; i < closestNodes.size(); i += batchSize) {
                List<Contact> batch = closestNodes.subList(i, Math.min(i + batchSize, closestNodes.size()));
                storeExecutor.submit(() -> {
                    for (Contact node : batch) {
                        if (node.getNodeId().equals(localNodeId)) continue;
                        try {
                            rpc.sendStoreMetadata(node, torrent);
                        } catch (Exception e) {
                            System.err.println("Failed to store metadata at " + node.getIp() + ": " + e.getMessage());
                        }
                    }
                });
            }
        } catch (Exception e) {
            System.err.println("Error storing metadata to DHT: " + e.getMessage());
        }
    }

}
