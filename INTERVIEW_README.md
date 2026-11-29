# Narayan Travel — Technical Architecture & Deep-Dive README

> **Purpose**: This document is an exhaustive, AI-ingestible technical reference for the *Narayan Travel* full-stack bus booking platform. It is designed to enable an interview-prep AI to generate precise, code-grounded answers during a mock interview for an **Associate Application Engineer** role at Accenture.

---

## Table of Contents

1. [System Overview](#1-system-overview)
2. [System Architecture](#2-system-architecture)
3. [Deep Dive — Seat Locking & Concurrency Workflow](#3-deep-dive--seat-locking--concurrency-workflow)
4. [Deep Dive — Security & Authentication](#4-deep-dive--security--authentication)
5. [Tech Stack Justification](#5-tech-stack-justification)
6. [Database Design](#6-database-design)
7. [API Endpoint Catalog](#7-api-endpoint-catalog)
8. [Observability & Operational Concerns](#8-observability--operational-concerns)

---

## 1. System Overview

| Attribute | Detail |
|---|---|
| **Project Name** | Narayan Travel (narayan-travels-backend) |
| **Type** | Full-stack bus booking REST API application |
| **Total REST Endpoints** | **49** (verified by controller annotation scan) |
| **Core Language** | Java 17 (LTS), compiled with `-parameters` flag for reflection |
| **Framework** | Spring Boot **4.0.3** (Spring 7.x under the hood) |
| **Security** | Spring Security 7 + JWT (HMAC-SHA256 via jjwt 0.12.6) + Google OAuth2 |
| **Primary Database** | PostgreSQL (Supabase-hosted in production) |
| **Local Dev Database** | H2 (in-memory, auto-detected) |
| **ORM** | Hibernate 7 / Spring Data JPA |
| **Frontend** | Vanilla JavaScript SPA served as static resources from Spring Boot |
| **Infrastructure** | AWS EC2 (Amazon Linux 2023 / Ubuntu), Nginx reverse proxy, systemd |
| **SSL/TLS** | Let's Encrypt via Certbot (auto-provisioned) |
| **Build Tool** | Apache Maven (mvnw wrapper) |
| **API Documentation** | SpringDoc OpenAPI 3.0.0 (Swagger UI at `/swagger-ui.html`) |

---

## 2. System Architecture

### 2.1 High-Level Request Flow

```mermaid
flowchart LR
    Browser["Browser / SPA\n(Vanilla JS)"]
    Nginx["Nginx\n:443 / :80"]
    SpringBoot["Spring Boot\n:8080"]
    PostgreSQL["PostgreSQL\n(Supabase)"]

    Browser -- "HTTPS :443" --> Nginx
    Nginx -- "proxy_pass\nhttp://127.0.0.1:8080" --> SpringBoot
    SpringBoot -- "JDBC\n(HikariCP)" --> PostgreSQL
    Nginx -- ":80 → 301 HTTPS" --> Nginx
```

### 2.2 Frontend ↔ Backend Interaction

- **Deployment model**: The frontend is **not a separate React/Node.js server**. The JavaScript SPA files (`app.js`, `login.js`, `admin.js`, `routes-guide.js`, `config.js`) and HTML pages (`index.html`, `results.html`, `login.html`, `admin.html`, `routes-guide.html`, `experience.html`, `help-center.html`) are served directly from Spring Boot's `src/main/resources/static/` directory.
- **Dynamic configuration**: A `FrontendConfigController` serves `/config.js` at runtime, injecting environment-specific values (API base URL, Google OAuth client ID, feature flags) as JavaScript variables — eliminating build-time environment coupling.
- **API communication**: The SPA makes `fetch()` calls to `/api/*` endpoints on the same origin. JWT tokens are stored client-side (localStorage) and attached to requests via the `Authorization: Bearer <token>` header.
- **CORS policy**: Configured in `SecurityConfig` with explicit allowed origins from `app.frontend.allowed-origins`, supporting `GET`, `POST`, `PUT`, `DELETE`, `OPTIONS` methods. Credentials are allowed; max-age is 3600 seconds.

### 2.3 Nginx as Reverse Proxy

The Nginx configuration lives at `deploy/aws/nginx/narayan-travels.conf`:

- **HTTP → HTTPS redirect**: Port 80 issues a `301` redirect to `https://` for all requests.
- **TLS termination**: Port 443 uses Let's Encrypt certificates (`fullchain.pem` / `privkey.pem`), TLS 1.2+, HTTP/2 enabled.
- **Reverse proxy**: All requests are forwarded to `http://127.0.0.1:8080` (Spring Boot).
- **Header injection**: Nginx sets `X-Real-IP`, `X-Forwarded-For`, `X-Forwarded-Proto`, and `X-Request-Id` (nginx `$request_id`) to enable request tracing through the stack.
- **Body limit**: `client_max_body_size 10m`.
- **Forward headers**: Spring Boot's `server.forward-headers-strategy=framework` (in the `prod` profile) enables proper scheme resolution behind the proxy, critical for OAuth2 redirect URIs.

### 2.4 Deployment Architecture on AWS EC2

```mermaid
flowchart TD
    subgraph EC2["AWS EC2 Instance"]
        subgraph systemd["systemd Services"]
            NginxSvc["nginx.service\n(port 80/443)"]
            AppSvc["narayan-travels.service\n(ExecStart: run-prod.sh)"]
        end
        subgraph JVM["JVM (Java 17 Corretto)"]
            SB["Spring Boot 4.0.3\n(app.jar on :8080)"]
        end
    end
    LetsEncrypt["Let's Encrypt\n(certbot)"] --> NginxSvc
    DNS["DuckDNS\n(narayantravels.duckdns.org)"] --> NginxSvc
    NginxSvc --> SB
    SB --> Supabase["Supabase PostgreSQL\n(remote)"]
```

**Deployment pipeline** (script-based, not Docker):

1. **`setup-ec2.sh`**: Provisions the EC2 instance — installs Java 17 (Amazon Corretto or OpenJDK), Nginx, Certbot; creates a dedicated `narayan` system user; creates `/opt/narayan-travels/` app directory.
2. **`publish-backend.sh`**: Builds the fat JAR locally via `./mvnw -DskipTests package`, then SCPs the JAR, `.env`, `run-prod.sh`, systemd unit, and Nginx config to the EC2 instance. Installs the systemd service and reloads Nginx.
3. **Systemd unit** (`narayan-travels.service`): Runs as the `narayan` user, with `Restart=always`, `RestartSec=10`, heap bounds `Xms256m Xmx768m`. Activates the `prod` Spring profile via `run-prod.sh`.
4. **`enable-https.sh`**: Runs Certbot to obtain and install a free Let's Encrypt TLS certificate for the domain.

> [!IMPORTANT]
> The production deployment uses **direct JAR execution on EC2 with systemd** — not Docker containers. Docker is listed in the tech stack as a development/CI tooling concern, but the production architecture is a lean single-instance deployment: Nginx → JVM → Remote PostgreSQL.

---

## 3. Deep Dive — Seat Locking & Concurrency Workflow

### 3.1 Problem Statement

When two users attempt to book the same seat on the same trip schedule simultaneously, a **race condition** arises. Without concurrency control, both transactions could read the seat as "available" and create conflicting bookings (a **lost update** or **double-booking** problem).

### 3.2 Seat Lifecycle State Machine

```mermaid
stateDiagram-v2
    [*] --> AVAILABLE
    AVAILABLE --> LOCKED: POST /api/bookings/locks\n(createSeatLock)
    LOCKED --> BOOKED: POST .../confirm\nor POST .../payments/verify
    LOCKED --> AVAILABLE: Lock expired\n(purgeExpiredLocks)\nor DELETE .../locks/{id}
    AVAILABLE --> BOOKED: POST /api/bookings\n(direct PAY_ON_BOARD)
    BOOKED --> CANCELLED: DELETE /api/bookings/{id}
    CANCELLED --> [*]
```

### 3.3 The Concurrency Control Mechanism — Step by Step

The system employs a **two-phase pessimistic locking strategy** combining database-level row locks with application-level time-bounded seat locks:

#### Phase 1: Pessimistic Write Lock on TripSchedule

```java
// TripScheduleRepository.java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("select ts from TripSchedule ts where ts.id = :id")
Optional<TripSchedule> findByIdForUpdate(Long id);
```

- When `createSeatLock()` or `createBooking()` is invoked, the method calls `tripScheduleRepository.findByIdForUpdate(scheduleId)`.
- This translates to a **PostgreSQL `SELECT ... FOR UPDATE`** statement, acquiring an exclusive row-level lock on the `trip_schedules` row.
- **Effect**: Any concurrent transaction attempting to lock or book seats on the *same schedule* is **blocked at the database level** until the first transaction commits or rolls back.
- **Scope**: The `@Transactional` annotation on the service method ensures the lock is held for the entire duration of the booking operation.

#### Phase 2: Application-Level Seat Availability Check

Within the same transaction (while holding the pessimistic lock), the system performs:

```java
private void ensureSeatsAreAvailable(
        Long tripScheduleId, List<Integer> requestedSeatNumbers,
        LocalDateTime now, Long ignoredBookingId) {

    Set<Integer> requestedSet = new HashSet<>(requestedSeatNumbers);
    List<Booking> activeBookings = bookingRepository
        .findByTripScheduleIdAndBookingStatusIn(
            tripScheduleId, List.of(BOOKED, CONFIRMED, LOCKED));

    for (Booking booking : activeBookings) {
        // Skip expired locks
        if (booking.getBookingStatus() == BookingStatus.LOCKED
                && (booking.getLockExpiresAt() == null
                    || !booking.getLockExpiresAt().isAfter(now))) {
            continue;
        }
        // Check for conflict
        for (Integer seatNumber : extractActiveSeatNumbers(booking)) {
            if (requestedSet.contains(seatNumber)) {
                throw new SeatAlreadyBookedException(
                    "Seat already booked for this schedule");
            }
        }
    }
}
```

**Logic**:
1. Query all bookings in `BOOKED`, `CONFIRMED`, or `LOCKED` states for the target schedule.
2. For each active booking, extract seat numbers from the `booking_seats` join table.
3. Expired locks (where `lock_expires_at < now`) are **skipped** — they are logically available.
4. If any requested seat overlaps with an active/locked seat → throw `SeatAlreadyBookedException` (HTTP 409 CONFLICT).

#### Phase 3: Time-Bounded Seat Lock Creation

If validation passes, a `Booking` record is created with:

```java
lockBooking.setBookingStatus(BookingStatus.LOCKED);
lockBooking.setLockExpiresAt(now.plusMinutes(seatLockMinutes)); // default: 5 minutes
```

- The lock is a **transient booking** — it has a TTL (`lock_expires_at` timestamp).
- The configurable TTL defaults to **5 minutes** (`app.booking.lock-minutes=5`).
- During this window, the user must complete payment and confirm the booking.

#### Phase 4: Lock Expiration & Cleanup

Expired locks are cleaned up via **two complementary mechanisms**:

1. **Eager inline cleanup** (`purgeExpiredLocks()`): Called at the start of every booking-related service method. Queries `bookings` where `booking_status = 'LOCKED'` and `lock_expires_at < now`, then batch-deletes the expired lock records and their associated `booking_seats`.
2. **Background scheduled cleanup** (`SeatLockCleanupConfig`): A `@Scheduled` task runs every **60 seconds** (configurable via `app.booking.lock-cleanup-ms`) with an initial delay of 30 seconds. Invokes the same `cleanupExpiredLocks()` method to catch any locks that were not cleaned inline.

```java
@Scheduled(
    initialDelayString = "${app.booking.lock-cleanup-initial-delay-ms:30000}",
    fixedDelayString = "${app.booking.lock-cleanup-ms:60000}")
public void cleanupExpiredLocks() {
    int releasedLocks = bookingService.cleanupExpiredLocks();
}
```

#### Phase 5: Lock Confirmation or Payment Verification

Two paths to finalize a locked booking:

- **PAY_ON_BOARD flow**: `POST /api/bookings/locks/{id}/confirm` → validates lock is not expired, transitions `LOCKED → BOOKED`, clears `lockExpiresAt`.
- **ONLINE payment flow**: `POST /api/bookings/locks/{id}/payments/checkout` → generates a mock payment session ID (`pay_<UUID>`). Then `POST /api/bookings/locks/{id}/payments/verify` → validates the payment session, sets `paymentStatus = PAID`, transitions `LOCKED → BOOKED`.

### 3.4 Database-Level Uniqueness Guarantee

As a final safety net, the system creates a **partial unique index** on the `seat_bookings` table:

```sql
CREATE UNIQUE INDEX IF NOT EXISTS uk_active_schedule_seat
    ON seat_bookings(trip_schedule_id, seat_number)
    WHERE booking_status IN ('BOOKED', 'CONFIRMED');
```

- This **PostgreSQL partial unique index** ensures that even if application-level checks fail, the database rejects duplicate booked seats at the constraint level.
- This is a defense-in-depth measure — the application logic should prevent this state, but the index guarantees data integrity.

### 3.5 Race Condition Resolution Summary

| Scenario | Resolution Mechanism |
|---|---|
| Two users book the same seat at the exact same instant | `SELECT ... FOR UPDATE` serializes the transactions; second user blocks until first completes |
| User A locks seat, User B tries to book same seat | `ensureSeatsAreAvailable()` sees User A's `LOCKED` booking with a valid `lockExpiresAt`, throws `SeatAlreadyBookedException` (409) |
| User A's lock expires, User B books the seat | `purgeExpiredLocks()` deletes A's expired lock; B's request proceeds normally |
| Application logic bug allows double-booking | Partial unique index `uk_active_schedule_seat` rejects the duplicate at the PostgreSQL constraint level |
| Orphaned locks accumulate in the database | Background `@Scheduled` cleanup runs every 60s; inline cleanup on every booking API call |

---

## 4. Deep Dive — Security & Authentication

### 4.1 Security Architecture Overview

```mermaid
flowchart TD
    Request["Incoming HTTP Request"]
    JwtFilter["JwtAuthFilter\n(OncePerRequestFilter)"]
    SecurityChain["SecurityFilterChain"]
    OAuth2["OAuth2 Login\n(Google)"]
    Controller["Controller"]

    Request --> JwtFilter
    JwtFilter -- "Valid Bearer token" --> SecurityChain
    JwtFilter -- "No token / Invalid" --> SecurityChain
    SecurityChain -- "Public endpoint" --> Controller
    SecurityChain -- "Authenticated" --> Controller
    SecurityChain -- "OAuth2 redirect" --> OAuth2
    OAuth2 -- "Success → JWT issued" --> Controller
    SecurityChain -- "401 Unauthorized" --> Request
```

### 4.2 JWT Implementation (jjwt 0.12.6)

#### Token Generation (`JwtService.generateToken()`)

```java
public String generateToken(AppUser user) {
    Map<String, Object> claims = new HashMap<>();
    claims.put("role", user.getRole().name());   // "ADMIN" or "CUSTOMER"
    claims.put("name", user.getName());
    return buildToken(claims, user.getEmail());   // subject = email
}
```

**Token structure** (JWT claims):
- `sub` (subject): User's email address (used as the principal identifier).
- `role`: `ADMIN` or `CUSTOMER` — used by the frontend for UI rendering, not for backend authorization (backend re-loads role from the database on each request via `AppUserDetailsService`).
- `name`: User's display name.
- `iat` (issued at): Timestamp of token creation.
- `exp` (expiration): `iat + jwt.expiration-ms` (default: **86,400,000 ms = 24 hours**).

#### Token Signing

```java
private SecretKey getSigningKey() {
    byte[] keyBytes;
    try {
        keyBytes = Decoders.BASE64.decode(jwtSecret);
    } catch (Exception ignored) {
        keyBytes = hashTo32Bytes(jwtSecret);
    }
    if (keyBytes.length < 32) {
        keyBytes = hashTo32Bytes(jwtSecret + "-narayan-travels");
    }
    return Keys.hmacShaKeyFor(keyBytes);
}
```

- **Algorithm**: HMAC-SHA256 (HS256).
- **Key derivation**: Attempts Base64 decode of `jwt.secret`; falls back to SHA-256 hash of the raw string to guarantee a 256-bit (32-byte) key.
- **Secret source**: Environment variable `JWT_SECRET`, injected via `.env` file.

#### Token Validation (`JwtAuthFilter` — `OncePerRequestFilter`)

The `JwtAuthFilter` intercepts **every request** as a `OncePerRequestFilter`:

1. **Extract**: Reads the `Authorization` header; if missing or not `Bearer `, passes the request through without authentication.
2. **Parse**: Extracts the email (subject) from the JWT via `jwtService.extractUsername(jwt)`. If parsing fails (malformed/expired), passes through unauthenticated.
3. **Load user**: Calls `AppUserDetailsService.loadUserByUsername(email)` which queries the `app_users` table and constructs a Spring Security `UserDetails` with the authority `ROLE_ADMIN` or `ROLE_CUSTOMER`.
4. **Validate**: `jwtService.isTokenValid(token, userDetails)` checks:
   - Subject matches the loaded user's email (case-insensitive).
   - Token is not expired (`exp > now`).
5. **Authenticate**: If valid, creates a `UsernamePasswordAuthenticationToken` with the user's authorities and sets it in the `SecurityContextHolder`.

#### Token Storage

- **Client-side**: Tokens are stored in the browser's `localStorage` by the SPA frontend.
- **Server-side**: Tokens are **stateless** — no server-side session or token store. The server validates the HMAC signature and expiration on each request.

### 4.3 Spring Security Configuration

The `SecurityConfig` class configures the `SecurityFilterChain`:

#### Session Policy

```java
.sessionManagement(session -> session
    .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
```

- `IF_REQUIRED`: Sessions are created only for the OAuth2 redirect handshake (CSRF nonce). All API calls remain stateless via JWT.

#### Authorization Rules (URL-Based)

| Path Pattern | Access Rule |
|---|---|
| `/`, `/index.html`, `/login.html`, `/admin.html`, `/*.css`, `/*.js`, `/logo-*.png`, `/error` | `permitAll()` — static resources |
| `/oauth2/**`, `/login/oauth2/**` | `permitAll()` — OAuth2 redirect endpoints |
| `/actuator/health`, `/actuator/info` | `permitAll()` — health checks |
| `/actuator/**` | `hasRole("ADMIN")` — full actuator |
| `/v3/api-docs/**`, `/swagger-ui/**` | `permitAll()` — API documentation |
| `/api/auth/**` | `permitAll()` — registration, login, password reset |
| `/api/routes`, `/api/buses`, `/api/schedules`, `/api/schedules/*/seats`, `/api/marriage/inquiries`, `/api/tourism/inquiries`, `/api/reviews/**` | `permitAll()` — public query endpoints |
| `/api/admin/**` | `hasRole("ADMIN")` |
| `/api/bookings/**` | `hasAnyRole("ADMIN", "CUSTOMER")` |
| Any other request | `authenticated()` |

#### Security Headers

- **X-Frame-Options**: DENY
- **HSTS**: `max-age=31536000; includeSubDomains`
- **Content-Security-Policy**: Strict CSP with `default-src 'self'`, allowances for Google accounts (OAuth2), and Google profile picture CDN.
- **Referrer-Policy**: `strict-origin-when-cross-origin`
- **Content-Type-Options**: `nosniff` (default)

#### API Authentication Entry Point

```java
.exceptionHandling(ex -> ex
    .defaultAuthenticationEntryPointFor(
        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
        PathPatternRequestMatcher.withDefaults().matcher("/api/**")))
```

- Returns **HTTP 401** (not a redirect) for unauthenticated `/api/**` calls, enabling proper `fetch()` error handling in the SPA.

### 4.4 Google OAuth2 Integration (Dual Mode)

The system supports Google authentication via **two complementary flows**:

1. **Google Identity Services (GIS) — Client-side credential flow**: The frontend uses the Google Sign-In button, obtains an ID token credential, and posts it to `POST /api/auth/google`. The backend verifies the token via `GoogleIdentityService` (Google's token verifier) and issues a JWT.
2. **Spring OAuth2 Login — Server-side redirect flow**: Standard OAuth2 Authorization Code flow. The browser redirects to `/oauth2/authorization/google`, Google redirects back to `/login/oauth2/code/google`, and the `OAuth2AuthenticationSuccessHandler` issues a JWT and redirects the user back to the SPA.

Both flows create or update the `AppUser` record with `provider = GOOGLE` and `googleId` (Google subject identifier), and auto-register new users as `CUSTOMER` role.

### 4.5 Password Management

- **Hashing**: Passwords are hashed using Spring Security's default `PasswordEncoder` (bcrypt).
- **Reset flow**: `POST /api/auth/forgot-password` generates a UUID token stored in `password_reset_token` with a 30-minute expiry. `POST /api/auth/reset-password` validates the token and updates the password hash.
- **First admin bootstrap**: `POST /api/auth/setup-first-admin` is a one-time endpoint that creates the initial admin account only if no admin exists in the database.

---

## 5. Tech Stack Justification

### 5.1 Java 17 (LTS)

- **Long-Term Support**: Java 17 is an LTS release, ensuring vendor support, security patches, and ecosystem compatibility for enterprise adoption.
- **Language features**: Sealed classes, pattern matching for `instanceof`, text blocks, enhanced `switch` expressions, and records improve code expressiveness without sacrificing type safety.
- **Performance**: The ZGC and G1 garbage collectors in JDK 17 deliver sub-millisecond pause times, critical for real-time seat availability queries.
- **Enterprise standard**: Java remains the dominant language in enterprise environments (including Accenture's project ecosystem), making it the optimal choice for employability and team scalability.

### 5.2 Spring Boot 4.0.3

- **Convention over configuration**: Auto-configures JPA, Security, Actuator, Mail, and OAuth2 with minimal boilerplate. The entire application has zero XML configuration.
- **Production-ready features**: Built-in health checks (`/actuator/health`), Prometheus metrics (`/actuator/prometheus`), graceful shutdown, and externalized configuration via `application.properties` and `.env` files.
- **Security framework**: Spring Security provides a mature, battle-tested authentication and authorization framework with pluggable filter chains, OAuth2 client support, and method-level security (`@EnableMethodSecurity`).
- **Ecosystem**: The Spring ecosystem (Spring Data JPA, Spring Mail, SpringDoc OpenAPI) provides cohesive, well-integrated modules that reduce integration risk.

### 5.3 PostgreSQL

- **Advanced indexing**: PostgreSQL's **partial unique indexes** (`CREATE UNIQUE INDEX ... WHERE condition`) are the backbone of the seat-booking integrity guarantee. This feature is not available in MySQL/MariaDB.
- **ACID compliance with MVCC**: PostgreSQL's Multi-Version Concurrency Control enables the pessimistic locking strategy (`SELECT ... FOR UPDATE`) without impacting read performance on non-conflicting rows.
- **Data types**: Native `JSONB`, `UUID`, `TIMESTAMP WITH TIME ZONE`, `NUMERIC(precision, scale)` types reduce application-layer serialization overhead.
- **Hosting**: Supabase provides a managed PostgreSQL instance with connection pooling, backups, and a free tier suitable for MVP/early-stage products.

### 5.4 Docker (Development & CI)

- **Environment parity**: Docker ensures local development environments mirror production dependencies (Java version, PostgreSQL version).
- **CI/CD**: Docker images can be used for build and test pipelines, ensuring deterministic builds.
- **Future scalability**: The architecture is designed so that the application can be containerized for orchestrated deployment (ECS, EKS) when scaling requirements increase.

> [!NOTE]
> The current production deployment runs directly on EC2 via systemd, not in containers. Docker is used for development workflow and potential future containerization.

---

## 6. Database Design

### 6.1 Entity-Relationship Diagram

```mermaid
erDiagram
    APP_USERS ||--o{ BOOKINGS : "books"
    APP_USERS ||--o{ BOOKINGS : "cancels"
    APP_USERS ||--o{ SEAT_BOOKINGS : "booked_by"
    APP_USERS ||--o{ ROUTE_REVIEWS : "writes"
    ROUTES ||--o{ TRIP_SCHEDULES : "has"
    ROUTES ||--o{ ROUTE_REVIEWS : "reviewed_on"
    BUSES ||--o{ TRIP_SCHEDULES : "assigned_to"
    BUSES ||--o{ SEATS : "has"
    TRIP_SCHEDULES ||--o{ BOOKINGS : "for"
    TRIP_SCHEDULES ||--o{ SEAT_BOOKINGS : "for"
    BOOKINGS ||--o{ BOOKING_SEATS : "reserves"
    BOOKINGS ||--|| ROUTE_REVIEWS : "reviewed_via"
    SEATS ||--o{ BOOKING_SEATS : "mapped_to"
```

### 6.2 Core Tables

#### `app_users`

| Column | Type | Constraints | Description |
|---|---|---|---|
| `id` | BIGSERIAL | PK, auto-increment | Unique user identifier |
| `name` | VARCHAR(80) | NOT NULL | Display name |
| `email` | VARCHAR(120) | NOT NULL, UNIQUE | Login identifier / JWT subject |
| `password_hash` | VARCHAR(120) | NOT NULL | bcrypt hash (hidden via `@JsonIgnore`) |
| `role` | VARCHAR(20) | NOT NULL, ENUM(`ADMIN`, `CUSTOMER`) | Authorization role |
| `active` | BOOLEAN | NOT NULL, default `true` | Soft-delete / deactivation flag |
| `provider` | VARCHAR(20) | ENUM(`LOCAL`, `GOOGLE`) | Authentication provider |
| `google_id` | VARCHAR(100) | | Google OAuth2 subject identifier |
| `profile_picture` | VARCHAR(500) | | Google profile picture URL |
| `password_reset_token` | VARCHAR(120) | | UUID token for password reset |
| `password_reset_token_expires_at` | TIMESTAMP | | Token expiry timestamp |

#### `routes`

| Column | Type | Constraints | Description |
|---|---|---|---|
| `id` | BIGSERIAL | PK | Route identifier |
| `source` | VARCHAR(80) | NOT NULL | Origin city |
| `destination` | VARCHAR(80) | NOT NULL | Destination city |
| `distance_km` | INTEGER | NOT NULL | Route distance for fare calculation |
| `active` | BOOLEAN | NOT NULL, default `true` | Soft-delete flag |
| `tourism_route` | BOOLEAN | default `false` | Tourism route flag (higher fare rate) |
| `description` | VARCHAR(320) | | Route description |
| `travel_highlights` | VARCHAR(600) | | Points of interest along the route |
| `travel_tips` | VARCHAR(600) | | Traveler tips and advisories |

#### `buses`

| Column | Type | Constraints | Description |
|---|---|---|---|
| `id` | BIGSERIAL | PK | Bus identifier |
| `bus_number` | VARCHAR(30) | NOT NULL, UNIQUE | Registration/fleet number |
| `bus_type` | VARCHAR(20) | NOT NULL, ENUM(`AC`, `NON_AC`, `SLEEPER`, `SEATER`) | Vehicle type |
| `total_seats` | INTEGER | NOT NULL | Seat capacity |
| `active` | BOOLEAN | NOT NULL, default `true` | Soft-delete flag |

#### `seats`

| Column | Type | Constraints | Description |
|---|---|---|---|
| `id` | BIGSERIAL | PK | Seat identifier |
| `bus_id` | BIGINT | FK → `buses.id`, NOT NULL | Parent bus |
| `seat_number` | INTEGER | NOT NULL | Seat position (1-based) |
| `active` | BOOLEAN | NOT NULL, default `true` | Seat availability flag |
| | | UK(`bus_id`, `seat_number`) | Composite unique constraint |

#### `trip_schedules`

| Column | Type | Constraints | Description |
|---|---|---|---|
| `id` | BIGSERIAL | PK | Schedule identifier |
| `route_id` | BIGINT | FK → `routes.id`, NOT NULL | Assigned route |
| `bus_id` | BIGINT | FK → `buses.id`, NOT NULL | Assigned bus |
| `travel_date` | DATE | NOT NULL | Date of travel |
| `departure_time` | TIME | NOT NULL | Departure time |
| `arrival_time` | TIME | NOT NULL | Arrival time |
| `boarding_point` | VARCHAR(120) | | Pickup location description |
| `boarding_notes` | VARCHAR(160) | | Pickup instructions |
| `dropping_point` | VARCHAR(120) | | Drop-off location description |
| `dropping_notes` | VARCHAR(160) | | Drop-off instructions |
| `base_fare` | NUMERIC(10,2) | NOT NULL | Per-seat fare |
| `fare_overridden` | BOOLEAN | NOT NULL, default `false` | Whether admin overrode auto-calculated fare |
| `arrives_next_day` | BOOLEAN | NOT NULL, default `false` | Overnight journey flag |
| `active` | BOOLEAN | NOT NULL, default `true` | Soft-delete flag |

#### `bookings`

| Column | Type | Constraints | Description |
|---|---|---|---|
| `id` | BIGSERIAL | PK | Booking identifier |
| `trip_schedule_id` | BIGINT | FK → `trip_schedules.id`, NOT NULL | Target schedule |
| `booked_by_user_id` | BIGINT | FK → `app_users.id`, NOT NULL | Booking owner |
| `passenger_name` | VARCHAR(80) | NOT NULL | Traveler name |
| `passenger_phone` | VARCHAR(15) | NOT NULL | Contact number |
| `payment_mode` | VARCHAR(20) | NOT NULL, ENUM(`ONLINE`, `PAY_ON_BOARD`) | Payment method |
| `payment_status` | VARCHAR(20) | NOT NULL, ENUM(`PENDING`, `PAID`), CHECK | Payment lifecycle state |
| `payment_gateway` | VARCHAR(20) | ENUM(`MOCK`, `RAZORPAY`, `STRIPE`), CHECK | Payment processor |
| `payment_session_id` | VARCHAR(100) | UNIQUE (partial index) | Payment session identifier |
| `payment_reference` | VARCHAR(120) | | Gateway transaction reference |
| `paid_at` | TIMESTAMP | | Payment completion timestamp |
| `amount` | NUMERIC(10,2) | NOT NULL | Total fare (base_fare × seat_count) |
| `booked_at` | TIMESTAMP | NOT NULL | Booking creation timestamp |
| `booking_status` | VARCHAR(20) | NOT NULL, CHECK, ENUM(`LOCKED`, `BOOKED`, `CONFIRMED`, `CANCELLED`) | Booking lifecycle state |
| `lock_expires_at` | TIMESTAMP | | Seat lock TTL (null when confirmed) |
| `cancelled_at` | TIMESTAMP | | Cancellation timestamp |
| `cancelled_by_user_id` | BIGINT | FK → `app_users.id` | Who cancelled (admin or user) |

**Key indexes on `bookings`**:
- `idx_bookings_schedule_status` on `(trip_schedule_id, booking_status)` — accelerates seat availability queries.
- `uk_bookings_payment_session` — partial unique index on `payment_session_id WHERE payment_session_id IS NOT NULL`.

#### `booking_seats`

| Column | Type | Constraints | Description |
|---|---|---|---|
| `id` | BIGSERIAL | PK | Join table PK |
| `booking_id` | BIGINT | FK → `bookings.id`, NOT NULL | Parent booking |
| `seat_id` | BIGINT | FK → `seats.id`, NOT NULL | Reserved seat |
| `active` | BOOLEAN | NOT NULL, default `true` | Soft-cancel flag |
| | | UK(`booking_id`, `seat_id`) | No duplicate seat-per-booking |

#### `seat_bookings` (Legacy/Alternative — per-seat denormalized records)

| Column | Type | Constraints | Description |
|---|---|---|---|
| `id` | BIGSERIAL | PK | Record identifier |
| `trip_schedule_id` | BIGINT | FK → `trip_schedules.id`, NOT NULL | Schedule |
| `booked_by_user_id` | BIGINT | FK → `app_users.id`, NOT NULL | User |
| `seat_number` | INTEGER | NOT NULL | Seat position |
| `passenger_name` | VARCHAR(80) | NOT NULL | Traveler name |
| `passenger_phone` | VARCHAR(15) | NOT NULL | Contact |
| `payment_mode` | VARCHAR(20) | NOT NULL | Payment method |
| `amount` | NUMERIC(10,2) | NOT NULL | Per-seat fare |
| `booked_at` | TIMESTAMP | NOT NULL | Creation time |
| `booking_status` | VARCHAR(20) | CHECK | Status |
| `cancelled_at` | TIMESTAMP | | Cancellation time |
| `cancelled_by_user_id` | BIGINT | FK → `app_users.id` | Canceller |

**Critical partial unique index**:
```sql
CREATE UNIQUE INDEX uk_active_schedule_seat
    ON seat_bookings(trip_schedule_id, seat_number)
    WHERE booking_status IN ('BOOKED', 'CONFIRMED');
```

#### `route_reviews`

| Column | Type | Constraints | Description |
|---|---|---|---|
| `id` | BIGSERIAL | PK | Review identifier |
| `route_id` | BIGINT | FK → `routes.id`, NOT NULL | Reviewed route |
| `booking_id` | BIGINT | FK → `bookings.id`, NOT NULL, UNIQUE | One review per booking |
| `reviewed_by_user_id` | BIGINT | FK → `app_users.id`, NOT NULL | Reviewer |
| `rating` | INTEGER | NOT NULL | Star rating |
| `title` | VARCHAR(100) | | Review title |
| `comment` | VARCHAR(500) | NOT NULL | Review body |
| `created_at` | TIMESTAMP | NOT NULL | Creation time |
| `updated_at` | TIMESTAMP | NOT NULL | Last update time |

#### `marriage_booking_inquiries`

| Column | Type | Constraints | Description |
|---|---|---|---|
| `id` | BIGSERIAL | PK | Inquiry identifier |
| `contact_name` | VARCHAR(100) | NOT NULL | Contact person |
| `contact_phone` | VARCHAR(20) | NOT NULL | Phone number |
| `pickup_location` | VARCHAR(120) | NOT NULL | Wedding pickup point |
| `drop_location` | VARCHAR(120) | NOT NULL | Destination |
| `distance_km` | INTEGER | NOT NULL | Estimated distance |
| `wedding_date` | DATE | NOT NULL | Event date |
| `estimated_min_fare` | NUMERIC(10,2) | | ₹180/km lower bound |
| `estimated_max_fare` | NUMERIC(10,2) | | ₹250/km upper bound |
| `message` | VARCHAR(400) | | Additional notes |
| `status` | VARCHAR(20) | NOT NULL, default `PENDING` | Inquiry status |
| `created_at` | TIMESTAMP | NOT NULL, auto-set | Creation timestamp |

#### `tourism_booking_inquiries`

| Column | Type | Constraints | Description |
|---|---|---|---|
| `id` | BIGSERIAL | PK | Inquiry identifier |
| `contact_name` | VARCHAR(100) | NOT NULL | Contact person |
| `contact_phone` | VARCHAR(20) | NOT NULL | Phone number |
| `circuit` | VARCHAR(80) | NOT NULL | Tourism circuit (e.g., Bodh Gaya, Rajgir) |
| `distance_km` | INTEGER | NOT NULL | Circuit distance |
| `travel_date` | DATE | NOT NULL | Desired travel date |
| `group_size` | INTEGER | NOT NULL | Number of travelers (max 36) |
| `estimated_fare` | NUMERIC(12,2) | | ₹5/km × distance |
| `message` | VARCHAR(400) | | Additional notes |
| `status` | VARCHAR(20) | NOT NULL, default `PENDING` | Inquiry status |
| `created_at` | TIMESTAMP | NOT NULL, auto-set | Creation timestamp |

### 6.3 Fare Calculation Policy

The `FarePolicy` utility class computes base fares:

| Route Type | Bus Type | Rate |
|---|---|---|
| Regular | NON_AC / SEATER / SLEEPER | ₹2.50/km |
| Regular | AC | ₹3.00/km |
| Tourism | Any | ₹5.00/km |

Formula: `baseFare = ratePerKm × distanceKm`, rounded to 2 decimal places (HALF_UP).
Total booking amount: `baseFare × seatCount`.

---

## 7. API Endpoint Catalog

### 7.1 Authentication (`/api/auth`) — 7 endpoints

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/auth/register` | Public | Register a new `CUSTOMER` account |
| `POST` | `/api/auth/login` | Public | Authenticate and receive JWT |
| `GET` | `/api/auth/admin-setup-status` | Public | Check if first admin exists |
| `POST` | `/api/auth/setup-first-admin` | Public | One-time admin bootstrap |
| `POST` | `/api/auth/google` | Public | Google Identity Services token exchange |
| `POST` | `/api/auth/forgot-password` | Public | Initiate password reset |
| `POST` | `/api/auth/reset-password` | Public | Complete password reset |

### 7.2 Public Queries (`/api`) — 4 endpoints

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/routes` | Public | List active routes |
| `GET` | `/api/routes/tourism` | Public | List tourism routes |
| `GET` | `/api/buses` | Public | List active buses |
| `GET` | `/api/schedules` | Public | Search schedules (by date, source, destination) |

### 7.3 Booking & Seat Management (`/api`) — 11 endpoints

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/schedules/{id}/seats` | Public | Seat availability map |
| `POST` | `/api/bookings` | JWT | Direct booking (PAY_ON_BOARD only) |
| `POST` | `/api/bookings/locks` | JWT | Create time-bounded seat lock |
| `POST` | `/api/bookings/locks/{id}/confirm` | JWT | Confirm locked booking |
| `POST` | `/api/bookings/locks/{id}/payments/checkout` | JWT | Create payment session |
| `POST` | `/api/bookings/locks/{id}/payments/verify` | JWT | Verify payment and finalize booking |
| `GET` | `/api/bookings/{id}` | JWT | Get booking details |
| `GET` | `/api/my-bookings` | JWT | List user's booking history |
| `GET` | `/api/my-bookings/paged` | JWT | Paginated booking history with status filter |
| `DELETE` | `/api/bookings/locks/{id}` | JWT | Release a seat lock |
| `DELETE` | `/api/bookings/{id}` | JWT | Cancel a booking |

### 7.4 Reviews (`/api/reviews`) — 4 endpoints

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/reviews/highlights` | Public | Top-rated review highlights |
| `GET` | `/api/reviews/summary` | Public | Review summaries for multiple routes |
| `GET` | `/api/reviews/route/{routeId}` | Public | Detailed review summary for a route |
| `POST` | `/api/reviews` | JWT | Create or update a booking review |

### 7.5 Tourism & Marriage Inquiries — 4 endpoints

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/tourism/inquiries` | Public | Submit a tourism booking inquiry |
| `GET` | `/api/admin/tourism/inquiries` | Admin | List all tourism inquiries |
| `POST` | `/api/marriage/inquiries` | Public | Submit a marriage bus inquiry |
| `GET` | `/api/admin/marriage/inquiries` | Admin | List all marriage inquiries |

### 7.6 Admin Management (`/api/admin`) — 18 endpoints

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/admin/routes` | Admin | List all routes (with inactive) |
| `POST` | `/api/admin/routes` | Admin | Create a new route |
| `PUT` | `/api/admin/routes/{id}` | Admin | Update route details |
| `DELETE` | `/api/admin/routes/{id}` | Admin | Soft-deactivate a route |
| `GET` | `/api/admin/buses` | Admin | List all buses (with inactive) |
| `POST` | `/api/admin/buses` | Admin | Register a new bus |
| `PUT` | `/api/admin/buses/{id}` | Admin | Update bus details |
| `DELETE` | `/api/admin/buses/{id}` | Admin | Soft-deactivate a bus |
| `POST` | `/api/admin/seats/generate` | Admin | Generate seat inventory for all active buses |
| `GET` | `/api/admin/schedules` | Admin | List all schedules |
| `POST` | `/api/admin/schedules` | Admin | Create a trip schedule |
| `POST` | `/api/admin/schedules/bulk` | Admin | Bulk-create trip schedules |
| `PUT` | `/api/admin/schedules/{id}` | Admin | Update a schedule |
| `DELETE` | `/api/admin/schedules/{id}` | Admin | Soft-deactivate a schedule |
| `GET` | `/api/admin/bookings` | Admin | List all bookings |
| `GET` | `/api/admin/bookings/paged` | Admin | Paginated bookings with status filter |
| `GET` | `/api/admin/metrics` | Admin | Dashboard metrics (counts, revenue) |
| `GET` | `/api/admin/metrics/trends` | Admin | Daily booking trend data |

### 7.7 Frontend Config — 1 endpoint

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/config.js` | Public | Dynamic JavaScript config (API URL, Google client ID) |

---

## 8. Observability & Operational Concerns

### 8.1 Logging & Request Tracing

- **Request ID propagation**: `RequestLoggingFilter` extracts `X-Request-Id` from Nginx and adds it to the SLF4J MDC. The log pattern includes `[requestId:%X{requestId:-}]` for end-to-end request tracing.
- **Production log tuning**: The `prod` profile suppresses Hibernate SQL and JDBC bind logging to reduce log volume.

### 8.2 Monitoring

- **Spring Actuator endpoints**: `/actuator/health`, `/actuator/info`, `/actuator/metrics`, `/actuator/prometheus`.
- **Prometheus integration**: `micrometer-registry-prometheus` dependency exposes JVM and application metrics in Prometheus exposition format.
- **Health probes**: Liveness and readiness probes are enabled for local development; in production, only `/actuator/health` is used (readiness probes disabled to avoid persistent `OUT_OF_SERVICE` status on EC2).

### 8.3 Exception Handling

Centralized via `GlobalExceptionHandler` (`@RestControllerAdvice`):

| Exception | HTTP Status | Response |
|---|---|---|
| `ResourceNotFoundException` | 404 | `{ timestamp, status, error }` |
| `BadRequestException` | 400 | `{ timestamp, status, error }` |
| `SeatAlreadyBookedException` | **409 CONFLICT** | `{ timestamp, status, error }` |
| `BadCredentialsException` | 401 | `"Invalid email or password"` |
| `AccessDeniedException` | 403 | `{ timestamp, status, error }` |
| `MethodArgumentNotValidException` | 400 | `{ timestamp, status, error, fieldErrors }` |
| `Exception` (fallback) | 500 | `"Something went wrong"` (logged with stack trace) |

### 8.4 Connection Pooling

HikariCP is configured with:
- `maximum-pool-size`: 2 (conservative for free-tier Supabase)
- `minimum-idle`: 0
- `connection-timeout`: 30,000 ms
- `prepareThreshold`: 0, `preferQueryMode`: simple — optimizations for Supabase's PgBouncer (transaction-mode pooling incompatible with prepared statements).

---

> [!TIP]
> **Interview talking points this README enables**:
> - Explain **pessimistic locking vs. optimistic locking** and why `SELECT ... FOR UPDATE` was chosen.
> - Describe the **two-phase seat lock** (database lock + application-level TTL lock) as a defense-in-depth pattern.
> - Articulate the **JWT stateless authentication flow** end-to-end, including the HMAC-SHA256 signing mechanism.
> - Discuss the **partial unique index** as a PostgreSQL-specific integrity guarantee.
> - Justify architectural decisions (e.g., why Nginx terminates TLS rather than Spring Boot; why PostgreSQL over MySQL for the partial index requirement).
> - Explain **HikariCP tuning** for connection-pooled database services like Supabase.
