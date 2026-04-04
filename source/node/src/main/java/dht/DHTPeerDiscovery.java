package dht;

import bittorrent.Bencode;
import core.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * DHT peer discovery for BitTorrent (BEP-52).
 * Provides get_peers and announce_peer functionality.
 */
public class DHTPeerDiscovery {

    private final KademliaNode node;
    private final DHTPeerStore peerStore;

    public DHTPeerDiscovery(KademliaNode node) {
        this.node = node;
        this.peerStore = new DHTPeerStore();
    }

    /**
     * Find peers that have a specific torrent.
     */
    public List<Contact> getPeers(byte[] infoHash) {
        NodeID targetId = new NodeID(infoHash);

        // First, check local peer store
        List<Contact> localPeers = peerStore.getPeers(infoHash);
        if (!localPeers.isEmpty()) {
            return localPeers;
        }

        // Query the DHT network
        List<Contact> closest = node.nodeLookup(targetId);
        List<Contact> allPeers = new ArrayList<>();

        for (Contact contact : closest) {
            try {
                List<Contact> peers = queryGetPeers(contact, infoHash);
                allPeers.addAll(peers);

                // Store found peers
                for (Contact peer : peers) {
                    peerStore.addPeer(infoHash, peer);
                }
            } catch (Exception e) {
                // Ignore failed queries
            }
        }

        return allPeers;
    }

    /**
     * Announce that we are downloading/seeding a torrent.
     */
    public void announcePeer(byte[] infoHash, int peerPort) {
        NodeID targetId = new NodeID(infoHash);

        // Store locally
        String peerId = node.getLocalNodeId().toString();
        Contact selfContact = new Contact(
                node.getLocalNodeId(),
                null, // Will be resolved from contact
                peerPort,
                node.getHttp_port()
        );
        peerStore.addPeer(infoHash, selfContact);

        // Announce to closest nodes
        List<Contact> closest = node.nodeLookup(targetId);
        for (Contact contact : closest) {
            try {
                sendAnnouncePeer(contact, infoHash, peerId, peerPort);
            } catch (Exception e) {
                // Ignore failed announcements
            }
        }
    }

    private List<Contact> queryGetPeers(Contact contact, byte[] infoHash) throws Exception {
        // Build bencode message
        byte[] message = buildGetPeersMessage(node.getLocalNodeId(), infoHash);

        // Send via UDP
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(5000);
            DatagramPacket packet = new DatagramPacket(
                    message, message.length,
                    contact.getAddress().getAddress(),
                    contact.getAddress().getPort()
            );
            socket.send(packet);

            // Receive response
            byte[] buffer = new byte[65536];
            DatagramPacket response = new DatagramPacket(buffer, buffer.length);
            socket.receive(response);

            // Parse response
            byte[] data = Arrays.copyOf(response.getData(), response.getLength());
            return parseGetPeersResponse(data, contact);
        }
    }

    private void sendAnnouncePeer(Contact contact, byte[] infoHash, String peerId, int port) throws Exception {
        // Build bencode message
        byte[] message = buildAnnouncePeerMessage(node.getLocalNodeId(), infoHash, peerId, port);

        // Send via UDP
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(5000);
            DatagramPacket packet = new DatagramPacket(
                    message, message.length,
                    contact.getAddress().getAddress(),
                    contact.getAddress().getPort()
            );
            socket.send(packet);
        }
    }

    private byte[] buildGetPeersMessage(NodeID senderId, byte[] infoHash) {
        Map<String, Object> dict = new LinkedHashMap<>();
        dict.put("y", "q");
        dict.put("t", generateTransactionId());
        dict.put("q", "get_peers");

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("id", senderId.getBytes());
        args.put("info_hash", infoHash);
        dict.put("a", args);

        return Bencode.encode(dict);
    }

    private byte[] buildAnnouncePeerMessage(NodeID senderId, byte[] infoHash, String peerId, int port) {
        Map<String, Object> dict = new LinkedHashMap<>();
        dict.put("y", "q");
        dict.put("t", generateTransactionId());
        dict.put("q", "announce_peer");

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("id", senderId.getBytes());
        args.put("info_hash", infoHash);
        args.put("port", port);
        args.put("peer_id", peerId.getBytes(StandardCharsets.UTF_8));
        args.put("compact", 1); // Use compact format
        dict.put("a", args);

        return Bencode.encode(dict);
    }

    @SuppressWarnings("unchecked")
    private List<Contact> parseGetPeersResponse(byte[] data, @SuppressWarnings("unused") Contact sender) {
        List<Contact> peers = new ArrayList<>();

        try {
            Object decoded = Bencode.decode(data);
            if (!(decoded instanceof Map)) return peers;

            Map<String, Object> dict = (Map<String, Object>) decoded;
            Map<String, Object> r = (Map<String, Object>) dict.get("r");
            if (r == null) return peers;

            // Check for peers (values)
            if (r.containsKey("values")) {
                Object values = r.get("values");
                if (values instanceof List<?> list) {
                    for (Object item : list) {
                        if (item instanceof byte[] peerBytes) {
                            Contact peer = parseCompactPeer(peerBytes);
                            if (peer != null) {
                                peers.add(peer);
                            }
                        }
                    }
                }
            }

            // Check for nodes (if no peers found)
            if (r.containsKey("nodes")) {
                byte[] nodes = (byte[]) r.get("nodes");
                List<Contact> nodeContacts = parseCompactNodes(nodes);
                peers.addAll(nodeContacts);
            }
        } catch (IOException | ClassCastException e) {
            System.err.println("[DHTPeerDiscovery] Failed to parse response: " + e.getMessage());
        }

        return peers;
    }

    private Contact parseCompactPeer(byte[] data) {
        if (data == null || data.length < 6) return null;

        try {
            // Compact peer format: 4 bytes IP + 2 bytes port + 20 bytes peer ID (optional)
            byte[] ip = Arrays.copyOfRange(data, 0, 4);
            int port = ((data[4] & 0xFF) << 8) | (data[5] & 0xFF);

            String ipStr = (ip[0] & 0xFF) + "." + (ip[1] & 0xFF) + "." +
                    (ip[2] & 0xFF) + "." + (ip[3] & 0xFF);

            InetAddress address = InetAddress.getByName(ipStr);
            NodeID nodeId = data.length >= 26 ?
                    new NodeID(Arrays.copyOfRange(data, 6, 26)) :
                    NodeID.random();

            return new Contact(nodeId, address, port, port);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private List<Contact> parseCompactNodes(byte[] nodes) {
        List<Contact> contacts = new ArrayList<>();

        if (nodes == null || nodes.length < 26) return contacts;

        // Each node is 26 bytes: 20 bytes NodeID + 4 bytes IP + 2 bytes port
        for (int i = 0; i + 26 <= nodes.length; i += 26) {
            try {
                byte[] nodeId = Arrays.copyOfRange(nodes, i, i + 20);
                byte[] ip = Arrays.copyOfRange(nodes, i + 20, i + 24);
                byte[] port = Arrays.copyOfRange(nodes, i + 24, i + 26);

                String ipStr = (ip[0] & 0xFF) + "." + (ip[1] & 0xFF) + "." +
                        (ip[2] & 0xFF) + "." + (ip[3] & 0xFF);

                int portNum = ((port[0] & 0xFF) << 8) | (port[1] & 0xFF);

                InetAddress address = InetAddress.getByName(ipStr);
                NodeID nodeIdObj = new NodeID(nodeId);

                contacts.add(new Contact(nodeIdObj, address, portNum, portNum));
            } catch (UnknownHostException e) {
                // Skip invalid entries
            }
        }

        return contacts;
    }

    private String generateTransactionId() {
        byte[] bytes = new byte[2];
        new Random().nextBytes(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public int getStoredPeerCount(byte[] infoHash) {
        return peerStore.getPeerCount(infoHash);
    }

    /**
     * Internal peer storage for discovered peers.
     */
    private static class DHTPeerStore {
        private final Map<String, Set<Contact>> peerMap = new HashMap<>();

        public synchronized void addPeer(byte[] infoHash, Contact peer) {
            String key = bytesToHex(infoHash);
            peerMap.computeIfAbsent(key, k -> new HashSet<>()).add(peer);
        }

        public synchronized List<Contact> getPeers(byte[] infoHash) {
            String key = bytesToHex(infoHash);
            return new ArrayList<>(peerMap.getOrDefault(key, Collections.emptySet()));
        }

        public synchronized int getPeerCount(byte[] infoHash) {
            String key = bytesToHex(infoHash);
            return peerMap.getOrDefault(key, Collections.emptySet()).size();
        }

        private static String bytesToHex(byte[] bytes) {
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        }
    }
}
