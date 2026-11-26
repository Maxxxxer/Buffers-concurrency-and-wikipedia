package fsft;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import cryptography.AESCipher;
import fsft.fsftbuffer.Bufferable;
import fsft.fsftbuffer.FSFTBuffer;
import fsft.wikipedia.*;

import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;

import org.junit.jupiter.api.*;

/**
 * Comprehensive tests for 90%+ branch coverage.
 */
public class ComprehensiveTests {

    // ==================== Test Helpers ====================

    private static class TestItem implements Bufferable {
        private final String id;
        private final String data;

        TestItem(String id, String data) {
            this.id = id;
            this.data = data;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String toString() {
            return data;
        }
    }

    /**
     * A fake WikiClient for testing without network.
     */
    public static class FakeWikiClient implements WikiClient {
        public final Map<String, String> pages = new ConcurrentHashMap<>();
        public final Map<String, List<String>> categories = new ConcurrentHashMap<>();
        public final Map<String, List<String>> categoryMembers = new ConcurrentHashMap<>();
        public final Map<String, String> authors = new ConcurrentHashMap<>();
        public boolean throwOnSearch = false;
        public boolean throwOnGetPage = false;
        public boolean returnNullOnSearch = false;
        public boolean returnNullOnGetPage = false;

        @Override
        public List<String> search(String term, int limit) {
            if (throwOnSearch) throw new RuntimeException("Search error");
            if (returnNullOnSearch) return null;
            return List.of("result1", "result2");
        }

        @Override
        public String getPageText(String title) {
            if (throwOnGetPage) throw new RuntimeException("GetPage error");
            if (returnNullOnGetPage) return null;
            return pages.getOrDefault(title, "default content");
        }

        @Override
        public List<String> getCategoryMembers(String category) {
            return categoryMembers.getOrDefault(category, List.of());
        }

        @Override
        public List<String> getCategories(String title) {
            return categories.getOrDefault(title, List.of());
        }

        @Override
        public String getMostRecentEditor(String title) {
            return authors.getOrDefault(title, "");
        }
    }

    /**
     * Clock that can be controlled for testing.
     */
    private static class TestClock extends Clock {
        private long currentMillis;

        TestClock(long initialMillis) {
            this.currentMillis = initialMillis;
        }

        void advance(long millis) {
            this.currentMillis += millis;
        }

        void setMillis(long millis) {
            this.currentMillis = millis;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(currentMillis);
        }

        @Override
        public long millis() {
            return currentMillis;
        }
    }

    // ==================== FSFTBuffer Tests ====================

    @Nested
    @DisplayName("FSFTBuffer Tests")
    class FSFTBufferTests {

        @Test
        @DisplayName("Default constructor creates buffer with default settings")
        void defaultConstructor() {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>();
            assertTrue(buffer.put(new TestItem("a", "data")));
            assertNotNull(buffer.get("a"));
        }

        @Test
        @DisplayName("Constructor rejects zero capacity")
        void rejectZeroCapacity() {
            assertThrows(IllegalArgumentException.class,
                    () -> new FSFTBuffer<TestItem>(0, Duration.ofSeconds(1)));
        }

        @Test
        @DisplayName("Constructor rejects negative capacity")
        void rejectNegativeCapacity() {
            assertThrows(IllegalArgumentException.class,
                    () -> new FSFTBuffer<TestItem>(-1, Duration.ofSeconds(1)));
        }

        @Test
        @DisplayName("Constructor rejects null timeout")
        void rejectNullTimeout() {
            assertThrows(NullPointerException.class,
                    () -> new FSFTBuffer<TestItem>(10, null));
        }

        @Test
        @DisplayName("Put rejects null item")
        void putRejectsNull() {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(10, Duration.ofSeconds(10));
            assertThrows(NullPointerException.class, () -> buffer.put(null));
        }

        @Test
        @DisplayName("Put and get work correctly")
        void putAndGet() {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(10, Duration.ofSeconds(10));
            TestItem item = new TestItem("id1", "data1");
            assertTrue(buffer.put(item));
            assertEquals("data1", buffer.get("id1").toString());
        }

        @Test
        @DisplayName("Get returns null for null id")
        void getReturnsNullForNullId() {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(10, Duration.ofSeconds(10));
            assertNull(buffer.get(null));
        }

        @Test
        @DisplayName("Get returns null for missing id")
        void getReturnsNullForMissingId() {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(10, Duration.ofSeconds(10));
            assertNull(buffer.get("nonexistent"));
        }

        @Test
        @DisplayName("Stale items are removed on get")
        void staleItemsRemovedOnGet() throws InterruptedException {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(10, Duration.ofMillis(50));
            buffer.put(new TestItem("id1", "data1"));
            Thread.sleep(100);
            assertNull(buffer.get("id1"));
        }

        @Test
        @DisplayName("Touch returns false for null id")
        void touchReturnsFalseForNullId() {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(10, Duration.ofSeconds(10));
            assertFalse(buffer.touch(null));
        }

        @Test
        @DisplayName("Touch returns false for missing id")
        void touchReturnsFalseForMissingId() {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(10, Duration.ofSeconds(10));
            assertFalse(buffer.touch("nonexistent"));
        }

        @Test
        @DisplayName("Touch extends timeout")
        void touchExtendsTimeout() throws InterruptedException {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(10, Duration.ofMillis(80));
            buffer.put(new TestItem("id1", "data1"));
            Thread.sleep(50);
            assertTrue(buffer.touch("id1"));
            Thread.sleep(50);
            assertNotNull(buffer.get("id1"));
        }

        @Test
        @DisplayName("Touch returns false for stale item")
        void touchReturnsFalseForStaleItem() throws InterruptedException {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(10, Duration.ofMillis(50));
            buffer.put(new TestItem("id1", "data1"));
            Thread.sleep(100);
            assertFalse(buffer.touch("id1"));
        }

        @Test
        @DisplayName("Put replaces existing item")
        void putReplacesExisting() {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(10, Duration.ofSeconds(10));
            buffer.put(new TestItem("id1", "original"));
            buffer.put(new TestItem("id1", "updated"));
            assertEquals("updated", buffer.get("id1").toString());
        }

        @Test
        @DisplayName("LRU eviction when at capacity")
        void lruEviction() {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(2, Duration.ofSeconds(10));
            buffer.put(new TestItem("a", "1"));
            buffer.put(new TestItem("b", "2"));
            // Access 'a' to make it recently used
            buffer.get("a");
            // Add 'c' - should evict 'b'
            buffer.put(new TestItem("c", "3"));
            assertNull(buffer.get("b"));
            assertNotNull(buffer.get("a"));
            assertNotNull(buffer.get("c"));
        }

        @Test
        @DisplayName("Stale items are pruned before insert")
        void staleItemsPrunedBeforeInsert() throws InterruptedException {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(2, Duration.ofMillis(50));
            buffer.put(new TestItem("a", "1"));
            buffer.put(new TestItem("b", "2"));
            Thread.sleep(100);
            // Both are stale, so adding 'c' should work without eviction issues
            buffer.put(new TestItem("c", "3"));
            assertNull(buffer.get("a"));
            assertNull(buffer.get("b"));
            assertNotNull(buffer.get("c"));
        }

        @Test
        @DisplayName("BufferNotFoundException contains id in message")
        void bufferNotFoundExceptionMessage() {
            FSFTBuffer.BufferNotFoundException ex = new FSFTBuffer.BufferNotFoundException("testId");
            assertTrue(ex.getMessage().contains("testId"));
        }

        @Test
        @DisplayName("Concurrent puts respect capacity")
        void concurrentPuts() throws InterruptedException {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(5, Duration.ofSeconds(10));
            ExecutorService pool = Executors.newFixedThreadPool(10);
            CountDownLatch latch = new CountDownLatch(1);

            for (int i = 0; i < 20; i++) {
                int idx = i;
                pool.submit(() -> {
                    try {
                        latch.await();
                        buffer.put(new TestItem("id" + idx, "data" + idx));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            latch.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));

            // Count items in buffer
            int count = 0;
            for (int i = 0; i < 20; i++) {
                if (buffer.get("id" + i) != null) count++;
            }
            assertEquals(5, count);
        }

        @Test
        @DisplayName("Using reflection to set timeout for stale test")
        void reflectionSetTimeout() throws Exception {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(1, Duration.ofSeconds(10));
            buffer.put(new TestItem("a", "data"));

            // Use reflection to set timeout to past
            var cacheField = FSFTBuffer.class.getDeclaredField("cache");
            cacheField.setAccessible(true);
            @SuppressWarnings("unchecked")
            var cache = (java.util.LinkedHashMap<String, ?>) cacheField.get(buffer);
            Object entry = cache.get("a");
            var timeoutField = entry.getClass().getDeclaredField("timeoutMillis");
            timeoutField.setAccessible(true);
            timeoutField.setLong(entry, System.currentTimeMillis() - 1000);

            // Now get should return null (stale)
            assertNull(buffer.get("a"));
        }
    }

    // ==================== DefaultWikiClient Tests ====================

    @Nested
    @DisplayName("DefaultWikiClient Tests")
    class DefaultWikiClientTests {

        private static class StubWiki implements WikiClient {
            @Override
            public List<String> search(String term, int limit) {
                return List.of("s1", "s2");
            }

            @Override
            public String getPageText(String title) {
                return "page:" + title;
            }

            @Override
            public List<String> getCategoryMembers(String category) {
                return List.of("m1", "m2");
            }

            @Override
            public List<String> getCategories(String title) {
                return List.of("c1", "c2");
            }

            @Override
            public String getMostRecentEditor(String title) {
                return "editor";
            }
        }

        private static class ThrowingWiki implements WikiClient {
            @Override
            public List<String> search(String term, int limit) {
                throw new RuntimeException("error");
            }

            @Override
            public String getPageText(String title) {
                throw new RuntimeException("error");
            }

            @Override
            public List<String> getCategoryMembers(String category) {
                throw new RuntimeException("error");
            }

            @Override
            public List<String> getCategories(String title) {
                throw new RuntimeException("error");
            }

            @Override
            public String getMostRecentEditor(String title) {
                throw new RuntimeException("error");
            }
        }

        private static class NullWiki implements WikiClient {
            @Override
            public List<String> search(String term, int limit) {
                return null;
            }

            @Override
            public String getPageText(String title) {
                return null;
            }

            @Override
            public List<String> getCategoryMembers(String category) {
                return null;
            }

            @Override
            public List<String> getCategories(String title) {
                return null;
            }

            @Override
            public String getMostRecentEditor(String title) {
                return null;
            }
        }

        @Test
        @DisplayName("Delegates to wrapped WikiClient")
        void delegatesToWiki() {
            WikiClient client = new DefaultWikiClient(new StubWiki());
            assertEquals(List.of("s1", "s2"), client.search("term", 2));
            assertEquals("page:title", client.getPageText("title"));
            assertEquals(List.of("m1", "m2"), client.getCategoryMembers("cat"));
            assertEquals(List.of("c1", "c2"), client.getCategories("title"));
            assertEquals("editor", client.getMostRecentEditor("title"));
        }

        @Test
        @DisplayName("Handles exceptions gracefully")
        void handlesExceptions() {
            WikiClient client = new DefaultWikiClient(new ThrowingWiki());
            assertTrue(client.search("term", 1).isEmpty());
            assertEquals("", client.getPageText("title"));
            assertTrue(client.getCategoryMembers("cat").isEmpty());
            assertTrue(client.getCategories("title").isEmpty());
            assertEquals("", client.getMostRecentEditor("title"));
        }

        @Test
        @DisplayName("Handles null responses")
        void handlesNullResponses() {
            WikiClient client = new DefaultWikiClient(new NullWiki());
            assertTrue(client.search("term", 1).isEmpty());
            assertEquals("", client.getPageText("title"));
            assertTrue(client.getCategoryMembers("cat").isEmpty());
            assertTrue(client.getCategories("title").isEmpty());
            assertEquals("", client.getMostRecentEditor("title"));
        }

        @Test
        @DisplayName("Null delegate throws NullPointerException")
        void nullDelegateThrows() {
            assertThrows(NullPointerException.class,
                    () -> new DefaultWikiClient((WikiClient) null));
        }
    }

    // ==================== WikiMediator Tests ====================

    @Nested
    @DisplayName("WikiMediator Tests")
    class WikiMediatorTests {

        private FakeWikiClient wiki;
        private TestClock clock;
        private WikiMediator mediator;
        private Path tempDir;

        @BeforeEach
        void setup() throws IOException {
            wiki = new FakeWikiClient();
            clock = new TestClock(1000000L);
            tempDir = Files.createTempDirectory("wikimediator-test");
            mediator = new WikiMediator(wiki,
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    clock);
        }

        @AfterEach
        void cleanup() throws IOException {
            if (tempDir != null) {
                Files.walk(tempDir)
                        .sorted(Comparator.reverseOrder())
                        .forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (IOException ignored) {
                            }
                        });
            }
        }

        @Test
        @DisplayName("Search returns results")
        void searchReturnsResults() {
            List<String> results = mediator.search("test", 5);
            assertFalse(results.isEmpty());
        }

        @Test
        @DisplayName("Search handles exception")
        void searchHandlesException() {
            wiki.throwOnSearch = true;
            List<String> results = mediator.search("test", 5);
            assertTrue(results.isEmpty());
        }

        @Test
        @DisplayName("Search handles null return")
        void searchHandlesNull() {
            wiki.returnNullOnSearch = true;
            List<String> results = mediator.search("test", 5);
            assertTrue(results.isEmpty());
        }

        @Test
        @DisplayName("GetPage returns content")
        void getPageReturnsContent() {
            wiki.pages.put("Test", "Test content");
            String content = mediator.getPage("Test");
            assertEquals("Test content", content);
        }

        @Test
        @DisplayName("GetPage caches results")
        void getPageCachesResults() {
            wiki.pages.put("Test", "original");
            mediator.getPage("Test");
            wiki.pages.put("Test", "changed");
            // Should return cached value
            assertEquals("original", mediator.getPage("Test"));
        }

        @Test
        @DisplayName("GetPage handles exception")
        void getPageHandlesException() {
            wiki.throwOnGetPage = true;
            String content = mediator.getPage("Test");
            assertEquals("", content);
        }

        @Test
        @DisplayName("GetPage handles null return")
        void getPageHandlesNull() {
            wiki.returnNullOnGetPage = true;
            String content = mediator.getPage("Test");
            assertEquals("", content);
        }

        @Test
        @DisplayName("Zeitgeist returns most common terms")
        void zeitgeistReturnsMostCommon() {
            mediator.search("foo", 1);
            mediator.search("foo", 1);
            mediator.search("bar", 1);
            clock.advance(100);

            List<String> top = mediator.zeitgeist(Duration.ofSeconds(10), 2);
            assertTrue(top.contains("foo"));
        }

        @Test
        @DisplayName("Zeitgeist respects time window")
        void zeitgeistRespectsTimeWindow() {
            mediator.search("old", 1);
            clock.advance(20000); // 20 seconds
            mediator.search("new", 1);

            // Only get terms from last 10 seconds
            List<String> top = mediator.zeitgeist(Duration.ofSeconds(10), 10);
            assertTrue(top.contains("new"));
            assertFalse(top.contains("old"));
        }

        @Test
        @DisplayName("PeakLoad counts requests correctly")
        void peakLoadCountsRequests() {
            mediator.search("a", 1);
            mediator.search("b", 1);
            mediator.search("c", 1);

            int peak = mediator.peakLoad(Duration.ofSeconds(10));
            assertTrue(peak >= 4); // 3 searches + 1 peakLoad
        }

        @Test
        @DisplayName("PeakLoad uses sliding window")
        void peakLoadUsesSlidingWindow() {
            // First burst
            mediator.search("a", 1);
            mediator.search("b", 1);
            clock.advance(200);
            // Second burst
            mediator.search("c", 1);
            mediator.search("d", 1);
            mediator.search("e", 1);

            int peak = mediator.peakLoad(Duration.ofMillis(100));
            // Peak should be around 3-4 (second burst + peakLoad call)
            assertTrue(peak >= 3);
        }

        @Test
        @DisplayName("PeakLoad with empty timestamps")
        void peakLoadEmptyTimestamps() throws Exception {
            // Create mediator without any prior requests
            WikiMediator fresh = new WikiMediator(wiki,
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    clock);
            // Use reflection to clear timestamps
            var field = WikiMediator.class.getDeclaredField("requestTimestamps");
            field.setAccessible(true);
            ((List<?>) field.get(fresh)).clear();

            int peak = fresh.peakLoad(Duration.ofSeconds(10));
            assertEquals(1, peak);
        }

        @Test
        @DisplayName("SaveData persists to file")
        void saveDataPersists() throws IOException {
            Path statsFile = tempDir.resolve("stats.json");
            WikiMediator m = new WikiMediator(wiki,
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    clock, statsFile);
            m.search("test", 1);
            m.saveData();
            assertTrue(Files.exists(statsFile));
        }

        @Test
        @DisplayName("Stats persist and reload correctly")
        void statsReload() throws IOException {
            Path statsFile = tempDir.resolve("stats.json");
            WikiMediator m1 = new WikiMediator(wiki,
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    clock, statsFile);
            m1.search("foo", 1);
            m1.getPage("bar");

            // Create new mediator loading from same file
            WikiMediator m2 = new WikiMediator(wiki,
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    clock, statsFile);

            int peak = m2.peakLoad(Duration.ofSeconds(10));
            assertTrue(peak >= 2);
        }

        @Test
        @DisplayName("persistStats creates missing directories")
        void persistStatsCreatesDirectories() throws IOException {
            Path nested = tempDir.resolve("nested").resolve("deep").resolve("stats.json");
            WikiMediator m = new WikiMediator(wiki,
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    clock, nested);
            m.search("test", 1);
            assertTrue(Files.exists(nested));
        }

        @Test
        @DisplayName("persistStats with null parent path")
        void persistStatsNullParent() throws IOException {
            Path flat = Path.of("flat-stats-test.json");
            try {
                Files.deleteIfExists(flat);
                WikiMediator m = new WikiMediator(wiki,
                        new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                        clock, flat);
                m.search("test", 1);
                assertTrue(Files.exists(flat));
            } finally {
                Files.deleteIfExists(flat);
            }
        }

        @Test
        @DisplayName("loadStats handles missing file")
        void loadStatsMissingFile() {
            Path missing = tempDir.resolve("nonexistent.json");
            // Should not throw
            WikiMediator m = new WikiMediator(wiki,
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    clock, missing);
            assertNotNull(m);
        }

        @Test
        @DisplayName("loadStats handles empty JSON")
        void loadStatsEmptyJson() throws IOException {
            Path stats = tempDir.resolve("empty.json");
            Files.writeString(stats, "{}");
            WikiMediator m = new WikiMediator(wiki,
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    clock, stats);
            assertTrue(m.peakLoad(Duration.ofSeconds(1)) >= 1);
        }

        @Test
        @DisplayName("loadStats handles corrupt JSON")
        void loadStatsCorruptJson() throws IOException {
            Path stats = tempDir.resolve("corrupt.json");
            Files.writeString(stats, "not valid json {{{");
            // Should not throw
            WikiMediator m = new WikiMediator(wiki,
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    clock, stats);
            assertNotNull(m);
        }

        @Test
        @DisplayName("persistStats with null statsFile does nothing")
        void persistStatsNullFile() throws Exception {
            WikiMediator m = new WikiMediator(wiki,
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    clock);
            // Use reflection to verify statsFile is null
            var field = WikiMediator.class.getDeclaredField("statsFile");
            field.setAccessible(true);
            assertNull(field.get(m));
            // Should not throw
            m.search("test", 1);
        }
    }

    // ==================== WikiMediator Query Tests ====================

    @Nested
    @DisplayName("WikiMediator Query Tests")
    class WikiMediatorQueryTests {

        private FakeWikiClient wiki;
        private WikiMediator mediator;

        @BeforeEach
        void setup() {
            wiki = new FakeWikiClient();
            mediator = new WikiMediator(wiki,
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    Clock.fixed(Instant.now(), ZoneOffset.UTC));
        }

        @Test
        @DisplayName("Query with title condition")
        void queryTitleCondition() throws InvalidQueryException {
            List<String> res = mediator.executeQuery("get page where title is 'Test'");
            assertEquals(List.of("Test"), res);
        }

        @Test
        @DisplayName("Query with category condition")
        void queryCategoryCondition() throws InvalidQueryException {
            wiki.categoryMembers.put("cat1", List.of("p1", "p2"));
            List<String> res = mediator.executeQuery("get page where category is 'cat1'");
            assertTrue(res.containsAll(List.of("p1", "p2")));
        }

        @Test
        @DisplayName("Query with AND condition")
        void queryAndCondition() throws InvalidQueryException {
            wiki.categoryMembers.put("c1", List.of("p1", "p2", "p3"));
            wiki.categoryMembers.put("c2", List.of("p2", "p3", "p4"));
            List<String> res = mediator.executeQuery(
                    "get page where (category is 'c1' and category is 'c2')");
            assertTrue(res.containsAll(List.of("p2", "p3")));
            assertFalse(res.contains("p1"));
            assertFalse(res.contains("p4"));
        }

        @Test
        @DisplayName("Query with OR condition")
        void queryOrCondition() throws InvalidQueryException {
            wiki.categoryMembers.put("c1", List.of("p1"));
            wiki.categoryMembers.put("c2", List.of("p2"));
            List<String> res = mediator.executeQuery(
                    "get page where (category is 'c1' or category is 'c2')");
            assertTrue(res.containsAll(List.of("p1", "p2")));
        }

        @Test
        @DisplayName("Query with ascending sort")
        void queryAscSort() throws InvalidQueryException {
            wiki.categoryMembers.put("cat", List.of("z", "a", "m"));
            List<String> res = mediator.executeQuery("get page where category is 'cat' asc");
            assertEquals(List.of("a", "m", "z"), res);
        }

        @Test
        @DisplayName("Query with descending sort")
        void queryDescSort() throws InvalidQueryException {
            wiki.categoryMembers.put("cat", List.of("z", "a", "m"));
            List<String> res = mediator.executeQuery("get page where category is 'cat' desc");
            assertEquals(List.of("z", "m", "a"), res);
        }

        @Test
        @DisplayName("Query without where returns empty")
        void queryWithoutWhere() throws InvalidQueryException {
            List<String> res = mediator.executeQuery("get page");
            assertTrue(res.isEmpty());
        }

        @Test
        @DisplayName("Query without where but with sort")
        void queryWithoutWhereWithSort() throws InvalidQueryException {
            List<String> res = mediator.executeQuery("get page asc");
            assertTrue(res.isEmpty());
        }

        @Test
        @DisplayName("Get category returns categories")
        void getCategoryQuery() throws InvalidQueryException {
            wiki.categories.put("p1", List.of("c1", "c2"));
            List<String> res = mediator.executeQuery("get category where title is 'p1'");
            assertTrue(res.containsAll(List.of("c1", "c2")));
        }

        @Test
        @DisplayName("Get author returns author")
        void getAuthorQuery() throws InvalidQueryException {
            wiki.pages.put("p1", "content");
            wiki.authors.put("p1", "alice");
            List<String> res = mediator.executeQuery("get author where title is 'p1'");
            assertEquals(List.of("alice"), res);
        }

        @Test
        @DisplayName("Get author with empty page returns empty")
        void getAuthorEmptyPage() throws InvalidQueryException {
            wiki.pages.put("p1", "");
            wiki.authors.put("p1", "alice");
            List<String> res = mediator.executeQuery("get author where title is 'p1'");
            assertTrue(res.isEmpty());
        }

        @Test
        @DisplayName("Get author with empty author returns empty")
        void getAuthorEmptyAuthor() throws InvalidQueryException {
            wiki.pages.put("p1", "content");
            wiki.authors.put("p1", "");
            List<String> res = mediator.executeQuery("get author where title is 'p1'");
            assertTrue(res.isEmpty());
        }

        @Test
        @DisplayName("Author condition returns empty")
        void authorConditionReturnsEmpty() throws InvalidQueryException {
            List<String> res = mediator.executeQuery(
                    "get page where (author is 'alice' and title is 'p1')");
            assertTrue(res.isEmpty());
        }

        @Test
        @DisplayName("Escaped quote in string literal")
        void escapedQuote() throws InvalidQueryException {
            List<String> res = mediator.executeQuery("get page where title is 'a''b'");
            assertEquals(List.of("a'b"), res);
        }

        @Test
        @DisplayName("Query must start with get")
        void queryMustStartWithGet() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("find page where title is 'x'"));
        }

        @Test
        @DisplayName("Invalid item type throws")
        void invalidItemTypeThrows() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get foo where title is 'x'"));
        }

        @Test
        @DisplayName("Unknown field throws")
        void unknownFieldThrows() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where unknown is 'x'"));
        }

        @Test
        @DisplayName("Missing 'is' throws")
        void missingIsThrows() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where title equals 'x'"));
        }

        @Test
        @DisplayName("Unquoted string throws")
        void unquotedStringThrows() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where title is x"));
        }

        @Test
        @DisplayName("Invalid sort throws")
        void invalidSortThrows() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where title is 'x' invalid"));
        }

        @Test
        @DisplayName("Missing closing paren throws")
        void missingCloseParenThrows() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where (title is 'x'"));
        }

        @Test
        @DisplayName("Invalid operator in compound throws")
        void invalidOperatorThrows() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where (title is 'x' xor title is 'y')"));
        }

        @Test
        @DisplayName("Empty query after get throws")
        void emptyAfterGetThrows() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get"));
        }

        @Test
        @DisplayName("Category members returns null")
        void categoryMembersNull() throws InvalidQueryException {
            // categoryMembers returns empty list by default in FakeWikiClient
            List<String> res = mediator.executeQuery("get page where category is 'unknown'");
            assertTrue(res.isEmpty());
        }
    }

    // ==================== InvalidQueryException Tests ====================

    @Nested
    @DisplayName("InvalidQueryException Tests")
    class InvalidQueryExceptionTests {

        @Test
        @DisplayName("Constructor with message")
        void constructorWithMessage() {
            InvalidQueryException ex = new InvalidQueryException("test message");
            assertEquals("test message", ex.getMessage());
        }

        @Test
        @DisplayName("Constructor with message and cause")
        void constructorWithCause() {
            Throwable cause = new RuntimeException("root cause");
            InvalidQueryException ex = new InvalidQueryException("test", cause);
            assertEquals("test", ex.getMessage());
            assertEquals(cause, ex.getCause());
        }
    }

    // ==================== WikiMediatorServer Tests ====================

    @Nested
    @DisplayName("WikiMediatorServer Tests")
    @Timeout(30)
    class WikiMediatorServerTests {

        private static final String AES_KEY = "The sky above the port was the color of television, tuned to a dead channel.";
        private Path tempDir;

        @BeforeEach
        void setup() throws IOException {
            tempDir = Files.createTempDirectory("server-test");
        }

        @AfterEach
        void cleanup() throws IOException {
            if (tempDir != null) {
                Files.walk(tempDir)
                        .sorted(Comparator.reverseOrder())
                        .forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (IOException ignored) {
                            }
                        });
            }
        }

        private WikiMediatorServer createServer(int port) {
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    Clock.systemUTC());
            return new WikiMediatorServer(port, 2, tempDir, mediator);
        }

        @Test
        @DisplayName("Constructor rejects zero concurrency")
        void rejectZeroConcurrency() {
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    Clock.systemUTC());
            assertThrows(IllegalArgumentException.class,
                    () -> new WikiMediatorServer(0, 0, tempDir, mediator));
        }

        @Test
        @DisplayName("Constructor rejects negative concurrency")
        void rejectNegativeConcurrency() {
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    Clock.systemUTC());
            assertThrows(IllegalArgumentException.class,
                    () -> new WikiMediatorServer(0, -1, tempDir, mediator));
        }

        @Test
        @DisplayName("AddUser with valid username")
        void addUserValid() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                String token = server.addUser("ValidUser");
                assertNotNull(token);
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser rejects null username")
        void addUserRejectsNull() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                assertNull(server.addUser(null));
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser rejects short username")
        void addUserRejectsShort() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                assertNull(server.addUser("abcde")); // less than 6 chars (5 chars)
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser rejects long username")
        void addUserRejectsLong() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                assertNull(server.addUser("ab3456789012345678")); // 18 chars, more than 17
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser rejects username starting with digit")
        void addUserRejectsStartDigit() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                assertNull(server.addUser("1user12")); // 7 chars, starts with digit
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser rejects username ending with underscore")
        void addUserRejectsEndUnderscore() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                assertNull(server.addUser("a_1234_")); // ends with underscore (also invalid position)
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser rejects duplicate username")
        void addUserRejectsDuplicate() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                server.addUser("TestUser");
                assertNull(server.addUser("TestUser"));
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser accepts exactly 6 char username")
        void addUserAccepts6Chars() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                assertNotNull(server.addUser("ab1234")); // exactly 6 chars
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser accepts exactly 17 char username")
        void addUserAccepts17Chars() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                assertNotNull(server.addUser("ab345678901234567")); // exactly 17 chars
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser accepts underscore in second position")
        void addUserAcceptsUnderscoreSecond() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                assertNotNull(server.addUser("a_123456")); // underscore at position 2
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser accepts dot in second position")
        void addUserAcceptsDotSecond() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                assertNotNull(server.addUser("a.123456")); // dot at position 2
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser rejects underscore after position 2")
        void addUserRejectsUnderscoreAfterPos2() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                assertNull(server.addUser("ab_12345")); // underscore at position 3
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("AddUser rejects dot after position 2")
        void addUserRejectsDotAfterPos2() throws IOException {
            WikiMediatorServer server = createServer(0);
            try {
                assertNull(server.addUser("ab.12345")); // dot at position 3
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("processRequest handles null type")
        void processRequestNullType() throws Exception {
            WikiMediatorServer server = createServer(0);
            try {
                var method = WikiMediatorServer.class.getDeclaredMethod("processRequest", String.class);
                method.setAccessible(true);
                String result = (String) method.invoke(server, "{}");
                Map<?, ?> map = new Gson().fromJson(result, Map.class);
                assertEquals("failed", map.get("status"));
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("processRequest handles invalid JSON")
        void processRequestInvalidJson() throws Exception {
            WikiMediatorServer server = createServer(0);
            try {
                var method = WikiMediatorServer.class.getDeclaredMethod("processRequest", String.class);
                method.setAccessible(true);
                String result = (String) method.invoke(server, "not json");
                Map<?, ?> map = new Gson().fromJson(result, Map.class);
                assertEquals("failed", map.get("status"));
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Session initiation and request")
        void sessionInitAndRequest() throws Exception {
            int port = 18090;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("Alice1");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                // Initiate session
                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                Map<?, ?> respMap = gson.fromJson(aes.decrypt(initResp.trim()), Map.class);
                assertEquals("success", respMap.get("status"));
                String sessionKey = (String) respMap.get("session_key");
                assertNotNull(sessionKey);

                // Search request
                String searchReq = gson.toJson(Map.of(
                        "type", "search",
                        "session_key", sessionKey,
                        "searchTerm", "test",
                        "limit", "5",
                        "id", "2"));
                String searchResp = send(port, aes.encrypt(searchReq));
                Map<?, ?> searchMap = gson.fromJson(aes.decrypt(searchResp.trim()), Map.class);
                assertEquals("success", searchMap.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Session init with bad token fails")
        void sessionInitBadToken() throws Exception {
            int port = 18091;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", "wrong_token",
                        "id", "1"));
                String resp = send(port, aes.encrypt(initReq));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Session init without token fails")
        void sessionInitNoToken() throws Exception {
            int port = 18092;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "id", "1"));
                String resp = send(port, aes.encrypt(initReq));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Request without session key fails")
        void requestWithoutSessionKey() throws Exception {
            int port = 18093;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String req = gson.toJson(Map.of(
                        "type", "search",
                        "searchTerm", "test",
                        "limit", "5",
                        "id", "1"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Request with invalid session key fails")
        void requestWithInvalidSessionKey() throws Exception {
            int port = 18094;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String req = gson.toJson(Map.of(
                        "type", "search",
                        "session_key", "invalid_key",
                        "searchTerm", "test",
                        "limit", "5",
                        "id", "1"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("GetPage request")
        void getPageRequest() throws Exception {
            int port = 18095;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                // Get session
                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                // GetPage
                String req = gson.toJson(Map.of(
                        "type", "getPage",
                        "session_key", sessionKey,
                        "pageTitle", "Test",
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("success", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Zeitgeist request")
        void zeitgeistRequest() throws Exception {
            int port = 18096;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                String req = gson.toJson(Map.of(
                        "type", "zeitgeist",
                        "session_key", sessionKey,
                        "duration", "10",
                        "limit", "5",
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("success", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("PeakLoad request")
        void peakLoadRequest() throws Exception {
            int port = 18097;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                String req = gson.toJson(Map.of(
                        "type", "peakLoad",
                        "session_key", sessionKey,
                        "duration", "10",
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("success", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Query request")
        void queryRequest() throws Exception {
            int port = 18098;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                String req = gson.toJson(Map.of(
                        "type", "query",
                        "session_key", sessionKey,
                        "query", "get page where title is 'Test'",
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("success", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Invalid query returns failed")
        void invalidQueryReturns() throws Exception {
            int port = 18099;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                String req = gson.toJson(Map.of(
                        "type", "query",
                        "session_key", sessionKey,
                        "query", "invalid query syntax",
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Unknown request type fails")
        void unknownRequestType() throws Exception {
            int port = 18100;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                String req = gson.toJson(Map.of(
                        "type", "unknown_type",
                        "session_key", sessionKey,
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Invalid timeout value fails")
        void invalidTimeoutValue() throws Exception {
            int port = 18101;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                String req = gson.toJson(Map.of(
                        "type", "search",
                        "session_key", sessionKey,
                        "searchTerm", "test",
                        "limit", "5",
                        "timeout", "not_a_number",
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Invalid limit value fails")
        void invalidLimitValue() throws Exception {
            int port = 18102;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                String req = gson.toJson(Map.of(
                        "type", "search",
                        "session_key", sessionKey,
                        "searchTerm", "test",
                        "limit", "not_a_number",
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Missing searchTerm fails")
        void missingSearchTerm() throws Exception {
            int port = 18103;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                String req = gson.toJson(Map.of(
                        "type", "search",
                        "session_key", sessionKey,
                        "limit", "5",
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Missing pageTitle fails")
        void missingPageTitle() throws Exception {
            int port = 18104;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                String req = gson.toJson(Map.of(
                        "type", "getPage",
                        "session_key", sessionKey,
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Negative duration fails")
        void negativeDuration() throws Exception {
            int port = 18105;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                String req = gson.toJson(Map.of(
                        "type", "zeitgeist",
                        "session_key", sessionKey,
                        "duration", "-5",
                        "limit", "5",
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Invalid duration for peakLoad fails")
        void invalidDurationPeakLoad() throws Exception {
            int port = 18106;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class).get("session_key");

                String req = gson.toJson(Map.of(
                        "type", "peakLoad",
                        "session_key", sessionKey,
                        "duration", "not_number",
                        "id", "2"));
                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
                assertEquals("failed", map.get("status"));

            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("User persistence across server restarts")
        void userPersistence() throws Exception {
            int port = 18107;
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    Clock.systemUTC());
            WikiMediatorServer server1 = new WikiMediatorServer(port, 2, tempDir, mediator);
            waitForServer(port);
            String token = server1.addUser("PersistUser");
            assertNotNull(token);
            server1.shutdown();

            // Create new server with same data dir
            WikiMediator mediator2 = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    Clock.systemUTC());
            WikiMediatorServer server2 = new WikiMediatorServer(port, 2, tempDir, mediator2);
            waitForServer(port);
            try {
                // Adding same user should fail
                assertNull(server2.addUser("PersistUser"));
            } finally {
                server2.shutdown();
            }
        }

        @Test
        @DisplayName("Server with null dataDir")
        void serverNullDataDir() {
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(10, Duration.ofSeconds(300)),
                    Clock.systemUTC());
            WikiMediatorServer server = new WikiMediatorServer(0, 1, null, mediator);
            try {
                // Should work without data persistence
                String token = server.addUser("TestUser");
                assertNotNull(token);
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("Session initiation without id")
        void sessionInitWithoutId() throws Exception {
            int port = 18108;
            WikiMediatorServer server = createServer(port);
            waitForServer(port);
            try {
                String token = server.addUser("User1234");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token));
                String initResp = send(port, aes.encrypt(initReq));
                Map<?, ?> map = gson.fromJson(aes.decrypt(initResp.trim()), Map.class);
                assertEquals("success", map.get("status"));
                assertFalse(map.containsKey("id"));

            } finally {
                server.shutdown();
            }
        }

        private String send(int port, String ciphertext) throws Exception {
            try (Socket socket = new Socket("localhost", port)) {
                socket.setSoTimeout(5000);
                BufferedWriter writer = new BufferedWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                writer.write(ciphertext);
                writer.newLine();
                writer.flush();
                return reader.readLine();
            }
        }

        private void waitForServer(int port) throws InterruptedException {
            for (int i = 0; i < 50; i++) {
                try (Socket ignored = new Socket("localhost", port)) {
                    return;
                } catch (IOException e) {
                    Thread.sleep(100);
                }
            }
            throw new RuntimeException("Server not ready on port " + port);
        }
    }

    // ==================== Thread Safety Tests ====================

    @Nested
    @DisplayName("Thread Safety Tests")
    class ThreadSafetyTests {

        @Test
        @DisplayName("WikiMediator concurrent access")
        void wikiMediatorConcurrent() throws Exception {
            FakeWikiClient wiki = new FakeWikiClient();
            Path tempDir = Files.createTempDirectory("concurrent-test");
            WikiMediator mediator = new WikiMediator(wiki,
                    new FSFTBuffer<>(100, Duration.ofSeconds(300)),
                    Clock.systemUTC(),
                    tempDir.resolve("stats.json"));

            ExecutorService pool = Executors.newFixedThreadPool(10);
            CountDownLatch latch = new CountDownLatch(1);

            for (int i = 0; i < 50; i++) {
                int idx = i;
                pool.submit(() -> {
                    try {
                        latch.await();
                        mediator.search("term" + idx, 5);
                        mediator.getPage("page" + idx);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }

            latch.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));

            // Verify stats file exists
            assertTrue(Files.exists(tempDir.resolve("stats.json")));

            // Cleanup
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        }
    }
}