package com.travel.travelapp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.travelapp.entity.AppUser;
import com.travel.travelapp.entity.TripSchedule;
import com.travel.travelapp.entity.UserRole;
import com.travel.travelapp.repository.TripScheduleRepository;
import com.travel.travelapp.repository.UserRepository;
import com.travel.travelapp.support.CapturingOtpSender;
import com.travel.travelapp.support.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:otplogin;DB_CLOSE_DELAY=-1;MODE=PostgreSQL")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(OtpLoginIntegrationTest.TestBeans.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OtpLoginIntegrationTest {

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(Instant.now());
        }

        @Bean
        @Primary
        CapturingOtpSender capturingOtpSender() {
            return new CapturingOtpSender();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MutableClock clock;

    @Autowired
    private CapturingOtpSender sender;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TripScheduleRepository tripScheduleRepository;

    private static final AtomicInteger IP_COUNTER = new AtomicInteger();

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void requestThenVerifyCreatesCustomerAndReturnsJwt() throws Exception {
        String email = unique("new") + "@example.com";
        String ip = uniqueIp();

        JsonNode challenge = requestCode(email, ip)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.maskedDestination").value("n***@example.com"))
                .andExpect(jsonPath("$.expiresInSeconds").value(300))
                .andExpect(jsonPath("$.resendAfterSeconds").value(30))
                .andReturn().getResponse().getContentAsString().transform(this::json);

        JsonNode auth = verify(challenge.get("challengeId").asText(), sender.lastCodeFor(email), ip)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.newUser").value(true))
                .andExpect(jsonPath("$.name").value(email.substring(0, email.indexOf('@'))))
                .andReturn().getResponse().getContentAsString().transform(this::json);

        AppUser user = userRepository.findByEmailIgnoreCase(email).orElseThrow();
        assertThat(user.getRole()).isEqualTo(UserRole.CUSTOMER);
        assertThat(user.getEmailVerified()).isTrue();
        assertThat(user.getId()).isEqualTo(auth.get("userId").asLong());

        // "What should we call you?" step.
        mockMvc.perform(patch("/api/auth/profile")
                        .header("Authorization", "Bearer " + auth.get("token").asText())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "  Asha   Verma "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Asha Verma"))
                .andExpect(jsonPath("$.token").isNotEmpty());
        assertThat(userRepository.findByEmailIgnoreCase(email).orElseThrow().getName()).isEqualTo("Asha Verma");
    }

    @Test
    void existingPasswordUserLogsIntoTheSameAccount() throws Exception {
        String email = unique("pwd") + "@example.com";
        Long existingId = json(mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("name", "Ravi Kumar", "email", email, "password", "Secret123"))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("userId").asLong();

        String ip = uniqueIp();
        String challengeId = challengeIdFrom(requestCode(email.toUpperCase(), ip).andExpect(status().isAccepted()));

        verify(challengeId, sender.lastCodeFor(email), ip)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(existingId))
                .andExpect(jsonPath("$.name").value("Ravi Kumar"))
                .andExpect(jsonPath("$.newUser").value(false));

        assertThat(userRepository.findByEmailIgnoreCase(email).orElseThrow().getEmailVerified()).isTrue();
    }

    @Test
    void knownAndUnknownEmailsGetTheSameResponse() throws Exception {
        String known = unique("known") + "@example.com";
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("name", "Known User", "email", known, "password", "Secret123"))))
                .andExpect(status().isCreated());
        String unknown = unique("known") + "@example.com";
        String ip = uniqueIp();

        JsonNode a = json(requestCode(known, ip).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
        JsonNode b = json(requestCode(unknown, ip).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());

        assertThat(fieldNames(a)).isEqualTo(fieldNames(b));
        assertThat(a.get("maskedDestination").asText()).isEqualTo(b.get("maskedDestination").asText()).isEqualTo("k***@example.com");
        assertThat(a.get("expiresInSeconds")).isEqualTo(b.get("expiresInSeconds"));
        assertThat(a.get("resendAfterSeconds")).isEqualTo(b.get("resendAfterSeconds"));
        assertThat(sender.sentCount(known)).isEqualTo(1);
        assertThat(sender.sentCount(unknown)).isEqualTo(1);
    }

    @Test
    void cooldownThenSixthRequestInAnHourIsRejected() throws Exception {
        String email = unique("quota") + "@example.com";
        String ip = uniqueIp();

        requestCode(email, ip).andExpect(status().isAccepted());
        requestCode(email, ip)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.retryAfterSeconds").value(lessThanOrEqualTo(30)));

        for (int i = 2; i <= 5; i++) {
            clock.advance(Duration.ofSeconds(31));
            requestCode(email, ip).andExpect(status().isAccepted());
        }

        clock.advance(Duration.ofSeconds(31));
        requestCode(email, ip)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value("Too many codes requested. Try again later."))
                .andExpect(jsonPath("$.retryAfterSeconds").value(greaterThan(30)));
        assertThat(sender.sentCount(email)).isEqualTo(5);
    }

    @Test
    void wrongCodeReportsAttemptsLeft() throws Exception {
        String email = unique("wrong") + "@example.com";
        String ip = uniqueIp();
        String challengeId = challengeIdFrom(requestCode(email, ip));
        String wrongCode = sender.lastCodeFor(email).equals("000000") ? "111111" : "000000";

        verify(challengeId, wrongCode, ip)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Wrong code, 4 attempts left"))
                .andExpect(jsonPath("$.attemptsLeft").value(4));

        verify(UUID.randomUUID().toString(), "123456", ip)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Code expired, request a new one"));
    }

    @Test
    void verifyIsLimitedToTenPerMinutePerIp() throws Exception {
        String ip = uniqueIp();
        for (int i = 0; i < 10; i++) {
            verify(UUID.randomUUID().toString(), "123456", ip).andExpect(status().isBadRequest());
        }
        verify(UUID.randomUUID().toString(), "123456", ip).andExpect(status().isTooManyRequests());

        clock.advance(Duration.ofSeconds(61));
        verify(UUID.randomUUID().toString(), "123456", ip).andExpect(status().isBadRequest());
    }

    @Test
    void bookingWorksWithTheOtpIssuedJwt() throws Exception {
        String token = loginWithCode(unique("booker") + "@example.com");
        List<TripSchedule> schedules = tripScheduleRepository
                .findByTravelDateAndRouteSourceIgnoreCaseAndRouteDestinationIgnoreCaseAndActiveTrue(
                        LocalDate.now().plusDays(1), "Patna", "Chapra");
        assertThat(schedules).isNotEmpty();

        mockMvc.perform(post("/api/bookings")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tripScheduleId", schedules.get(0).getId(),
                                "seatNumber", 7,
                                "passengerName", "Asha Verma",
                                "passengerPhone", "9876543210",
                                "paymentMode", "PAY_ON_BOARD"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.seatNumber").value(7));

        mockMvc.perform(get("/api/my-bookings").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void profileUpdateRequiresLogin() throws Exception {
        mockMvc.perform(patch("/api/auth/profile")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Nobody"))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void adminPasswordLoginStillWorksAndAdminCannotUseCodes() throws Exception {
        String ip = uniqueIp();
        login("admin@narayantravels.in", "Admin123!", ip)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));

        String challengeId = challengeIdFrom(requestCode("admin@narayantravels.in", ip));
        verify(challengeId, sender.lastCodeFor("admin@narayantravels.in"), ip)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Admin accounts sign in on the admin console"));
    }

    @Test
    void passwordLoginLocksAfterFiveFailuresPerEmailAndIp() throws Exception {
        String email = unique("brute") + "@example.com";
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("name", "Brute Target", "email", email, "password", "Secret123"))))
                .andExpect(status().isCreated());
        String attackerIp = uniqueIp();

        for (int i = 0; i < 5; i++) {
            login(email, "wrong-password", attackerIp).andExpect(status().isUnauthorized());
        }
        login(email, "Secret123", attackerIp)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));

        // The lock is per email+IP: the owner on another network is unaffected.
        login(email, "Secret123", uniqueIp()).andExpect(status().isOk());

        clock.advance(Duration.ofMinutes(15).plusSeconds(1));
        login(email, "Secret123", attackerIp).andExpect(status().isOk());
    }

    @Test
    void smsChannelIsComingSoon() throws Exception {
        mockMvc.perform(post("/api/auth/otp/request")
                        .with(fromIp(uniqueIp()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("channel", "SMS", "destination", "9876543210"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Mobile login is coming soon"));
    }

    @Test
    void configJsExposesLoginSettings() throws Exception {
        mockMvc.perform(get("/config.js"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("turnstileSiteKey: ''")))
                .andExpect(content().string(containsString("smsEnabled: false")));
    }

    private String loginWithCode(String email) throws Exception {
        String ip = uniqueIp();
        String challengeId = challengeIdFrom(requestCode(email, ip));
        return json(verify(challengeId, sender.lastCodeFor(email), ip)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("token").asText();
    }

    private ResultActions requestCode(String email, String ip) throws Exception {
        return mockMvc.perform(post("/api/auth/otp/request")
                .with(fromIp(ip))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("channel", "EMAIL", "destination", email))));
    }

    private ResultActions verify(String challengeId, String code, String ip) throws Exception {
        return mockMvc.perform(post("/api/auth/otp/verify")
                .with(fromIp(ip))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("challengeId", challengeId, "code", code))));
    }

    private ResultActions login(String email, String password, String ip) throws Exception {
        return mockMvc.perform(post("/api/auth/login")
                .with(fromIp(ip))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email, "password", password))));
    }

    private String challengeIdFrom(ResultActions result) throws Exception {
        return json(result.andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString())
                .get("challengeId").asText();
    }

    private JsonNode json(String body) {
        try {
            return objectMapper.readTree(body);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new java.util.ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static RequestPostProcessor fromIp(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** Each test gets its own client IP so per-IP limits never leak between tests. */
    private static String uniqueIp() {
        int n = IP_COUNTER.incrementAndGet();
        return "10.77." + (n / 250) + "." + (1 + n % 250);
    }
}
