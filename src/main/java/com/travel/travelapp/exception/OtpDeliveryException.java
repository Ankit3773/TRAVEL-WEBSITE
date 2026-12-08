package com.travel.travelapp.exception;

/** The login code could not be sent. Mapped to 503 with a generic message. */
public class OtpDeliveryException extends RuntimeException {

    public static final String MESSAGE = "Couldn't send code, try again";

    public OtpDeliveryException() {
        super(MESSAGE);
    }

    public OtpDeliveryException(Throwable cause) {
        super(MESSAGE, cause);
    }
}
