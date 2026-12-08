package com.travel.travelapp.exception;

/** Mapped to 410: the endpoint was retired on purpose and will not come back. */
public class GoneException extends RuntimeException {

    public GoneException(String message) {
        super(message);
    }
}
