package fsft.wikipedia;

import java.util.List;

/**
 * Interface for Wikipedia client operations.
 */
public interface WikiClient {
    
    /**
     * Search Wikipedia for pages matching the given term.
     *
     * @param term the search term
     * @param limit maximum number of results to return
     * @return list of page titles matching the search
     */
    List<String> search(String term, int limit);
    
    /**
     * Get the text content of a Wikipedia page.
     *
     * @param title the page title
     * @return the page text, or empty string if not found
     */
    String getPageText(String title);
    
    /**
     * Get members of a Wikipedia category.
     *
     * @param category the category name
     * @return list of page titles in the category
     */
    List<String> getCategoryMembers(String category);
    
    /**
     * Get categories that a page belongs to.
     *
     * @param title the page title
     * @return list of category names
     */
    List<String> getCategories(String title);
    
    /**
     * Get the most recent editor of a page.
     *
     * @param title the page title
     * @return the username of the most recent editor
     */
    String getMostRecentEditor(String title);
}
