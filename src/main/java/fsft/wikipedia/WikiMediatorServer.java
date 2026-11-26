package fsft.wikipedia;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import cryptography.AccessToken;
import cryptography.AESCipher;
import cryptography.BlowfishCipher;
import fsft.fsftbuffer.FSFTBuffer;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/**
 * WikiMediatorServer provides a network server that wraps a WikiMediator instance.
 * Clients connect via sockets and send JSON-formatted requests.
 *
 * <p>Thread Safety: This class is thread-safe.</p>
 */
public class WikiMediatorServer {

    private static final String AES_KEY = "The sky above the port was the color of television, tuned to a dead channel.";
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_.][a-zA-Z0-9]{4,15}$");

    private final int port;
    private final int concurrencyLevel;
    private final WikiMediator mediator;
    private final AESCipher cipher;
    private final Gson gson;

    private final Map<String, String> users; // username -> hashed access token
    private final Map<String, String> sessions; // session key -> username

    private Path usersFile; // for persistence

    private ServerSocket serverSocket;
    private ExecutorService executor;
    private volatile boolean running;

    // ========== Constructors ==========

    /**
     * Create and start a server with default WikiMediator and data directory.
     *
     * @param port             the port number to bind the server to (0 for auto-assign)
     * @param concurrencyLevel the number of concurrent requests the server can handle
     * @throws IllegalArgumentException if concurrencyLevel <= 0
     * @throws RuntimeException if the port is already bound
     */
    public WikiMediatorServer(int port, int concurrencyLevel) {
        this(port, concurrencyLevel, Path.of("wiki-data"), new WikiMediator());
    }

    /**
     * Create and start a server with the specified configuration.
     *
     * @param port             the port number to bind the server to (0 for auto-assign)
     * @param concurrencyLevel the number of concurrent requests the server can handle
     * @param dataDir          directory for persisting user data
     * @param mediator         the WikiMediator instance to use
     * @throws IllegalArgumentException if concurrencyLevel <= 0
     * @throws RuntimeException if the port is already bound
     */
    public WikiMediatorServer(int port, int concurrencyLevel, Path dataDir, WikiMediator mediator) {
        if (concurrencyLevel <= 0) {
            throw new IllegalArgumentException("Concurrency level must be positive");
        }

        this.port = port;
        this.concurrencyLevel = concurrencyLevel;
        this.mediator = mediator;
        this.cipher = new AESCipher(AES_KEY);
        this.gson = new Gson();
        this.users = new ConcurrentHashMap<>();
        this.sessions = new ConcurrentHashMap<>();
        this.running = false;

        if (dataDir != null) {
            this.usersFile = dataDir.resolve("users.json");
            loadUsers();
        } else {
            this.usersFile = null;
        }

        start();
    }

    // ========== Server Lifecycle ==========

    /**
     * Start the server and begin accepting client connections.
     * @throws RuntimeException if the port is already bound
     */
    private void start() {
        if (running) {
            return;
        }

        try {
            serverSocket = new ServerSocket(port);
            serverSocket.setSoTimeout(1000);
            executor = Executors.newFixedThreadPool(concurrencyLevel);
            running = true;

            Thread serverThread = new Thread(() -> {
                while (running) {
                    try {
                        Socket clientSocket = serverSocket.accept();
                        executor.submit(() -> handleClient(clientSocket));
                    } catch (SocketTimeoutException e) {
                        // Timeout, check if still running
                    } catch (IOException e) {
                        if (running) {
                            // Ignore
                        }
                    }
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

        } catch (IOException e) {
            throw new RuntimeException("Failed to start server on port " + port, e);
        }
    }

    /**
     * Shutdown the server gracefully.
     */
    public void shutdown() {
        running = false;
        persistUsers();
        sessions.clear();

        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
            }
        }

        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException e) {
                // Ignore
            }
        }
    }

    // ========== User Management ==========

    /**
     * Add a new user to the server.
     *
     * @param userName the username; must be 6-17 characters, start with a letter,
     *                 second char is letter/digit/underscore/dot, rest are letters/digits
     * @return an access token for the user if successful, null otherwise
     */
    public String addUser(String userName) {
        if (userName == null || userName.length() < 6 || userName.length() > 17) {
            return null;
        }

        if (!USERNAME_PATTERN.matcher(userName).matches()) {
            return null;
        }

        if (users.containsKey(userName)) {
            return null;
        }

        String accessToken = AccessToken.getAccessToken();
        String hashedToken = BlowfishCipher.hashPassword(accessToken, BlowfishCipher.gensalt());
        users.put(userName, hashedToken);
        persistUsers();

        return accessToken;
    }

    /**
     * Find user by access token.
     * @param token the access token
     * @return the username if found, null otherwise
     */
    String findUserByToken(String token) {
        if (token == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : users.entrySet()) {
            if (BlowfishCipher.verifyPassword(token, entry.getValue())) {
                return entry.getKey();
            }
        }
        return null;
    }

    // ========== Client Handling ==========

    /**
     * Handle a client connection.
     */
    void handleClient(Socket socket) {
        try (
                BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                PrintWriter out = new PrintWriter(socket.getOutputStream(), true)
        ) {
            String line;
            while ((line = in.readLine()) != null && running) {
                String decrypted = cipher.decrypt(line);
                if (decrypted == null) {
                    out.println(cipher.encrypt(failure(null, "Decryption failed")));
                    continue;
                }

                String response = processRequest(decrypted);
                String encrypted = cipher.encrypt(response);
                out.println(encrypted);
            }
        } catch (IOException e) {
            // Ignore
        } finally {
            try {
                socket.close();
            } catch (IOException e) {
                // Ignore
            }
        }
    }

    /**
     * Process a JSON request and return a JSON response.
     * Package-private for testing.
     */
    String processRequest(String jsonRequest) {
        if (jsonRequest == null) {
            return failure(null, "Null request");
        }

        try {
            JsonElement element = JsonParser.parseString(jsonRequest);
            if (element == null || !element.isJsonObject()) {
                return failure(null, "Invalid JSON");
            }
            JsonObject request = element.getAsJsonObject();
            if (request == null) {
                return failure(null, "Invalid JSON object");
            }

            String type = request.has("type") ? request.get("type").getAsString() : null;
            String id = request.has("id") ? request.get("id").getAsString() : null;

            if (type == null) {
                return failure(id, "Missing request type");
            }

            // Handle session initiation
            if ("initiate_session".equals(type)) {
                return handleInitiateSession(request, id);
            }

            // All other requests require a valid session key
            String sessionKey = request.has("session_key") ? request.get("session_key").getAsString() : null;
            if (sessionKey == null || !sessions.containsKey(sessionKey)) {
                return failure(id, "Invalid or missing session key");
            }

            // Handle request with optional timeout
            int timeout = -1;
            if (request.has("timeout")) {
                try {
                    timeout = Integer.parseInt(request.get("timeout").getAsString());
                } catch (NumberFormatException e) {
                    return failure(id, "Invalid timeout value");
                }
            }

            if (timeout >= 0) {
                return executeWithTimeout(() -> handleRequest(type, request, id, sessionKey), timeout, id);
            } else {
                return handleRequest(type, request, id, sessionKey);
            }

        } catch (Exception e) {
            return failure(null, "Invalid request: " + e.getMessage());
        }
    }

    /**
     * Execute a request with a timeout.
     */
    private String executeWithTimeout(Callable<String> task, int timeoutSeconds, String id) {
        ExecutorService timeoutExecutor = Executors.newSingleThreadExecutor();
        Future<String> future = timeoutExecutor.submit(task);

        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return failure(id, "Operation timed out");
        } catch (Exception e) {
            return failure(id, "Execution error: " + e.getMessage());
        } finally {
            timeoutExecutor.shutdownNow();
        }
    }

    /**
     * Handle session initiation request.
     */
    private String handleInitiateSession(JsonObject request, String id) {
        String accessToken = request.has("access_token") ? request.get("access_token").getAsString() : null;

        if (accessToken == null) {
            return failure(id, "Authentication failed");
        }

        // Verify access token
        String matchedUser = findUserByToken(accessToken);

        if (matchedUser == null) {
            return failure(id, "Authentication failed");
        }

        // Create session
        String sessionKey = AccessToken.getSessionToken();
        sessions.put(sessionKey, matchedUser);

        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("session_key", sessionKey);
        return success(id, extras);
    }

    /**
     * Handle a Wikipedia request.
     */
    private String handleRequest(String type, JsonObject request, String id, String sessionKey) {
        try {
            switch (type) {
                case "search": {
                    if (!request.has("searchTerm")) {
                        return failure(id, "Missing searchTerm");
                    }
                    String searchTerm = request.get("searchTerm").getAsString();
                    int limit;
                    try {
                        limit = Integer.parseInt(request.get("limit").getAsString());
                    } catch (Exception e) {
                        return failure(id, "Invalid limit value");
                    }
                    List<String> results = mediator.search(searchTerm, limit);
                    Map<String, Object> extras = new LinkedHashMap<>();
                    extras.put("response", results);
                    extras.put("session_key", sessionKey);
                    return success(id, extras);
                }

                case "getPage": {
                    if (!request.has("pageTitle")) {
                        return failure(id, "Missing pageTitle");
                    }
                    String pageTitle = request.get("pageTitle").getAsString();
                    String content = mediator.getPage(pageTitle);
                    Map<String, Object> extras = new LinkedHashMap<>();
                    extras.put("response", content);
                    extras.put("session_key", sessionKey);
                    return success(id, extras);
                }

                case "zeitgeist": {
                    int duration;
                    int limit;
                    try {
                        duration = Integer.parseInt(request.get("duration").getAsString());
                        limit = Integer.parseInt(request.get("limit").getAsString());
                        if (duration < 0) {
                            return failure(id, "Negative duration");
                        }
                    } catch (Exception e) {
                        return failure(id, "Invalid duration or limit");
                    }
                    List<String> results = mediator.zeitgeist(Duration.ofSeconds(duration), limit);
                    Map<String, Object> extras = new LinkedHashMap<>();
                    extras.put("response", results);
                    extras.put("session_key", sessionKey);
                    return success(id, extras);
                }

                case "peakLoad": {
                    int duration;
                    try {
                        duration = Integer.parseInt(request.get("duration").getAsString());
                    } catch (Exception e) {
                        return failure(id, "Invalid duration");
                    }
                    int peakLoad = mediator.peakLoad(Duration.ofSeconds(duration));
                    Map<String, Object> extras = new LinkedHashMap<>();
                    extras.put("response", peakLoad);
                    extras.put("session_key", sessionKey);
                    return success(id, extras);
                }

                case "query": {
                    if (!request.has("query")) {
                        return failure(id, "Missing query field");
                    }
                    String query = request.get("query").getAsString();
                    try {
                        List<String> results = mediator.executeQuery(query);
                        Map<String, Object> extras = new LinkedHashMap<>();
                        extras.put("response", results);
                        extras.put("session_key", sessionKey);
                        return success(id, extras);
                    } catch (InvalidQueryException e) {
                        return failure(id, "Invalid query: " + e.getMessage());
                    }
                }

                default:
                    return failure(id, "Unknown request type: " + type);
            }
        } catch (Exception e) {
            return failure(id, "Error processing request: " + e.getMessage());
        }
    }

    // ========== Response Helpers ==========

    /**
     * Create a success response.
     */
    String success(String id, Map<String, Object> extras) {
        JsonObject response = new JsonObject();
        response.addProperty("status", "success");
        if (id != null) {
            response.addProperty("id", id);
        }
        if (extras != null) {
            for (Map.Entry<String, Object> entry : extras.entrySet()) {
                response.add(entry.getKey(), gson.toJsonTree(entry.getValue()));
            }
        }
        return gson.toJson(response);
    }

    /**
     * Create a failure response.
     */
    String failure(String id, String message) {
        JsonObject response = new JsonObject();
        response.addProperty("status", "failed");
        if (id != null) {
            response.addProperty("id", id);
        }
        if (message != null) {
            response.addProperty("error", message);
        }
        return gson.toJson(response);
    }

    // ========== Persistence ==========

    /**
     * Save user data to disk.
     */
    void persistUsers() {
        if (usersFile == null) {
            return;
        }
        try {
            Path parent = usersFile.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            try (Writer writer = Files.newBufferedWriter(usersFile)) {
                gson.toJson(users, writer);
            }
        } catch (IOException e) {
            // Ignore
        }
    }

    /**
     * Load user data from disk.
     */
    private void loadUsers() {
        if (usersFile == null || !Files.exists(usersFile)) {
            return;
        }

        try (Reader reader = Files.newBufferedReader(usersFile)) {
            @SuppressWarnings("unchecked")
            Map<String, String> loaded = gson.fromJson(reader, Map.class);
            if (loaded != null) {
                users.putAll(loaded);
            }
        } catch (IOException e) {
            // Ignore
        }
    }
}
