package io.github.kigsmtua.milau.core.json;

import java.io.Serial;

/** Thrown by a {@link JsonMapper} that cannot write a value or read a document. */
public final class JsonMapperException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what could not be mapped
     * @param cause the JSON library's error
     */
    public JsonMapperException(String message, Throwable cause) {
        super(message, cause);
    }
}
