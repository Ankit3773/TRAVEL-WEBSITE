package com.travel.travelapp.support;

import com.travel.travelapp.entity.OtpChannel;
import com.travel.travelapp.exception.OtpDeliveryException;
import com.travel.travelapp.service.OtpSender;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Test OtpSender: remembers every code it was asked to send, and can be told to fail. */
public class CapturingOtpSender implements OtpSender {

    private final Map<String, String> lastCodeByDestination = new ConcurrentHashMap<>();
    private final List<String> destinations = new CopyOnWriteArrayList<>();
    private volatile boolean failNext;

    @Override
    public void send(OtpChannel channel, String destination, String code, Duration validFor) {
        if (failNext) {
            failNext = false;
            throw new OtpDeliveryException();
        }
        lastCodeByDestination.put(destination, code);
        destinations.add(destination);
    }

    public String lastCodeFor(String destination) {
        return lastCodeByDestination.get(destination);
    }

    public int sentCount(String destination) {
        return (int) destinations.stream().filter(destination::equals).count();
    }

    public void failNextSend() {
        failNext = true;
    }
}
