package fsft.wikipedia;

import io.github.fastily.jwiki.core.Wiki;
import io.github.fastily.jwiki.dwrap.Revision;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Default implementation of WikiClient that delegates to JWiki or another WikiClient.
 */
public class DefaultWikiClient implements WikiClient {

    private final WikiClient delegate;

    /**
     * Create a DefaultWikiClient using the default English Wikipedia.
     */
    public DefaultWikiClient() {
        this(new Wiki.Builder().withDomain("en.wikipedia.org").build());
    }

    /**
     * Create a DefaultWikiClient wrapping another WikiClient.
     *
     * @param delegate the WikiClient to delegate to
     * @throws NullPointerException if delegate is null
     */
    public DefaultWikiClient(WikiClient delegate) {
        this.delegate = Objects.requireNonNull(delegate);
    }

    /**
     * Create a DefaultWikiClient wrapping a JWiki Wiki instance.
     *
     * @param wiki the JWiki Wiki instance
     */
    public DefaultWikiClient(Wiki wiki) {
        this.delegate = new JWikiAdapter(wiki);
    }

    @Override
    public List<String> search(String term, int limit) {
        try {
            List<String> result = delegate.search(term, limit);
            return result != null ? result : new ArrayList<>();
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    @Override
    public String getPageText(String title) {
        try {
            String result = delegate.getPageText(title);
            return result != null ? result : "";
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    public List<String> getCategoryMembers(String category) {
        try {
            List<String> result = delegate.getCategoryMembers(category);
            return result != null ? result : new ArrayList<>();
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    @Override
    public List<String> getCategories(String title) {
        try {
            List<String> result = delegate.getCategories(title);
            return result != null ? result : new ArrayList<>();
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    @Override
    public String getMostRecentEditor(String title) {
        try {
            String result = delegate.getMostRecentEditor(title);
            return result != null ? result : "";
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Adapter class that wraps JWiki's Wiki class to implement WikiClient.
     */
    private static class JWikiAdapter implements WikiClient {
        private final Wiki wiki;

        JWikiAdapter(Wiki wiki) {
            this.wiki = wiki;
        }

        @Override
        public List<String> search(String term, int limit) {
            return new ArrayList<>(wiki.search(term, limit));
        }

        @Override
        public String getPageText(String title) {
            String text = wiki.getPageText(title);
            return text != null ? text : "";
        }

        @Override
        public List<String> getCategoryMembers(String category) {
            return new ArrayList<>(wiki.getCategoryMembers(category));
        }

        @Override
        public List<String> getCategories(String title) {
            return new ArrayList<>(wiki.getCategoriesOnPage(title));
        }

        @Override
        public String getMostRecentEditor(String title) {
            List<Revision> revisions = wiki.getRevisions(title, 1, false, null, null);
            if (revisions != null && !revisions.isEmpty()) {
                return revisions.get(0).user;
            }
            return "";
        }
    }
}
