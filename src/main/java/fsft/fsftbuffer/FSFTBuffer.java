package fsft.fsftbuffer;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A finite-space finite-time buffer (cache) that stores objects implementing
 * the Bufferable interface. Objects are evicted either when they become stale
 * (timeout expires) or when capacity is exceeded (LRU eviction).
 *
 * <p>Thread Safety: This class is thread-safe. All public methods are synchronized
 * to ensure atomic operations when accessed from multiple threads.</p>
 *
 * @param <B> the type of Bufferable objects stored in this buffer
 */
public class FSFTBuffer<B extends Bufferable> {

    /** Default buffer capacity */
    public static final int DEFAULT_CAPACITY = 32;

    /** Default timeout duration */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(180);

    private final int capacity;
    private final long timeoutDurationMillis;
    private final LinkedHashMap<String, Entry<B>> cache;

    /**
     * Exception thrown when an item is not found in the buffer.
     */
    public static class BufferNotFoundException extends Exception {
        public BufferNotFoundException(String id) {
            super("Item not found in buffer: " + id);
        }
    }

    /**
     * Internal class to store cache entry metadata.
     * Fields are package-private for test access via reflection.
     */
    private static class Entry<B> {
        final B item;
        long timeoutMillis;   // absolute time when item becomes stale
        long lastUsedMillis;  // time of last access (for LRU)

        Entry(B item, long timeoutMillis, long lastUsedMillis) {
            this.item = item;
            this.timeoutMillis = timeoutMillis;
            this.lastUsedMillis = lastUsedMillis;
        }

        boolean isStale(long now) {
            return now >= timeoutMillis;
        }
    }

    /**
     * Create a buffer with default capacity and timeout values.
     */
    public FSFTBuffer() {
        this(DEFAULT_CAPACITY, DEFAULT_TIMEOUT);
    }

    /**
     * Create a buffer with a fixed capacity and a timeout value.
     *
     * @param capacity the number of objects the buffer can hold; requires capacity > 0
     * @param timeout  the duration an object should be in the buffer before it times out
     * @throws IllegalArgumentException if capacity is not positive
     * @throws NullPointerException if timeout is null
     */
    public FSFTBuffer(int capacity, Duration timeout) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Capacity must be positive");
        }
        Objects.requireNonNull(timeout, "Timeout cannot be null");
        
        this.capacity = capacity;
        this.timeoutDurationMillis = timeout.toMillis();
        // Use access-order LinkedHashMap for LRU behavior
        this.cache = new LinkedHashMap<>(16, 0.75f, true);
    }

    /**
     * Add a value to the buffer.
     * If the buffer is full then remove the least recently accessed
     * object to make room for the new object.
     *
     * @param b the item to add to the buffer
     * @return true if the item was successfully added
     * @throws NullPointerException if b is null
     */
    public synchronized boolean put(B b) {
        Objects.requireNonNull(b, "Item cannot be null");

        long now = System.currentTimeMillis();
        String id = b.id();

        // Remove stale entries first
        removeStaleEntries(now);

        // If item already exists, remove it first (to update position in LinkedHashMap)
        if (cache.containsKey(id)) {
            cache.remove(id);
            cache.put(id, new Entry<>(b, now + timeoutDurationMillis, now));
            return true;
        }

        // If at capacity, evict LRU item
        if (cache.size() >= capacity) {
            evictLRU(now);
        }

        cache.put(id, new Entry<>(b, now + timeoutDurationMillis, now));
        return true;
    }

    /**
     * Retrieve an object from the buffer with the given id.
     * When an object is retrieved, its last used time is updated.
     *
     * @param id the identifier of the object to be retrieved
     * @return the object that matches the identifier, or null if not found or stale
     */
    public synchronized B get(String id) {
        if (id == null) {
            return null;
        }
        
        Entry<B> entry = cache.get(id);
        if (entry == null) {
            return null;
        }

        long now = System.currentTimeMillis();
        if (entry.isStale(now)) {
            cache.remove(id);
            return null;
        }

        entry.lastUsedMillis = now;
        return entry.item;
    }

    /**
     * Update the last refresh time for the object with the provided id.
     * This method is used to mark an object as "not stale" so that its
     * timeout is delayed.
     *
     * @param id the identifier of the object to "touch"
     * @return true if an object with the given id was touched successfully,
     *         false if no such object exists or it has already become stale
     */
    public synchronized boolean touch(String id) {
        if (id == null) {
            return false;
        }
        
        Entry<B> entry = cache.get(id);
        if (entry == null) {
            return false;
        }

        long now = System.currentTimeMillis();
        if (entry.isStale(now)) {
            cache.remove(id);
            return false;
        }

        // Refresh timeout
        entry.timeoutMillis = now + timeoutDurationMillis;
        return true;
    }

    /**
     * Remove all stale entries from the cache.
     */
    private void removeStaleEntries(long now) {
        cache.entrySet().removeIf(e -> e.getValue().isStale(now));
    }

    /**
     * Evict the least recently used item from the cache.
     * LinkedHashMap in access-order mode keeps LRU at the front.
     */
    private void evictLRU(long now) {
        String lruKey = null;
        for (Map.Entry<String, Entry<B>> e : cache.entrySet()) {
            if (!e.getValue().isStale(now)) {
                lruKey = e.getKey();
                break;
            }
        }
        if (lruKey != null) {
            cache.remove(lruKey);
        }
    }
}
