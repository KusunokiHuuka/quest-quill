package dev.questquill.core.engine;

import java.util.List;
import java.util.Optional;

/** The inference server could not be started or reached, or returned an error. */
public class BackendException extends RuntimeException {
    private final Problem problem;
    private final List<Object> args;

    public BackendException(String message) {
        this(Problem.OTHER, message, null);
    }

    public BackendException(String message, Throwable cause) {
        this(Problem.OTHER, message, cause);
    }

    /** @param args for the problem's message, see {@link Problem} */
    public BackendException(Problem problem, String message, Throwable cause, Object... args) {
        super(message, cause);
        this.problem = problem;
        this.args = List.of(args);
    }

    public Problem problem() {
        return problem;
    }

    public Object[] args() {
        return args.toArray();
    }

    /** The first exception in the chain of causes that says what the problem is. */
    public static Optional<BackendException> known(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof BackendException b && b.problem != Problem.OTHER) {
                return Optional.of(b);
            }
        }
        return Optional.empty();
    }
}
