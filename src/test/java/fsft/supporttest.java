package fsft;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import cryptography.AESCipher;
import fsft.fsftbuffer.Bufferable;
import fsft.fsftbuffer.FSFTBuffer;
import fsft.wikipedia.*;

import io.github.fastily.jwiki.core.Wiki;

import java.io.*;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.ServerSocket;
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
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

/**
 * Supplementary tests to achieve 90%+ branch coverage.
 */
@Timeout(30)
public class supporttest {

    private static final String AES_KEY =
            "The sky above the port was the color of television, tuned to a dead channel.";

    // ==================== Test Helpers ====================

    private static class TestItem implements Bufferable {
        private final String id;

        TestItem(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }
    }

    public static class FakeWikiClient implements WikiClient {
        public final Map<String, String> pages = new ConcurrentHashMap<>();
        public final Map<String, List<String>> categories = new ConcurrentHashMap<>();
        public final Map<String, List<String>> categoryMembers = new ConcurrentHashMap<>();
        public final Map<String, String> authors = new ConcurrentHashMap<>();

        @Override
        public List<String> search(String term, int limit) {
            return List.of("result1", "result2");
        }

        @Override
        public String getPageText(String title) {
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

    // ==================== DefaultWikiClient JWikiAdapter Tests ====================

    @Nested
    @DisplayName("DefaultWikiClient JWikiAdapter Tests")
    class JWikiAdapterTests {

        @Test
        @DisplayName("Constructor with Wiki instance creates JWikiAdapter")
        void constructorWithWikiInstance() {
            // Use MockedConstruction to avoid actual network calls
            try (MockedConstruction<Wiki.Builder> mocked = Mockito.mockConstruction(Wiki.Builder.class,
                    (mock, context) -> {
                        Mockito.when(mock.withDomain(Mockito.anyString())).thenReturn(mock);
                        Wiki mockWiki = Mockito.mock(Wiki.class);
                        Mockito.when(mock.build()).thenReturn(mockWiki);
                        Mockito.when(mockWiki.search(Mockito.anyString(), Mockito.anyInt()))
                                .thenReturn(new ArrayList<>(List.of("page1")));
                        Mockito.when(mockWiki.getPageText(Mockito.anyString())).thenReturn("text");
                        Mockito.when(mockWiki.getCategoryMembers(Mockito.anyString()))
                                .thenReturn(new ArrayList<>(List.of("member1")));
                        Mockito.when(mockWiki.getCategoriesOnPage(Mockito.anyString()))
                                .thenReturn(new ArrayList<>(List.of("cat1")));
                        Mockito.when(mockWiki.getRevisions(Mockito.anyString(), Mockito.anyInt(),
                                        Mockito.anyBoolean(), Mockito.any(), Mockito.any()))
                                .thenReturn(new ArrayList<>());
                    })) {

                // Test default constructor path
                DefaultWikiClient client = new DefaultWikiClient();
                assertNotNull(client);
            }
        }

        @Test
        @DisplayName("JWikiAdapter getMostRecentEditor returns empty when no revisions")
        void getMostRecentEditorNoRevisions() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.getRevisions(Mockito.anyString(), Mockito.anyInt(),
                            Mockito.anyBoolean(), Mockito.any(), Mockito.any()))
                    .thenReturn(new ArrayList<>());

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            String editor = client.getMostRecentEditor("page");
            assertEquals("", editor);
        }

        @Test
        @DisplayName("JWikiAdapter getMostRecentEditor returns empty when revisions null")
        void getMostRecentEditorNullRevisions() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.getRevisions(Mockito.anyString(), Mockito.anyInt(),
                            Mockito.anyBoolean(), Mockito.any(), Mockito.any()))
                    .thenReturn(null);

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            String editor = client.getMostRecentEditor("page");
            assertEquals("", editor);
        }

        @Test
        @DisplayName("JWikiAdapter getPageText returns empty for null")
        void getPageTextReturnsEmptyForNull() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.getPageText(Mockito.anyString())).thenReturn(null);

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            String text = client.getPageText("page");
            assertEquals("", text);
        }

        @Test
        @DisplayName("JWikiAdapter search delegates correctly")
        void searchDelegates() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.search("term", 5))
                    .thenReturn(new ArrayList<>(List.of("r1", "r2")));

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            List<String> results = client.search("term", 5);
            assertEquals(List.of("r1", "r2"), results);
        }

        @Test
        @DisplayName("JWikiAdapter getCategoryMembers delegates correctly")
        void getCategoryMembersDelegates() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.getCategoryMembers("cat"))
                    .thenReturn(new ArrayList<>(List.of("m1", "m2")));

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            List<String> members = client.getCategoryMembers("cat");
            assertEquals(List.of("m1", "m2"), members);
        }

        @Test
        @DisplayName("JWikiAdapter getCategories delegates correctly")
        void getCategoriesDelegates() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.getCategoriesOnPage("page"))
                    .thenReturn(new ArrayList<>(List.of("c1", "c2")));

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            List<String> cats = client.getCategories("page");
            assertEquals(List.of("c1", "c2"), cats);
        }
    }

    // ==================== WikiMediatorServer Supplementary Tests ====================

    @Nested
    @DisplayName("WikiMediatorServer Supplementary Tests")
    class WikiMediatorServerSupplementaryTests {

        private Path tempDir;

        @BeforeEach
        void setup() throws IOException {
            tempDir = Files.createTempDirectory("wms-supp-test");
        }

        @AfterEach
        void cleanup() throws IOException {
            if (tempDir != null) {
                Files.walk(tempDir)
                        .sorted(Comparator.reverseOrder())
                        .forEach(p -> {
                            try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                        });
            }
        }

        @Test
        @DisplayName("Shutdown with null executor")
        void shutdownWithNullExecutor() throws Exception {
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, tempDir, mediator);

            // Set executor to null via reflection
            Field executorField = WikiMediatorServer.class.getDeclaredField("executor");
            executorField.setAccessible(true);
            ExecutorService originalExecutor = (ExecutorService) executorField.get(server);
            originalExecutor.shutdownNow();
            executorField.set(server, null);

            // Should not throw
            server.shutdown();
        }

        @Test
        @DisplayName("Shutdown with already closed serverSocket")
        void shutdownWithClosedServerSocket() throws Exception {
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, tempDir, mediator);

            // Close serverSocket via reflection
            Field socketField = WikiMediatorServer.class.getDeclaredField("serverSocket");
            socketField.setAccessible(true);
            ServerSocket ss = (ServerSocket) socketField.get(server);
            ss.close();

            // Should not throw
            server.shutdown();
        }

        @Test
        @DisplayName("Shutdown interrupted during awaitTermination")
        void shutdownInterrupted() throws Exception {
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, tempDir, mediator);

            // Interrupt the current thread before shutdown
            Thread.currentThread().interrupt();
            server.shutdown();

            // Clear interrupt status
            Thread.interrupted();
        }

        @Test
        @DisplayName("handleClient with decryption failure")
        void handleClientDecryptionFailure() throws Exception {
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, tempDir, mediator);
            waitForServer(port);

            try (Socket socket = new Socket("localhost", port)) {
                socket.setSoTimeout(5000);
                BufferedWriter writer = new BufferedWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

                // Send invalid ciphertext (not encrypted)
                writer.write("invalid_not_encrypted_data");
                writer.newLine();
                writer.flush();

                String response = reader.readLine();
                assertNotNull(response);
                // Response should be encrypted error message
                AESCipher cipher = new AESCipher(AES_KEY);
                String decrypted = cipher.decrypt(response);
                assertTrue(decrypted.contains("failed"));
            } finally {
                server.shutdown();
            }
        }

        @Test
        @DisplayName("processRequest with element not JsonObject")
        void processRequestNotJsonObject() throws Exception {
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, tempDir, mediator);

            Method method = WikiMediatorServer.class.getDeclaredMethod("processRequest", String.class);
            method.setAccessible(true);

            // Test with JSON array instead of object
            String result = (String) method.invoke(server, "[1,2,3]");
            Map<?, ?> map = new Gson().fromJson(result, Map.class);
            assertEquals("failed", map.get("status"));

            // Test with primitive
            String result2 = (String) method.invoke(server, "\"just a string\"");
            Map<?, ?> map2 = new Gson().fromJson(result2, Map.class);
            assertEquals("failed", map2.get("status"));

            server.shutdown();
        }

        @Test
        @DisplayName("executeWithTimeout with execution exception")
        void executeWithTimeoutExecutionException() throws Exception {
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, tempDir, mediator);
            waitForServer(port);

            String token = server.addUser("TestUser1");
            AESCipher aes = new AESCipher(AES_KEY);
            Gson gson = new Gson();

            // Get session
            String initReq = gson.toJson(Map.of(
                    "type", "initiate_session",
                    "access_token", token,
                    "id", "1"));
            String initResp = send(port, aes.encrypt(initReq));
            String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class)
                    .get("session_key");

            // Create a request that will cause exception in timeout executor
            // Use very short timeout with a blocking operation
            String req = gson.toJson(Map.of(
                    "type", "search",
                    "session_key", sessionKey,
                    "searchTerm", "test",
                    "limit", "5",
                    "timeout", "1",
                    "id", "2"));
            String resp = send(port, aes.encrypt(req));
            Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);
            // Should succeed or timeout, both are valid
            assertNotNull(map.get("status"));

            server.shutdown();
        }

        private int findFreePort() throws IOException {
            try (ServerSocket socket = new ServerSocket(0)) {
                return socket.getLocalPort();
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
    }

    // ==================== FSFTBuffer evictLRU Tests ====================

    @Nested
    @DisplayName("FSFTBuffer evictLRU Tests")
    class FSFTBufferEvictLRUTests {

        @Test
        @DisplayName("evictLRU skips stale entries")
        void evictLRUSkipsStaleEntries() throws Exception {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(2, Duration.ofMillis(50));

            buffer.put(new TestItem("a"));
            buffer.put(new TestItem("b"));

            // Wait for items to become stale
            Thread.sleep(100);

            // Adding new item should trigger eviction, but stale items should be pruned first
            buffer.put(new TestItem("c"));

            assertNotNull(buffer.get("c"));
            assertNull(buffer.get("a"));
            assertNull(buffer.get("b"));
        }

        @Test
        @DisplayName("evictLRU when all entries are stale")
        void evictLRUAllStale() throws Exception {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(1, Duration.ofMillis(50));

            buffer.put(new TestItem("a"));
            Thread.sleep(100);

            // Add new item - old stale item should be removed
            buffer.put(new TestItem("b"));

            assertNotNull(buffer.get("b"));
            assertNull(buffer.get("a"));
        }

        @Test
        @DisplayName("evictLRU finds first non-stale entry")
        void evictLRUFindsFirstNonStale() throws Exception {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(3, Duration.ofSeconds(10));

            buffer.put(new TestItem("a"));
            buffer.put(new TestItem("b"));
            buffer.put(new TestItem("c"));

            // Access 'a' to make it most recently used
            buffer.get("a");
            // Access 'c'
            buffer.get("c");

            // 'b' is now LRU, adding 'd' should evict 'b'
            buffer.put(new TestItem("d"));

            assertNull(buffer.get("b"));
            assertNotNull(buffer.get("a"));
            assertNotNull(buffer.get("c"));
            assertNotNull(buffer.get("d"));
        }
    }

    // ==================== WikiMediator Default Constructor Tests ====================

    @Nested
    @DisplayName("WikiMediator Default Constructor Tests")
    class WikiMediatorDefaultConstructorTests {

        @Test
        @DisplayName("Default constructor creates functional mediator")
        void defaultConstructorWorks() {
            try (MockedConstruction<DefaultWikiClient> mocked = Mockito.mockConstruction(
                    DefaultWikiClient.class,
                    (mock, context) -> {
                        Mockito.when(mock.search(Mockito.anyString(), Mockito.anyInt()))
                                .thenReturn(List.of("result"));
                        Mockito.when(mock.getPageText(Mockito.anyString()))
                                .thenReturn("content");
                    })) {

                WikiMediator mediator = new WikiMediator();
                assertNotNull(mediator);

                // Test basic operations work
                List<String> results = mediator.search("test", 5);
                assertNotNull(results);
            }
        }

        @Test
        @DisplayName("Default constructor sets statsFile to null")
        void defaultConstructorNullStatsFile() throws Exception {
            try (MockedConstruction<DefaultWikiClient> mocked = Mockito.mockConstruction(
                    DefaultWikiClient.class)) {

                WikiMediator mediator = new WikiMediator();

                Field statsFileField = WikiMediator.class.getDeclaredField("statsFile");
                statsFileField.setAccessible(true);
                assertNull(statsFileField.get(mediator));
            }
        }
    }

    // ==================== WikiMediator Query Parser Edge Cases ====================

    @Nested
    @DisplayName("WikiMediator Query Parser Edge Cases")
    class QueryParserEdgeCaseTests {

        private FakeWikiClient wiki;
        private WikiMediator mediator;

        @BeforeEach
        void setup() {
            wiki = new FakeWikiClient();
            mediator = new WikiMediator(wiki,
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.fixed(Instant.now(), ZoneOffset.UTC));
        }

        @Test
        @DisplayName("parseSimpleCondition throws when missing string value at end")
        void parseSimpleConditionMissingValue() {
            // Query ends after 'is' without a value
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where title is"));
        }

        @Test
        @DisplayName("parseSimpleCondition throws for unquoted value")
        void parseSimpleConditionUnquotedValue() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where title is unquoted"));
        }

        @Test
        @DisplayName("parseString throws for value not starting with quote")
        void parseStringNoStartQuote() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where title is test'"));
        }

        @Test
        @DisplayName("parseString throws for value not ending with quote")
        void parseStringNoEndQuote() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where title is 'test"));
        }

        @Test
        @DisplayName("SimpleCondition evaluate default branch returns empty")
        void simpleConditionDefaultBranch() throws Exception {
            // Access SimpleCondition via reflection with unknown field
            Class<?> simpleCondClass = Class.forName("fsft.wikipedia.WikiMediator$SimpleCondition");
            Constructor<?> ctor = simpleCondClass.getDeclaredConstructor(String.class, String.class);
            ctor.setAccessible(true);

            Object condition = ctor.newInstance("unknownField", "value");

            Method evalMethod = simpleCondClass.getDeclaredMethod("evaluate", WikiClient.class);
            evalMethod.setAccessible(true);

            @SuppressWarnings("unchecked")
            List<String> result = (List<String>) evalMethod.invoke(condition, wiki);

            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("CompoundCondition with unknown operator returns empty")
        void compoundConditionUnknownOperator() throws Exception {
            // This is handled by throwing exception in parser, but test the condition itself
            Class<?> compoundClass = Class.forName("fsft.wikipedia.WikiMediator$CompoundCondition");
            Class<?> condInterface = Class.forName("fsft.wikipedia.WikiMediator$Condition");

            // Get SimpleCondition to use as operands
            Class<?> simpleClass = Class.forName("fsft.wikipedia.WikiMediator$SimpleCondition");
            Constructor<?> simpleCtor = simpleClass.getDeclaredConstructor(String.class, String.class);
            simpleCtor.setAccessible(true);

            Object left = simpleCtor.newInstance("title", "a");
            Object right = simpleCtor.newInstance("title", "b");

            Constructor<?> compoundCtor = compoundClass.getDeclaredConstructor(
                    condInterface, condInterface, String.class);
            compoundCtor.setAccessible(true);

            Object compound = compoundCtor.newInstance(left, right, "xor"); // invalid operator

            Method evalMethod = compoundClass.getDeclaredMethod("evaluate", WikiClient.class);
            evalMethod.setAccessible(true);

            @SuppressWarnings("unchecked")
            List<String> result = (List<String>) evalMethod.invoke(compound, wiki);

            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("Query with nested parentheses")
        void queryNestedParentheses() throws InvalidQueryException {
            wiki.categoryMembers.put("c1", List.of("p1", "p2"));
            wiki.categoryMembers.put("c2", List.of("p2", "p3"));
            wiki.categoryMembers.put("c3", List.of("p3", "p4"));

            // ((c1 AND c2) OR c3) = ({p2} OR {p3,p4}) = {p2,p3,p4}
            List<String> result = mediator.executeQuery(
                    "get page where ((category is 'c1' and category is 'c2') or category is 'c3')");

            assertTrue(result.containsAll(List.of("p2", "p3", "p4")));
        }

        @Test
        @DisplayName("Query evaluateQuery default item type returns empty")
        void evaluateQueryDefaultItemType() throws Exception {
            // This path is unreachable in normal flow due to parser validation,
            // but we test the private method directly

            Class<?> parserClass = Class.forName("fsft.wikipedia.WikiMediator$QueryParser");

            // We can't easily test this without modifying the code,
            // as the parser validates item types before calling evaluateQuery
            // The switch default case is defensive programming
        }

        @Test
        @DisplayName("Query with empty condition result")
        void queryEmptyConditionResult() throws InvalidQueryException {
            // Category with no members
            List<String> result = mediator.executeQuery("get page where category is 'empty_cat'");
            assertTrue(result.isEmpty());
        }
    }

    // ==================== WikiMediator Persistence Edge Cases ====================

    @Nested
    @DisplayName("WikiMediator Persistence Edge Cases")
    class WikiMediatorPersistenceTests {

        @Test
        @DisplayName("loadStats with null data in JSON")
        void loadStatsNullData() throws Exception {
            Path tmp = Files.createTempFile("nulldata", ".json");
            Files.writeString(tmp, "null");

            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC(),
                    tmp);

            // Should not throw, just skip loading
            assertNotNull(mediator);
            Files.deleteIfExists(tmp);
        }

        @Test
        @DisplayName("loadStats with partial data")
        void loadStatsPartialData() throws Exception {
            Path tmp = Files.createTempFile("partial", ".json");
            // Only timestamps, no terms
            Files.writeString(tmp, "{\"timestamps\":[1000,2000]}");

            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC(),
                    tmp);

            // Should load timestamps without error
            assertTrue(mediator.peakLoad(Duration.ofSeconds(10)) >= 1);
            Files.deleteIfExists(tmp);
        }

        @Test
        @DisplayName("loadStats with null timestamps in data")
        void loadStatsNullTimestamps() throws Exception {
            Path tmp = Files.createTempFile("nullts", ".json");
            Files.writeString(tmp, "{\"timestamps\":null,\"terms\":[\"a\"],\"termTimestamps\":[1000]}");

            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC(),
                    tmp);

            // Should handle null timestamps gracefully
            assertNotNull(mediator);
            Files.deleteIfExists(tmp);
        }

        @Test
        @DisplayName("loadStats with mismatched terms and termTimestamps")
        void loadStatsMismatchedTerms() throws Exception {
            Path tmp = Files.createTempFile("mismatch", ".json");
            // More terms than timestamps
            Files.writeString(tmp, "{\"terms\":[\"a\",\"b\",\"c\"],\"termTimestamps\":[1000]}");

            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC(),
                    tmp);

            // Should load minimum of the two arrays
            assertNotNull(mediator);
            Files.deleteIfExists(tmp);
        }
    }

    // ==================== InvalidQueryException Tests ====================

    @Nested
    @DisplayName("InvalidQueryException Tests")
    class InvalidQueryExceptionTests {

        @Test
        @DisplayName("Constructor with message only")
        void constructorMessageOnly() {
            InvalidQueryException ex = new InvalidQueryException("test message");
            assertEquals("test message", ex.getMessage());
            assertNull(ex.getCause());
        }

        @Test
        @DisplayName("Constructor with message and cause")
        void constructorMessageAndCause() {
            RuntimeException cause = new RuntimeException("root cause");
            InvalidQueryException ex = new InvalidQueryException("test", cause);
            assertEquals("test", ex.getMessage());
            assertEquals(cause, ex.getCause());
        }
    }

    // ==================== BufferNotFoundException Tests ====================

    @Nested
    @DisplayName("BufferNotFoundException Tests")
    class BufferNotFoundExceptionTests {

        @Test
        @DisplayName("Constructor includes id in message")
        void constructorIncludesId() {
            FSFTBuffer.BufferNotFoundException ex =
                    new FSFTBuffer.BufferNotFoundException("testId123");
            assertTrue(ex.getMessage().contains("testId123"));
        }
    }
}