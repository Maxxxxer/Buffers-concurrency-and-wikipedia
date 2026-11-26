package fsft.wikipedia;

import com.google.gson.Gson;
import fsft.fsftbuffer.Bufferable;
import fsft.fsftbuffer.FSFTBuffer;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * WikiMediator provides a mediator service for Wikipedia that caches pages
 * and collects statistics about requests.
 *
 * <p>Thread Safety: This class is thread-safe.</p>
 */
public class WikiMediator {

    private final WikiClient wiki;
    private final FSFTBuffer<WikiPage> cache;
    private final List<Long> requestTimestamps;
    private final List<TermRequest> termRequests;
    private final Gson gson;
    private final Clock clock;
    private Path statsFile;

    /**
     * Wrapper class to make Wikipedia page content Bufferable.
     */
    private static class WikiPage implements Bufferable {
        private final String title;
        private final String content;

        WikiPage(String title, String content) {
            this.title = title;
            this.content = content;
        }

        @Override
        public String id() {
            return title;
        }

        public String getContent() {
            return content;
        }
    }

    /**
     * Class to track a term request with its timestamp.
     */
    private static class TermRequest {
        final String term;
        final long timestampMillis;

        TermRequest(String term, long timestampMillis) {
            this.term = term;
            this.timestampMillis = timestampMillis;
        }
    }

    /**
     * Data class for persisting statistics to disk.
     */
    private static class PersistentData {
        List<Long> timestamps = new ArrayList<>();
        List<String> terms = new ArrayList<>();
        List<Long> termTimestamps = new ArrayList<>();
    }

    // ========== Constructors ==========

    /**
     * Creates a new WikiMediator with default settings.
     */
    public WikiMediator() {
        this.wiki = new DefaultWikiClient();
        this.cache = new FSFTBuffer<>(256, Duration.ofSeconds(300));
        this.clock = Clock.systemUTC();
        this.requestTimestamps = new CopyOnWriteArrayList<>();
        this.termRequests = new CopyOnWriteArrayList<>();
        this.gson = new Gson();
        this.statsFile = null;
    }

    /**
     * Creates a new WikiMediator with specified WikiClient, cache, and clock.
     */
    public WikiMediator(WikiClient wiki, FSFTBuffer<WikiPage> cache, Clock clock) {
        this.wiki = wiki;
        this.cache = cache;
        this.clock = clock;
        this.requestTimestamps = new CopyOnWriteArrayList<>();
        this.termRequests = new CopyOnWriteArrayList<>();
        this.gson = new Gson();
        this.statsFile = null;
    }

    /**
     * Creates a new WikiMediator with specified WikiClient, cache, clock, and stats file.
     */
    public WikiMediator(WikiClient wiki, FSFTBuffer<WikiPage> cache, Clock clock, Path statsFile) {
        this.wiki = wiki;
        this.cache = cache;
        this.clock = clock;
        this.requestTimestamps = new CopyOnWriteArrayList<>();
        this.termRequests = new CopyOnWriteArrayList<>();
        this.gson = new Gson();
        this.statsFile = statsFile;
        loadStats();
    }

    // ========== Basic Operations ==========

    /**
     * Search Wikipedia for pages matching the given search term.
     */
    public List<String> search(String searchTerm, int limit) {
        recordRequest();
        recordSearchTerm(searchTerm);
        persistStats();

        try {
            List<String> results = wiki.search(searchTerm, limit);
            return results != null ? results : new ArrayList<>();
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    /**
     * Get the text content of a Wikipedia page. Results are cached.
     */
    public String getPage(String pageTitle) {
        recordRequest();
        recordSearchTerm(pageTitle);
        persistStats();

        // Try cache first
        WikiPage cached = cache.get(pageTitle);
        if (cached != null) {
            return cached.getContent();
        }

        // Fetch from Wikipedia
        try {
            String content = wiki.getPageText(pageTitle);
            if (content == null) {
                content = "";
            }
            cache.put(new WikiPage(pageTitle, content));
            return content;
        } catch (Exception e) {
            // Cache empty string on failure
            cache.put(new WikiPage(pageTitle, ""));
            return "";
        }
    }

    /**
     * Get the most common search terms within the time window.
     */
    public List<String> zeitgeist(Duration duration, int limit) {
        recordRequest();
        persistStats();

        long cutoffMillis = clock.millis() - duration.toMillis();

        Map<String, Long> termCounts = termRequests.stream()
                .filter(tr -> tr.timestampMillis > cutoffMillis)
                .collect(Collectors.groupingBy(tr -> tr.term, Collectors.counting()));

        return termCounts.entrySet().stream()
                .sorted((e1, e2) -> e2.getValue().compareTo(e1.getValue()))
                .limit(limit)
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());
    }

    /**
     * Get the maximum number of requests in any time window of the specified length.
     */
    public int peakLoad(Duration duration) {
        recordRequest();
        persistStats();

        if (requestTimestamps.isEmpty()) {
            return 1;
        }

        List<Long> sorted = new ArrayList<>(requestTimestamps);
        Collections.sort(sorted);

        long durationMillis = duration.toMillis();
        int maxLoad = 0;

        for (int i = 0; i < sorted.size(); i++) {
            long windowStart = sorted.get(i);
            long windowEnd = windowStart + durationMillis;

            int count = 0;
            for (int j = i; j < sorted.size(); j++) {
                if (sorted.get(j) <= windowEnd) {
                    count++;
                } else {
                    break;
                }
            }
            maxLoad = Math.max(maxLoad, count);
        }

        return maxLoad;
    }

    // ========== Task 5: Structured Query ==========

    /**
     * Execute a structured query.
     *
     * Grammar:
     *   query     := 'get' item ('where' condition)? sorting?
     *   item      := 'page' | 'author' | 'category'
     *   condition := simple | '(' condition (('and'|'or') condition)* ')'
     *   simple    := ('title'|'category'|'author') 'is' STRING
     *   sorting   := 'asc' | 'desc'
     *   STRING    := '\'' (char | '\'\'')* '\''
     *
     * @param query the query string
     * @return list of results
     * @throws InvalidQueryException if the query is malformed
     */
    public List<String> executeQuery(String query) throws InvalidQueryException {
        QueryParser parser = new QueryParser(query, wiki);
        return parser.execute();
    }

    // ========== Query Parser ==========

    private static class QueryParser {
        private final String[] tokens;
        private int pos = 0;
        private final WikiClient wiki;

        QueryParser(String query, WikiClient wiki) {
            this.wiki = wiki;
            // Tokenize: split but preserve quoted strings
            List<String> tokenList = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            boolean inQuote = false;

            for (int i = 0; i < query.length(); i++) {
                char c = query.charAt(i);
                if (c == '\'' && !inQuote) {
                    inQuote = true;
                    current.append(c);
                } else if (c == '\'' && inQuote) {
                    current.append(c);
                    if (i + 1 < query.length() && query.charAt(i + 1) == '\'') {
                        // Escaped quote
                        current.append('\'');
                        i++;
                    } else {
                        inQuote = false;
                    }
                } else if (Character.isWhitespace(c) && !inQuote) {
                    if (current.length() > 0) {
                        tokenList.add(current.toString());
                        current = new StringBuilder();
                    }
                } else if ((c == '(' || c == ')') && !inQuote) {
                    if (current.length() > 0) {
                        tokenList.add(current.toString());
                        current = new StringBuilder();
                    }
                    tokenList.add(String.valueOf(c));
                } else {
                    current.append(c);
                }
            }
            if (current.length() > 0) {
                tokenList.add(current.toString());
            }
            this.tokens = tokenList.toArray(new String[0]);
        }

        List<String> execute() throws InvalidQueryException {
            if (!hasNext() || !peek().equalsIgnoreCase("get")) {
                throw new InvalidQueryException("Query must start with 'get'");
            }
            advance(); // consume 'get'

            if (!hasNext()) {
                throw new InvalidQueryException("Expected item type after 'get'");
            }
            String item = advance().toLowerCase();
            if (!item.equals("page") && !item.equals("author") && !item.equals("category")) {
                throw new InvalidQueryException("Unknown item type: " + item);
            }

            Condition condition = null;
            String sorting = null;

            // Check for 'where' or sorting
            while (hasNext()) {
                String next = peek().toLowerCase();
                if (next.equals("where")) {
                    advance(); // consume 'where'
                    condition = parseCondition();
                } else if (next.equals("asc") || next.equals("desc")) {
                    sorting = advance().toLowerCase();
                } else {
                    throw new InvalidQueryException("Unexpected token: " + next);
                }
            }

            // Evaluate
            List<String> results;
            if (condition == null) {
                results = new ArrayList<>();
            } else {
                results = evaluateQuery(item, condition);
            }

            // Sort if requested
            if (sorting != null) {
                if (sorting.equals("asc")) {
                    Collections.sort(results);
                } else {
                    results.sort(Collections.reverseOrder());
                }
            }

            return results;
        }

        private Condition parseCondition() throws InvalidQueryException {
            if (!hasNext()) {
                throw new InvalidQueryException("Expected condition");
            }

            if (peek().equals("(")) {
                advance(); // consume '('
                Condition left = parseCondition();

                while (hasNext() && !peek().equals(")")) {
                    String op = advance().toLowerCase();
                    if (!op.equals("and") && !op.equals("or")) {
                        throw new InvalidQueryException("Expected 'and' or 'or', got: " + op);
                    }
                    Condition right = parseCondition();
                    left = new CompoundCondition(left, right, op);
                }

                if (!hasNext() || !peek().equals(")")) {
                    throw new InvalidQueryException("Expected ')'");
                }
                advance(); // consume ')'
                return left;
            } else {
                return parseSimpleCondition();
            }
        }

        private SimpleCondition parseSimpleCondition() throws InvalidQueryException {
            if (!hasNext()) {
                throw new InvalidQueryException("Expected field name");
            }
            String field = advance().toLowerCase();
            if (!field.equals("title") && !field.equals("category") && !field.equals("author")) {
                throw new InvalidQueryException("Unknown field: " + field);
            }

            if (!hasNext() || !peek().equalsIgnoreCase("is")) {
                throw new InvalidQueryException("Expected 'is'");
            }
            advance(); // consume 'is'

            if (!hasNext()) {
                throw new InvalidQueryException("Expected string value");
            }
            String value = parseString(advance());
            return new SimpleCondition(field, value);
        }

        private String parseString(String token) throws InvalidQueryException {
            if (!token.startsWith("'") || !token.endsWith("'")) {
                throw new InvalidQueryException("String must be quoted: " + token);
            }
            // Remove outer quotes and unescape inner quotes
            String inner = token.substring(1, token.length() - 1);
            return inner.replace("''", "'");
        }

        private List<String> evaluateQuery(String item, Condition condition) {
            List<String> pages = condition.evaluate(wiki);

            switch (item) {
                case "page":
                    return new ArrayList<>(pages);
                case "category":
                    Set<String> categories = new LinkedHashSet<>();
                    for (String page : pages) {
                        categories.addAll(wiki.getCategories(page));
                    }
                    return new ArrayList<>(categories);
                case "author":
                    Set<String> authors = new LinkedHashSet<>();
                    for (String page : pages) {
                        String text = wiki.getPageText(page);
                        if (text != null && !text.isEmpty()) {
                            String author = wiki.getMostRecentEditor(page);
                            if (author != null && !author.isEmpty()) {
                                authors.add(author);
                            }
                        }
                    }
                    return new ArrayList<>(authors);
                default:
                    return new ArrayList<>();
            }
        }

        private boolean hasNext() {
            return pos < tokens.length;
        }

        private String peek() {
            return tokens[pos];
        }

        private String advance() {
            return tokens[pos++];
        }
    }

    // ========== Condition Interface and Implementations ==========

    private interface Condition {
        List<String> evaluate(WikiClient wiki);
    }

    /**
     * Simple condition: field is 'value'
     */
    static class SimpleCondition implements Condition {
        private final String field;
        private final String value;

        SimpleCondition(String field, String value) {
            this.field = field;
            this.value = value;
        }

        @Override
        public List<String> evaluate(WikiClient wiki) {
            switch (field) {
                case "title":
                    return new ArrayList<>(Collections.singletonList(value));
                case "category":
                    List<String> members = wiki.getCategoryMembers(value);
                    return members != null ? new ArrayList<>(members) : new ArrayList<>();
                case "author":
                    // Author condition can't directly return pages
                    return new ArrayList<>();
                default:
                    return new ArrayList<>();
            }
        }
    }

    /**
     * Compound condition: left AND/OR right
     */
    private static class CompoundCondition implements Condition {
        private final Condition left;
        private final Condition right;
        private final String operator;

        CompoundCondition(Condition left, Condition right, String operator) {
            this.left = left;
            this.right = right;
            this.operator = operator;
        }

        @Override
        public List<String> evaluate(WikiClient wiki) {
            Set<String> leftResult = new LinkedHashSet<>(left.evaluate(wiki));
            Set<String> rightResult = new LinkedHashSet<>(right.evaluate(wiki));

            if (operator.equals("and")) {
                leftResult.retainAll(rightResult);
                return new ArrayList<>(leftResult);
            } else if (operator.equals("or")) {
                leftResult.addAll(rightResult);
                return new ArrayList<>(leftResult);
            }
            return new ArrayList<>();
        }
    }

    // ========== Persistence ==========

    private void loadStats() {
        if (statsFile == null || !Files.exists(statsFile)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(statsFile)) {
            PersistentData data = gson.fromJson(reader, PersistentData.class);
            if (data != null) {
                if (data.timestamps != null) {
                    requestTimestamps.addAll(data.timestamps);
                }
                if (data.terms != null && data.termTimestamps != null) {
                    for (int i = 0; i < Math.min(data.terms.size(), data.termTimestamps.size()); i++) {
                        termRequests.add(new TermRequest(data.terms.get(i), data.termTimestamps.get(i)));
                    }
                }
            }
        } catch (Exception e) {
            // Ignore load errors
        }
    }

    private synchronized void persistStats() {
        if (statsFile == null) {
            return;
        }
        try {
            Path parent = statsFile.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }

            PersistentData data = new PersistentData();
            data.timestamps = new ArrayList<>(requestTimestamps);
            data.terms = termRequests.stream().map(tr -> tr.term).collect(Collectors.toList());
            data.termTimestamps = termRequests.stream().map(tr -> tr.timestampMillis).collect(Collectors.toList());

            try (Writer writer = Files.newBufferedWriter(statsFile)) {
                gson.toJson(data, writer);
            }
        } catch (Exception e) {
            // Ignore persist errors
        }
    }

    private void recordRequest() {
        requestTimestamps.add(clock.millis());
    }

    private void recordSearchTerm(String term) {
        termRequests.add(new TermRequest(term, clock.millis()));
    }

    /**
     * Save statistics data to disk (public API for server shutdown).
     */
    public void saveData() {
        persistStats();
    }
}
