package dht;
import core.*;

import java.io.Serializable;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedDeque;

public class KBucket implements Serializable {
    private static final long serialVersionUID = 1L;
    public static final int K = 20;
    private final int depth;
    private final Deque<Contact> contacts;
    private final Deque<Contact> replacementCache;
    private volatile long lastSeen;

    public KBucket(int depth) {
        this.depth = depth;
        this.contacts = new ConcurrentLinkedDeque<>();
        this.replacementCache = new ConcurrentLinkedDeque<>();
        this.lastSeen = System.currentTimeMillis();
    }

    public synchronized boolean addContact(Contact contact) {
        if (contacts.remove(contact)) {
            contacts.addFirst(contact);
            lastSeen = System.currentTimeMillis();
            return true;
        }

        if (contacts.size() < K) {
            contacts.addFirst(contact);
            lastSeen = System.currentTimeMillis();
            return true;
        }

        replacementCache.addFirst(contact);
        if (replacementCache.size() > K) {
            replacementCache.removeLast();
        }
        return false;
    }

    public synchronized boolean removeContact(Contact contact) {
        boolean removed = contacts.remove(contact);
        if (removed && !replacementCache.isEmpty()) {
            contacts.addLast(replacementCache.removeFirst());
            lastSeen = System.currentTimeMillis();
        }
        return removed;
    }

    public synchronized List<Contact> getClosestContacts(NodeID target, int count) {
        List<Contact> all = new ArrayList<>(contacts);
        all.sort((a, b) -> {
            int distA = a.getNodeId().getDistance(target);
            int distB = b.getNodeId().getDistance(target);
            return Integer.compare(distA, distB);
        });
        return all.subList(0, Math.min(count, all.size()));
    }

    public synchronized List<Contact> getAllContacts() {
        return new ArrayList<>(contacts);
    }

    public synchronized boolean isFull() {
        return contacts.size() >= K;
    }

    public synchronized Contact getLeastRecentlySeenContact() {
        return contacts.isEmpty() ? null : contacts.getLast();
    }

    public int getDepth() {
        return depth;
    }

    public synchronized int size() {
        return contacts.size();
    }

    public long getLastSeen() {
        return lastSeen;
    }

    public NodeID getRandomNodeInBucket() {
        List<Contact> all = new ArrayList<>(contacts);
        if (all.isEmpty()) return null;
        return all.get(new Random().nextInt(all.size())).getNodeId();
    }

    @Override
    public String toString() {
        return String.format("KBucket{depth=%d, size=%d/%d}", depth, contacts.size(), K);
    }
}