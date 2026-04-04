package dht;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import core.Contact;
import core.NodeID;

public class RoutingTable implements Serializable {
    private static final long serialVersionUID = 1L;
    public static final int ID_LENGTH_BITS = 160; // 160 bits
    private final NodeID localNodeId;
    private final List<KBucket> buckets;
    private final Map<NodeID, Contact> allContacts;

    public RoutingTable(NodeID localNodeId) {
        this.localNodeId = localNodeId;
        this.buckets = new ArrayList<>();
        this.allContacts = new ConcurrentHashMap<>();
        buckets.add(new KBucket(0));
    }

    public synchronized boolean addContact(Contact contact) {
        if (contact.getNodeId().equals(localNodeId)) {
            return false;
        }

        int bucketIndex = getBucketIndex(contact.getNodeId());
        KBucket bucket = buckets.get(bucketIndex);

        boolean added = bucket.addContact(contact);

        Contact existing = allContacts.get(contact.getNodeId());
        if (existing != null) {
            if (contact.getHttpPort() != -1) existing.setHttpPort(contact.getHttpPort());
            existing.setLastSeen(System.currentTimeMillis());
        } else if (added) {
            allContacts.put(contact.getNodeId(), contact);
        } else if (bucketIndex == buckets.size() - 1) {
            splitBucket(bucketIndex);
            return addContact(contact);
        }

        return added;
    }

    private synchronized void splitBucket(int index) {
        if (index != buckets.size() - 1) {
            return;
        }

        KBucket oldBucket = buckets.get(index);
        int newDepth = oldBucket.getDepth() + 1;

        if (newDepth > ID_LENGTH_BITS) {
            return;
        }

        KBucket bucket0 = new KBucket(newDepth);
        KBucket bucket1 = new KBucket(newDepth);

        for (Contact contact : oldBucket.getAllContacts()) {
            if (contact.getNodeId().getBit(newDepth - 1) == 0) {
                bucket0.addContact(contact);
            } else {
                bucket1.addContact(contact);
            }
        }

        buckets.set(index, bucket0);
        buckets.add(bucket1);
    }

    private int getBucketIndex(NodeID nodeId) {
        int distance = localNodeId.getDistance(nodeId);
        int bucketIndex = Math.max(0, distance - 1);
        return Math.min(bucketIndex, buckets.size() - 1);
    }

    public List<Contact> findClosestContacts(NodeID target, int count) {
        List<Contact> all = new ArrayList<>(allContacts.values());
        all.sort((a, b) -> {
            int distA = a.getNodeId().getDistance(target);
            int distB = b.getNodeId().getDistance(target);
            return Integer.compare(distA, distB);
        });
        return new ArrayList<>(all.subList(0, Math.min(count, all.size())));
    }

    public Contact getContact(NodeID nodeId) {
        return allContacts.get(nodeId);
    }

    public synchronized boolean removeContact(NodeID nodeId) {
        Contact contact = allContacts.remove(nodeId);
        if (contact != null) {
            int bucketIndex = getBucketIndex(nodeId);
            buckets.get(bucketIndex).removeContact(contact);
            return true;
        }
        return false;
    }

    public List<Contact> getAllContacts() {
        return new ArrayList<>(allContacts.values());
    }

    public int getTotalContacts() {
        return allContacts.size();
    }

    public int getBucketCount() {
        return buckets.size();
    }

    public NodeID getLocalNodeId() {
        return localNodeId;
    }

    public List<KBucket> getStaleBuckets() {
        List<KBucket> stale = new ArrayList<>();
        long oneHourAgo = System.currentTimeMillis() - (60 * 60 * 1000);
        for (KBucket bucket : buckets) {
            long lastSeen = bucket.getLastSeen();
            if (lastSeen > 0 && lastSeen < oneHourAgo) {
                stale.add(bucket);
            }
        }
        return stale;
    }

    public void save(File file) throws IOException {
        try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(file))) {
            oos.writeObject(localNodeId);
            oos.writeObject(new ArrayList<>(allContacts.values()));
        }
    }

    @SuppressWarnings("unchecked")
    public void load(File file) throws IOException, ClassNotFoundException {
        try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(file))) {
            NodeID loadedNodeId = (NodeID) ois.readObject();
            if (!loadedNodeId.equals(localNodeId)) {
                System.err.println("Warning: Loaded routing table is for different node, ignoring");
                return;
            }
            List<Contact> contacts = (List<Contact>) ois.readObject();
            for (Contact contact : contacts) {
                addContact(contact);
            }
        }
    }

    @Override
    public String toString() {
        return String.format("RoutingTable{localId=%s, buckets=%d, contacts=%d}",
                localNodeId.toString().substring(0, 8), buckets.size(), allContacts.size());
    }
}