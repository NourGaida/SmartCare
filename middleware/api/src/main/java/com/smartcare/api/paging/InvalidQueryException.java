package com.smartcare.api.paging;

/** A list or export query the API refuses with HTTP 400 and the given error code. */
public class InvalidQueryException extends RuntimeException {

    private final String code;

    public InvalidQueryException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
