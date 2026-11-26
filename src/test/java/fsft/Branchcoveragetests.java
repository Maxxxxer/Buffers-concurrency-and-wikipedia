package fsft;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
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
 * Additional tests for branch coverage.
 */
@Timeout(30)
public class Branchcoveragetests {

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
        public boolean throwOnSearch = false;

        @Override
        public List<String> search(String term, int limit) {
            if (throwOnSearch) {
                throw new RuntimeException("Search error");
            }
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

    // ==================== FSFTBuffer evictLRU Tests ====================

    @Nested
    @DisplayName("FSFTBuffer evictLRU Branch Tests")
    class FSFTBufferEvictLRUTests {

        @Test
        @DisplayName("evictLRU when all entries are stale - lruKey remains null")
        void evictLRUAllStaleNoEviction() throws Exception {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(2, Duration.ofMillis(10));

            buffer.put(new TestItem("a"));
            buffer.put(new TestItem("b"));

            // Wait for all items to become stale
            Thread.sleep(50);

            // Now add a new item - should prune stale entries first
            // The evictLRU will find no non-stale entry, lruKey stays null
            buffer.put(new TestItem("c"));

            // Only 'c' should exist
            assertNotNull(buffer.get("c"));
            assertNull(buffer.get("a"));
            assertNull(buffer.get("b"));
        }

        @Test
        @DisplayName("evictLRU finds first non-stale entry in iteration order")
        void evictLRUFindsFirstNonStaleEntry() throws Exception {
            FSFTBuffer<TestItem> buffer = new FSFTBuffer<>(2, Duration.ofSeconds(60));

            buffer.put(new TestItem("first"));
            buffer.put(new TestItem("second"));

            // Add third item - should evict "first" (LRU in access-order LinkedHashMap)
            buffer.put(new TestItem("third"));

            assertNull(buffer.get("first")); // evicted
            assertNotNull(buffer.get("second"));
            assertNotNull(buffer.get("third"));
        }
    }

    // ==================== WikiMediatorServer Constructor Tests ====================

    @Nested
    @DisplayName("WikiMediatorServer Constructor Tests")
    class ServerConstructorTests {

        @Test
        @DisplayName("Default constructor creates server with wiki-data directory")
        void defaultConstructorCreatesServer() throws Exception {
            Path wikiDataDir = Path.of("wiki-data");
            boolean existedBefore = Files.exists(wikiDataDir);

            try (MockedConstruction<WikiMediator> mocked = Mockito.mockConstruction(WikiMediator.class)) {
                int port = findFreePort();
                WikiMediatorServer server = new WikiMediatorServer(port, 1);
                waitForServer(port);

                assertNotNull(server);
                assertEquals(1, mocked.constructed().size());

                server.shutdown();
            } finally {
                // Cleanup if we created the directory
                if (!existedBefore && Files.exists(wikiDataDir)) {
                    deleteDirectory(wikiDataDir);
                }
            }
        }

        @Test
        @DisplayName("Constructor throws RuntimeException when port is bound")
        void constructorThrowsWhenPortBound() throws Exception {
            Path dir = Files.createTempDirectory("port-bound-test");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());

            try (ServerSocket blocker = new ServerSocket(0)) {
                int port = blocker.getLocalPort();

                RuntimeException ex = assertThrows(RuntimeException.class,
                        () -> new WikiMediatorServer(port, 1, dir, mediator));
                assertTrue(ex.getMessage().contains("Failed to start server"));
            } finally {
                deleteDirectory(dir);
            }
        }
    }

    // ==================== WikiMediatorServer Shutdown Tests ====================

    @Nested
    @DisplayName("WikiMediatorServer Shutdown Tests")
    class ServerShutdownTests {

        @Test
        @DisplayName("shutdown calls executor.shutdownNow when awaitTermination times out")
        void shutdownCallsShutdownNowOnTimeout() throws Exception {
            Path dir = Files.createTempDirectory("shutdown-timeout");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);
            waitForServer(port);

            // Replace executor with a mock that times out
            Field executorField = WikiMediatorServer.class.getDeclaredField("executor");
            executorField.setAccessible(true);
            ExecutorService originalExecutor = (ExecutorService) executorField.get(server);

            ExecutorService mockExecutor = Mockito.mock(ExecutorService.class);
            Mockito.when(mockExecutor.awaitTermination(Mockito.anyLong(), Mockito.any()))
                    .thenReturn(false); // simulate timeout
            executorField.set(server, mockExecutor);

            server.shutdown();

            Mockito.verify(mockExecutor).shutdown();
            Mockito.verify(mockExecutor).shutdownNow();

            originalExecutor.shutdownNow();
            deleteDirectory(dir);
        }

        @Test
        @DisplayName("shutdown handles InterruptedException during awaitTermination")
        void shutdownHandlesInterruption() throws Exception {
            Path dir = Files.createTempDirectory("shutdown-interrupt");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);
            waitForServer(port);

            // Replace executor with a mock that throws InterruptedException
            Field executorField = WikiMediatorServer.class.getDeclaredField("executor");
            executorField.setAccessible(true);
            ExecutorService originalExecutor = (ExecutorService) executorField.get(server);

            ExecutorService mockExecutor = Mockito.mock(ExecutorService.class);
            Mockito.when(mockExecutor.awaitTermination(Mockito.anyLong(), Mockito.any()))
                    .thenThrow(new InterruptedException());
            executorField.set(server, mockExecutor);

            server.shutdown();

            Mockito.verify(mockExecutor).shutdownNow();

            originalExecutor.shutdownNow();
            deleteDirectory(dir);
        }

        @Test
        @DisplayName("shutdown handles already closed serverSocket")
        void shutdownWithClosedSocket() throws Exception {
            Path dir = Files.createTempDirectory("shutdown-closed");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);
            waitForServer(port);

            // Close the socket before shutdown
            Field socketField = WikiMediatorServer.class.getDeclaredField("serverSocket");
            socketField.setAccessible(true);
            ServerSocket ss = (ServerSocket) socketField.get(server);
            ss.close();

            // Should not throw
            server.shutdown();

            deleteDirectory(dir);
        }
    }

    // ==================== WikiMediatorServer processRequest Tests ====================

    @Nested
    @DisplayName("WikiMediatorServer processRequest Tests")
    class ProcessRequestTests {

        private Path tempDir;
        private WikiMediatorServer server;

        @BeforeEach
        void setup() throws Exception {
            tempDir = Files.createTempDirectory("process-req-test");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            server = new WikiMediatorServer(port, 1, tempDir, mediator);
        }

        @AfterEach
        void cleanup() throws Exception {
            if (server != null) {
                server.shutdown();
            }
            if (tempDir != null) {
                deleteDirectory(tempDir);
            }
        }

        @Test
        @DisplayName("processRequest returns failure for null request")
        void processRequestNullRequest() throws Exception {
            Method method = WikiMediatorServer.class.getDeclaredMethod("processRequest", String.class);
            method.setAccessible(true);

            String result = (String) method.invoke(server, new Object[]{null});
            Map<?, ?> map = new Gson().fromJson(result, Map.class);

            assertEquals("failed", map.get("status"));
            assertTrue(map.get("error").toString().contains("Null"));
        }

        @Test
        @DisplayName("processRequest returns failure for invalid JSON")
        void processRequestInvalidJson() throws Exception {
            Method method = WikiMediatorServer.class.getDeclaredMethod("processRequest", String.class);
            method.setAccessible(true);

            String result = (String) method.invoke(server, "not valid json {{{");
            Map<?, ?> map = new Gson().fromJson(result, Map.class);

            assertEquals("failed", map.get("status"));
        }

        @Test
        @DisplayName("processRequest returns failure when getAsJsonObject returns null")
        void processRequestNullJsonObject() throws Exception {
            Method method = WikiMediatorServer.class.getDeclaredMethod("processRequest", String.class);
            method.setAccessible(true);

            // Mock JsonParser to return element where getAsJsonObject() returns null
            try (MockedStatic<JsonParser> mocked = Mockito.mockStatic(JsonParser.class)) {
                JsonElement mockElement = Mockito.mock(JsonElement.class);
                Mockito.when(mockElement.isJsonObject()).thenReturn(true);
                Mockito.when(mockElement.getAsJsonObject()).thenReturn(null);
                mocked.when(() -> JsonParser.parseString(Mockito.anyString())).thenReturn(mockElement);

                String result = (String) method.invoke(server, "{}");
                Map<?, ?> map = new Gson().fromJson(result, Map.class);

                assertEquals("failed", map.get("status"));
            }
        }

        @Test
        @DisplayName("processRequest returns failure for missing query field")
        void processRequestMissingQueryField() throws Exception {
            // Add user and get session
            String token = server.addUser("QueryTest1");
            assertNotNull(token);

            AESCipher aes = new AESCipher(AES_KEY);
            Gson gson = new Gson();

            // Initiate session
            String initReq = gson.toJson(Map.of(
                    "type", "initiate_session",
                    "access_token", token,
                    "id", "1"));

            Method method = WikiMediatorServer.class.getDeclaredMethod("processRequest", String.class);
            method.setAccessible(true);

            String initResult = (String) method.invoke(server, initReq);
            Map<?, ?> initMap = gson.fromJson(initResult, Map.class);
            String sessionKey = (String) initMap.get("session_key");

            // Send query request without 'query' field
            String queryReq = gson.toJson(Map.of(
                    "type", "query",
                    "session_key", sessionKey,
                    "id", "2"));

            String result = (String) method.invoke(server, queryReq);
            Map<?, ?> map = gson.fromJson(result, Map.class);

            assertEquals("failed", map.get("status"));
            assertTrue(map.get("error").toString().contains("Missing query"));
        }
    }

    // ==================== WikiMediatorServer executeWithTimeout Tests ====================

    @Nested
    @DisplayName("WikiMediatorServer executeWithTimeout Tests")
    class ExecuteWithTimeoutTests {

        @Test
        @DisplayName("executeWithTimeout returns failure on TimeoutException")
        void executeWithTimeoutTimesOut() throws Exception {
            Path dir = Files.createTempDirectory("timeout-test");

            // Create a slow wiki client
            WikiClient slowWiki = new WikiClient() {
                @Override
                public List<String> search(String term, int limit) {
                    try {
                        Thread.sleep(5000); // Very slow
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return List.of();
                }

                @Override
                public String getPageText(String title) {
                    return "";
                }

                @Override
                public List<String> getCategoryMembers(String category) {
                    return List.of();
                }

                @Override
                public List<String> getCategories(String title) {
                    return List.of();
                }

                @Override
                public String getMostRecentEditor(String title) {
                    return "";
                }
            };

            WikiMediator mediator = new WikiMediator(slowWiki,
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);
            waitForServer(port);

            try {
                String token = server.addUser("SlowUser1");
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

                // Request with very short timeout
                String req = gson.toJson(Map.of(
                        "type", "search",
                        "session_key", sessionKey,
                        "searchTerm", "test",
                        "limit", "5",
                        "timeout", "0", // immediate timeout
                        "id", "2"));

                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);

                assertEquals("failed", map.get("status"));
                assertTrue(map.get("error").toString().contains("timed out"));
            } finally {
                server.shutdown();
                deleteDirectory(dir);
            }
        }

        @Test
        @DisplayName("executeWithTimeout handles exception in task")
        void executeWithTimeoutException() throws Exception {
            Path dir = Files.createTempDirectory("exception-test");

            // WikiMediator.search() catches exceptions internally and returns empty list
            // So we test that the request completes (success or with empty results)
            // rather than expecting failure
            WikiClient throwingWiki = new WikiClient() {
                @Override
                public List<String> search(String term, int limit) {
                    throw new RuntimeException("Intentional error");
                }

                @Override
                public String getPageText(String title) {
                    throw new RuntimeException("Intentional error");
                }

                @Override
                public List<String> getCategoryMembers(String category) {
                    return List.of();
                }

                @Override
                public List<String> getCategories(String title) {
                    return List.of();
                }

                @Override
                public String getMostRecentEditor(String title) {
                    return "";
                }
            };

            WikiMediator mediator = new WikiMediator(throwingWiki,
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);
            waitForServer(port);

            try {
                String token = server.addUser("ThrowUser1");
                AESCipher aes = new AESCipher(AES_KEY);
                Gson gson = new Gson();

                String initReq = gson.toJson(Map.of(
                        "type", "initiate_session",
                        "access_token", token,
                        "id", "1"));
                String initResp = send(port, aes.encrypt(initReq));
                String sessionKey = (String) gson.fromJson(aes.decrypt(initResp.trim()), Map.class)
                        .get("session_key");

                // Request with timeout - WikiMediator catches exception, returns empty list
                String req = gson.toJson(Map.of(
                        "type", "search",
                        "session_key", sessionKey,
                        "searchTerm", "test",
                        "limit", "5",
                        "timeout", "10",
                        "id", "2"));

                String resp = send(port, aes.encrypt(req));
                Map<?, ?> map = gson.fromJson(aes.decrypt(resp.trim()), Map.class);

                // WikiMediator.search() catches exceptions and returns empty list
                // So the request succeeds with empty results
                assertEquals("success", map.get("status"));
            } finally {
                server.shutdown();
                deleteDirectory(dir);
            }
        }
    }

    // ==================== WikiMediatorServer findUserByToken Tests ====================

    @Nested
    @DisplayName("WikiMediatorServer findUserByToken Tests")
    class FindUserByTokenTests {

        @Test
        @DisplayName("findUserByToken returns null for null token")
        void findUserByTokenNullToken() throws Exception {
            Path dir = Files.createTempDirectory("finduser-null");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);

            try {
                Method method = WikiMediatorServer.class.getDeclaredMethod("findUserByToken", String.class);
                method.setAccessible(true);

                Object result = method.invoke(server, new Object[]{null});
                assertNull(result);
            } finally {
                server.shutdown();
                deleteDirectory(dir);
            }
        }

        @Test
        @DisplayName("findUserByToken returns username for valid token")
        void findUserByTokenValidToken() throws Exception {
            Path dir = Files.createTempDirectory("finduser-valid");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);

            try {
                String token = server.addUser("FindUser1");
                assertNotNull(token);

                Method method = WikiMediatorServer.class.getDeclaredMethod("findUserByToken", String.class);
                method.setAccessible(true);

                Object result = method.invoke(server, token);
                assertEquals("FindUser1", result);
            } finally {
                server.shutdown();
                deleteDirectory(dir);
            }
        }
    }

    // ==================== WikiMediatorServer persistUsers Tests ====================

    @Nested
    @DisplayName("WikiMediatorServer persistUsers Tests")
    class PersistUsersTests {

        @Test
        @DisplayName("persistUsers creates parent directories if needed")
        void persistUsersCreatesParentDirs() throws Exception {
            Path dir = Files.createTempDirectory("persist-parent");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);

            try {
                // Set usersFile to nested path
                Field usersFileField = WikiMediatorServer.class.getDeclaredField("usersFile");
                usersFileField.setAccessible(true);
                Path nestedPath = dir.resolve("nested").resolve("deep").resolve("users.json");
                usersFileField.set(server, nestedPath);

                // Add user to trigger persistence
                server.addUser("PersistUser1");

                Method persist = WikiMediatorServer.class.getDeclaredMethod("persistUsers");
                persist.setAccessible(true);
                persist.invoke(server);

                assertTrue(Files.exists(nestedPath));
            } finally {
                server.shutdown();
                deleteDirectory(dir);
            }
        }

        @Test
        @DisplayName("persistUsers handles null parent path")
        void persistUsersNullParent() throws Exception {
            Path dir = Files.createTempDirectory("persist-nullparent");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);

            try {
                // Set usersFile to path with no parent
                Field usersFileField = WikiMediatorServer.class.getDeclaredField("usersFile");
                usersFileField.setAccessible(true);
                Path flatPath = Path.of("flat-users-test.json");
                usersFileField.set(server, flatPath);

                server.addUser("FlatUser1");

                Method persist = WikiMediatorServer.class.getDeclaredMethod("persistUsers");
                persist.setAccessible(true);
                persist.invoke(server);

                assertTrue(Files.exists(flatPath));
                Files.deleteIfExists(flatPath);
            } finally {
                server.shutdown();
                deleteDirectory(dir);
            }
        }

        @Test
        @DisplayName("persistUsers returns early when usersFile is null")
        void persistUsersNullFile() throws Exception {
            Path dir = Files.createTempDirectory("persist-nullfile");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);

            try {
                Field usersFileField = WikiMediatorServer.class.getDeclaredField("usersFile");
                usersFileField.setAccessible(true);
                usersFileField.set(server, null);

                Method persist = WikiMediatorServer.class.getDeclaredMethod("persistUsers");
                persist.setAccessible(true);

                // Should not throw
                persist.invoke(server);
            } finally {
                server.shutdown();
                deleteDirectory(dir);
            }
        }
    }

    // ==================== WikiMediatorServer loadUsers Tests ====================

    @Nested
    @DisplayName("WikiMediatorServer loadUsers Tests")
    class LoadUsersTests {

        @Test
        @DisplayName("loadUsers returns early when usersFile is null")
        void loadUsersNullFile() throws Exception {
            Path dir = Files.createTempDirectory("load-nullfile");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);

            try {
                Field usersFileField = WikiMediatorServer.class.getDeclaredField("usersFile");
                usersFileField.setAccessible(true);
                usersFileField.set(server, null);

                Method load = WikiMediatorServer.class.getDeclaredMethod("loadUsers");
                load.setAccessible(true);

                // Should not throw
                load.invoke(server);
            } finally {
                server.shutdown();
                deleteDirectory(dir);
            }
        }

        @Test
        @DisplayName("loadUsers returns early when file does not exist")
        void loadUsersFileNotExists() throws Exception {
            Path dir = Files.createTempDirectory("load-noexist");
            WikiMediator mediator = new WikiMediator(new FakeWikiClient(),
                    new FSFTBuffer<>(4, FSFTBuffer.DEFAULT_TIMEOUT),
                    Clock.systemUTC());
            int port = findFreePort();
            WikiMediatorServer server = new WikiMediatorServer(port, 1, dir, mediator);

            try {
                Field usersFileField = WikiMediatorServer.class.getDeclaredField("usersFile");
                usersFileField.setAccessible(true);
                usersFileField.set(server, dir.resolve("nonexistent.json"));

                Method load = WikiMediatorServer.class.getDeclaredMethod("loadUsers");
                load.setAccessible(true);

                // Should not throw
                load.invoke(server);
            } finally {
                server.shutdown();
                deleteDirectory(dir);
            }
        }
    }

    // ==================== WikiMediator Query Parser Tests ====================

    @Nested
    @DisplayName("WikiMediator Query Parser Tests")
    class QueryParserTests {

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
        @DisplayName("parseCondition throws when no tokens available")
        void parseConditionNoTokens() {
            // Query that ends prematurely after 'where'
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where"));
        }

        @Test
        @DisplayName("parseSimpleCondition throws when no field name")
        void parseSimpleConditionNoField() {
            // This is covered by the above test since parseCondition calls parseSimpleCondition
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where"));
        }

        @Test
        @DisplayName("parseSimpleCondition throws for missing 'is' keyword")
        void parseSimpleConditionMissingIs() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where title 'value'"));
        }

        @Test
        @DisplayName("parseSimpleCondition throws for missing value after 'is'")
        void parseSimpleConditionMissingValue() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where title is"));
        }

        @Test
        @DisplayName("parseString throws for non-quoted string")
        void parseStringUnquoted() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where title is value"));
        }

        @Test
        @DisplayName("Nested parentheses parsing")
        void nestedParentheses() throws InvalidQueryException {
            wiki.categoryMembers.put("c1", List.of("p1", "p2"));
            wiki.categoryMembers.put("c2", List.of("p2", "p3"));

            List<String> result = mediator.executeQuery(
                    "get page where (category is 'c1' and category is 'c2')");

            assertEquals(List.of("p2"), result);
        }

        @Test
        @DisplayName("Missing closing parenthesis throws")
        void missingClosingParen() {
            assertThrows(InvalidQueryException.class,
                    () -> mediator.executeQuery("get page where (title is 'x'"));
        }
    }

    // ==================== DefaultWikiClient JWikiAdapter Tests ====================

    @Nested
    @DisplayName("DefaultWikiClient JWikiAdapter Tests")
    class JWikiAdapterTests {

        @Test
        @DisplayName("getMostRecentEditor returns empty when revisions is null")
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
        @DisplayName("getMostRecentEditor returns empty when revisions is empty")
        void getMostRecentEditorEmptyRevisions() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.getRevisions(Mockito.anyString(), Mockito.anyInt(),
                            Mockito.anyBoolean(), Mockito.any(), Mockito.any()))
                    .thenReturn(new ArrayList<>());

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            String editor = client.getMostRecentEditor("page");

            assertEquals("", editor);
        }

        @Test
        @DisplayName("getPageText returns content from wiki")
        void getPageTextReturnsContent() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.getPageText("testPage")).thenReturn("page content");

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            String text = client.getPageText("testPage");

            assertEquals("page content", text);
        }

        @Test
        @DisplayName("getPageText returns empty string for null")
        void getPageTextReturnsEmptyForNull() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.getPageText("testPage")).thenReturn(null);

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            String text = client.getPageText("testPage");

            assertEquals("", text);
        }

        @Test
        @DisplayName("search delegates to wiki")
        void searchDelegates() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.search("term", 5))
                    .thenReturn(new ArrayList<>(List.of("r1", "r2")));

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            List<String> results = client.search("term", 5);

            assertEquals(List.of("r1", "r2"), results);
        }

        @Test
        @DisplayName("getCategoryMembers delegates to wiki")
        void getCategoryMembersDelegates() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.getCategoryMembers("cat"))
                    .thenReturn(new ArrayList<>(List.of("m1", "m2")));

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            List<String> members = client.getCategoryMembers("cat");

            assertEquals(List.of("m1", "m2"), members);
        }

        @Test
        @DisplayName("getCategories delegates to wiki")
        void getCategoriesDelegates() throws Exception {
            Wiki mockWiki = Mockito.mock(Wiki.class);
            Mockito.when(mockWiki.getCategoriesOnPage("page"))
                    .thenReturn(new ArrayList<>(List.of("c1", "c2")));

            DefaultWikiClient client = new DefaultWikiClient(mockWiki);
            List<String> cats = client.getCategories("page");

            assertEquals(List.of("c1", "c2"), cats);
        }
    }

    // ==================== Helper Methods ====================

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
            socket.setSoTimeout(10000);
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

    private void deleteDirectory(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        Files.walk(dir)
                .sorted(Comparator.reverseOrder())
                .forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
    }
}
