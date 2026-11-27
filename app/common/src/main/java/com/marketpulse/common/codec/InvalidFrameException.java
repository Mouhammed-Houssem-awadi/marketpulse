package com.marketpulse.common.codec;

/** Trame UDP mal formée (nombre de champs, nombres invalides, taille, symbole...). */
public class InvalidFrameException extends RuntimeException {
    public InvalidFrameException(String message) {
        super(message);
    }

    public InvalidFrameException(String message, Throwable cause) {
        super(message, cause);
    }
}
