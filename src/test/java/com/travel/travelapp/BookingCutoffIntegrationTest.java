package com.travel.travelapp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.travelapp.entity.AppUser;
import com.travel.travelapp.entity.Booking;
import com.travel.travelapp.entity.Bus;
import com.travel.travelapp.entity.BusType;
import com.travel.travelapp.entity.PaymentMode;
import com.travel.travelapp.entity.Route;
import com.travel.travelapp.entity.Seat;
import com.travel.travelapp.entity.TripSchedule;
import com.travel.travelapp.entity.UserRole;
import com.travel.travelapp.repository.BookingRepository;
import com.travel.travelapp.repository.BookingSeatRepository;
import com.travel.travelapp.repository.BusRepository;
import com.travel.travelapp.repository.RouteRepository;
import com.travel.travelapp.repository.RouteReviewRepository;
import com.travel.travelapp.repository.SeatRepository;
import com.travel.travelapp.repository.TripScheduleRepository;
import com.travel.travelapp.repository.UserRepository;
import com.travel.travelapp.security.JwtService;
import com.travel.travelapp.service.BookingCutoffPolicy;
import com.travel.travelapp.support.MutableClock;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Departed (or about-to-depart) buses can't be searched, locked, booked or checked out; a paid,
 * unexpired lock taken before the cutoff is still confirmed.
 * The clock is pinned to Indian local time on 9 Dec 2026; the cutoff is the default 15 minutes.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bookingcutoff;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "app.booking.cutoff-minutes=15"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(BookingCutoffIntegrationTest.TestBeans.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BookingCutoffIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 9);
    private static final String CLOSED_0900 = "Booking for this bus has closed (departs at 09:00)";

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(Instant.now());
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private MutableClock clock;
    @Autowired private RouteRepository routeRepository;
    @Autowired private BusRepository busRepository;
    @Autowired private SeatRepository seatRepository;
    @Autowired private TripScheduleRepository tripScheduleRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private BookingSeatRepository bookingSeatRepository;
    @Autowired private RouteReviewRepository routeReviewRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtService jwtService;
    @Autowired private PasswordEncoder passwordEncoder;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private Route route;
    private Bus bus;
    private Long nineAm;
    private String customerToken;

    @BeforeEach
    void setUp() {
        routeReviewRepository.deleteAll();
        bookingSeatRepository.deleteAll();
        bookingRepository.deleteAll();
        tripScheduleRepository.deleteAll();
        seatRepository.deleteAll();
        busRepository.deleteAll();
        routeRepository.deleteAll();

        route = new Route();
        route.setSource("Patna");
        route.setDestination("Gaya");
        route.setDistanceKm(110);
        route.setActive(true);
        route = routeRepository.save(route);

        bus = new Bus();
        bus.setBusNumber("BR01-NT-900");
        bus.setBusType(BusType.NON_AC);
        bus.setTotalSeats(10);
        bus.setActive(true);
        bus = busRepository.save(bus);
        for (int n = 1; n <= bus.getTotalSeats(); n++) {
            Seat seat = new Seat();
            seat.setBus(bus);
            seat.setSeatNumber(n);
            seat.setActive(true);
            seatRepository.save(seat);
        }

        nineAm = schedule(TODAY, LocalTime.of(9, 0));
        customerToken = tokenFor("cutoff.customer@example.com", UserRole.CUSTOMER);
    }

    @Test
    void at1230TheSameDay0900BusCannotBeLocked() throws Exception {
        at(TODAY, 12, 30);
        lock(nineAm, 1, PaymentMode.ONLINE, customerToken)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(CLOSED_0900))
                .andExpect(jsonPath("$.code").value("BOOKING_CLOSED"));
        assertThat(bookingRepository.count()).isZero();
    }

    @Test
    void theCutoffClosesSalesFifteenMinutesBeforeDeparture() throws Exception {
        at(TODAY, 8, 44);
        lock(nineAm, 1, PaymentMode.ONLINE, customerToken).andExpect(status().isCreated());

        at(TODAY, 8, 50);
        lock(nineAm, 2, PaymentMode.ONLINE, customerToken)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(CLOSED_0900));
        // The direct pay-on-board booking path follows the same rule.
        book(nineAm, 3, customerToken)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BOOKING_CLOSED"));
    }

    @Test
    void theCutoffMinuteItselfIsAlreadyClosed() throws Exception {
        at(TODAY, 8, 45);
        lock(nineAm, 1, PaymentMode.ONLINE, customerToken).andExpect(status().isBadRequest());
    }

    @Test
    void paymentForAnUnexpiredLockTakenBeforeTheCutoffIsStillConfirmed() throws Exception {
        // The gateway has charged the customer, so the seat must be theirs even after the cutoff.
        at(TODAY, 8, 40);
        long bookingId = id(lock(nineAm, 4, PaymentMode.ONLINE, customerToken).andExpect(status().isCreated()));
        String sessionId = checkout(bookingId);

        at(TODAY, 8, 50);
        verify(bookingId, sessionId, "mock-late-1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingStatus").value("BOOKED"))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"));
        mockMvc.perform(get("/api/schedules/{id}/seats", nineAm))
                .andExpect(jsonPath("$.bookedSeats[0]").value(4))
                .andExpect(jsonPath("$.bookingOpen").value(false));
    }

    @Test
    void paymentForAnExpiredLockIsStillRefusedAfterTheCutoff() throws Exception {
        at(TODAY, 8, 40);
        long bookingId = id(lock(nineAm, 4, PaymentMode.ONLINE, customerToken).andExpect(status().isCreated()));
        String sessionId = checkout(bookingId);

        // Lock expiry runs on real time (app.booking.lock-minutes); expire this lock as if its 5 minutes ran out.
        Booking lock = bookingRepository.findById(bookingId).orElseThrow();
        lock.setLockExpiresAt(LocalDateTime.now().minusSeconds(1));
        bookingRepository.save(lock);

        at(TODAY, 8, 50);
        verify(bookingId, sessionId, "mock-late-2")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("Booking not found"));
        mockMvc.perform(get("/api/schedules/{id}/seats", nineAm))
                .andExpect(jsonPath("$.bookedSeats.length()").value(0))
                .andExpect(jsonPath("$.lockedSeats.length()").value(0));
    }

    @Test
    void checkoutAfterTheCutoffIsRefusedAndTheSeatIsReleased() throws Exception {
        at(TODAY, 8, 40);
        long bookingId = id(lock(nineAm, 5, PaymentMode.ONLINE, customerToken).andExpect(status().isCreated()));

        at(TODAY, 8, 46);
        mockMvc.perform(post("/api/bookings/locks/{id}/payments/checkout", bookingId)
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BOOKING_CLOSED"));
        assertThat(bookingRepository.findById(bookingId)).isEmpty();
    }

    @Test
    void payOnBoardLockConfirmedAfterTheCutoffIsRefusedAndReleased() throws Exception {
        at(TODAY, 8, 40);
        long bookingId = id(lock(nineAm, 6, PaymentMode.PAY_ON_BOARD, customerToken).andExpect(status().isCreated()));

        at(TODAY, 8, 50);
        mockMvc.perform(post("/api/bookings/locks/{id}/confirm", bookingId)
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BOOKING_CLOSED"));
        assertThat(bookingRepository.findById(bookingId)).isEmpty();
    }

    @Test
    void adminsFollowTheSameRule() throws Exception {
        String adminToken = tokenFor("cutoff.admin@example.com", UserRole.ADMIN);
        at(TODAY, 12, 30);
        lock(nineAm, 7, PaymentMode.ONLINE, adminToken)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(CLOSED_0900));
        book(nineAm, 7, adminToken)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(CLOSED_0900));
    }

    @Test
    void tomorrowsEarlyBusIsStillBookableLateTonight() throws Exception {
        Long sixAmTomorrow = schedule(TODAY.plusDays(1), LocalTime.of(6, 0));
        at(TODAY, 23, 0);
        lock(sixAmTomorrow, 1, PaymentMode.ONLINE, customerToken).andExpect(status().isCreated());
        book(sixAmTomorrow, 2, customerToken).andExpect(status().isCreated());
    }

    @Test
    void searchAndTheSeatsPageAgreeWithTheBookingRule() throws Exception {
        Long twoPm = schedule(TODAY, LocalTime.of(14, 0));
        at(TODAY, 12, 30);

        mockMvc.perform(get("/api/schedules")
                        .param("source", "Patna")
                        .param("destination", "Gaya")
                        .param("date", TODAY.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(twoPm));

        mockMvc.perform(get("/api/schedules/{id}/seats", nineAm))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingOpen").value(false))
                .andExpect(jsonPath("$.bookingClosesAt").value("2026-12-09T08:45:00"));
        mockMvc.perform(get("/api/schedules/{id}/seats", twoPm))
                .andExpect(jsonPath("$.bookingOpen").value(true))
                .andExpect(jsonPath("$.bookingClosesAt").value("2026-12-09T13:45:00"));
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    /** Sets the shared clock to this Indian local time. */
    private void at(LocalDate date, int hour, int minute) {
        clock.set(LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(BookingCutoffPolicy.SERVICE_ZONE).toInstant());
    }

    private Long schedule(LocalDate date, LocalTime departure) {
        TripSchedule schedule = new TripSchedule();
        schedule.setRoute(route);
        schedule.setBus(bus);
        schedule.setTravelDate(date);
        schedule.setDepartureTime(departure);
        schedule.setArrivalTime(departure.plusHours(3));
        schedule.setBoardingPoint("Patna Gandhi Maidan Gate 2");
        schedule.setDroppingPoint("Gaya Bus Stand Platform 1");
        schedule.setBaseFare(new BigDecimal("200.00"));
        schedule.setActive(true);
        return tripScheduleRepository.save(schedule).getId();
    }

    private String tokenFor(String email, UserRole role) {
        AppUser user = userRepository.findByEmailIgnoreCase(email).orElseGet(() -> {
            AppUser created = new AppUser();
            created.setName("Cutoff Tester");
            created.setEmail(email);
            created.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));
            created.setRole(role);
            created.setActive(true);
            created.setEmailVerified(true);
            return userRepository.save(created);
        });
        return jwtService.generateToken(user);
    }

    private ResultActions lock(Long scheduleId, int seat, PaymentMode mode, String token) throws Exception {
        return mockMvc.perform(post("/api/bookings/locks")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(request(scheduleId, seat, mode))));
    }

    private ResultActions book(Long scheduleId, int seat, String token) throws Exception {
        return mockMvc.perform(post("/api/bookings")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(request(scheduleId, seat, PaymentMode.PAY_ON_BOARD))));
    }

    private Map<String, Object> request(Long scheduleId, int seat, PaymentMode mode) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("tripScheduleId", scheduleId);
        payload.put("seatNumber", seat);
        payload.put("passengerName", "Ankit Kumar");
        payload.put("passengerPhone", "9876543210");
        payload.put("paymentMode", mode.name());
        return payload;
    }

    private String checkout(long bookingId) throws Exception {
        return objectMapper.readTree(mockMvc.perform(post("/api/bookings/locks/{id}/payments/checkout", bookingId)
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("paymentSessionId").asText();
    }

    private ResultActions verify(long bookingId, String sessionId, String paymentId) throws Exception {
        return mockMvc.perform(post("/api/bookings/locks/{id}/payments/verify", bookingId)
                .header("Authorization", "Bearer " + customerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("paymentSessionId", sessionId, "paymentId", paymentId))));
    }

    private long id(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString()).get("bookingId").asLong();
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }
}
