package com.travel.travelapp.exception;

/** The trip is past its booking cutoff. 400 with code BOOKING_CLOSED so the UI can close the seat page. */
public class BookingClosedException extends BadRequestException {

    public static final String CODE = "BOOKING_CLOSED";

    public BookingClosedException(String message) {
        super(message);
    }
}
