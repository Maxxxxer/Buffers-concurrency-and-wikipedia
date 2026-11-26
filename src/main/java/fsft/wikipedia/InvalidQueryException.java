package fsft.wikipedia;

/**
 * Exception thrown when a structured query cannot be parsed.
 */
public class InvalidQueryException extends Exception {

    /**
     * Create a new InvalidQueryException with the given message.
     *
     * @param message the error message
     */
    public InvalidQueryException(String message) {
        super(message);
    }

    /**
     * Create a new InvalidQueryException with the given message and cause.
     *
     * @param message the error message
     * @param cause the underlying cause
     */
    public InvalidQueryException(String message, Throwable cause) {
        super(message, cause);
    }
}
