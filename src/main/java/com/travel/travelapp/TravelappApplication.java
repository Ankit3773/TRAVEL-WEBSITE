package com.travel.travelapp;

import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class TravelappApplication {

	static {
		// All trip dates/times (seed data, admin input) are entered as IST wall-clock
		// values with no zone info. The server itself may run in UTC (as on EC2), so
		// LocalDate.now()/LocalTime.now() must be pinned to IST or date/time filtering
		// (e.g. "hide already-departed trips") drifts by up to 5.5 hours and can hide
		// every trip.
		TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));
	}

	public static void main(String[] args) {
		SpringApplication.run(TravelappApplication.class, args);
	}

}
