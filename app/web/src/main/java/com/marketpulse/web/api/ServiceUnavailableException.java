package com.marketpulse.web.api;

/** vm-compute (RMI) injoignable : renvoyé au navigateur en HTTP 503. */
public class ServiceUnavailableException extends RuntimeException {
    public ServiceUnavailableException(String message) {
        super(message);
    }
}
