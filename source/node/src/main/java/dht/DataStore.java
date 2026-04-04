package dht;

import core.*;

import java.io.*;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class DataStore implements Serializable {
    private static final long serialVersionUID = 1L;
    private final Map<NodeID, byte[]> store;
    private final Map<NodeID, Long> timestamps;
    private static final long EXPIRATION_TIME = 24 * 60 * 60 * 1000; // 24 hours

    public DataStore() {
        this.store = new ConcurrentHashMap<>();
        this.timestamps = new ConcurrentHashMap<>();
    }

    // Store value
    public void put(NodeID key, byte[] value) {
        store.put(key, value);
        timestamps.put(key, System.currentTimeMillis());
    }

    // Get value
    public byte[] get(NodeID key) {
        Long timestamp = timestamps.get(key);
        if (timestamp != null && !isExpired(timestamp)) {
            return store.get(key);
        }
        if (timestamp != null && isExpired(timestamp)) {
            remove(key);
        }
        return null;
    }

    // Remove value
    public void remove(NodeID key) {
        store.remove(key);
        timestamps.remove(key);
    }

    // Check if key exists
    public boolean contains(NodeID key) {
        return get(key) != null;
    }

    // Check expiration
    private boolean isExpired(long timestamp) {
        return (System.currentTimeMillis() - timestamp) > EXPIRATION_TIME;
    }

    // Cleanup expired entries
    public void cleanup() {
        long now = System.currentTimeMillis();
        timestamps.entrySet().removeIf(entry -> {
            if (now - entry.getValue() > EXPIRATION_TIME) {
                store.remove(entry.getKey());
                return true;
            }
            return false;
        });
    }

    public int size() {
        return store.size();
    }

    // Persistence methods
    public void save(File file) throws IOException {
        try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(file))) {
            oos.writeObject(new DataStoreSnapshot(store, timestamps));
        }
    }

    @SuppressWarnings("unchecked")
    public void load(File file) throws IOException, ClassNotFoundException {
        try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(file))) {
            DataStoreSnapshot snapshot = (DataStoreSnapshot) ois.readObject();
            store.clear();
            timestamps.clear();
            store.putAll(snapshot.store);
            timestamps.putAll(snapshot.timestamps);
        }
    }

    private static class DataStoreSnapshot implements Serializable {
        private static final long serialVersionUID = 1L;
        private final Map<NodeID, byte[]> store;
        private final Map<NodeID, Long> timestamps;

        DataStoreSnapshot(Map<NodeID, byte[]> store, Map<NodeID, Long> timestamps) {
            this.store = store;
            this.timestamps = timestamps;
        }
    }
}