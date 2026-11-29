package com.taskflow.ai.governance;

import org.springframework.http.HttpStatus;

/**
 * An approval decision that cannot be made: not found (or another user's, 404), expired (410) or already decided
 * (409).
 */
public class ConfirmationException extends RuntimeException {

    private final HttpStatus status;

    private ConfirmationException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public static ConfirmationException notFound() {
        return new ConfirmationException(HttpStatus.NOT_FOUND, "There are no prepared changes with this id.");
    }

    public static ConfirmationException expired() {
        return new ConfirmationException(HttpStatus.GONE,
                "These changes were not approved in time and have expired. Ask the assistant again.");
    }

    public static ConfirmationException alreadyDecided() {
        return new ConfirmationException(HttpStatus.CONFLICT, "These changes were already approved or rejected.");
    }

    public HttpStatus status() {
        return status;
    }
}
