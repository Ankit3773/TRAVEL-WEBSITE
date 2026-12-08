package com.travel.travelapp.service;

import com.travel.travelapp.dto.ScheduleSearchRequest;
import com.travel.travelapp.entity.Bus;
import com.travel.travelapp.entity.Route;
import com.travel.travelapp.entity.TripSchedule;
import com.travel.travelapp.repository.BusRepository;
import com.travel.travelapp.repository.RouteRepository;
import com.travel.travelapp.repository.TripScheduleRepository;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PublicQueryService {

    private final RouteRepository routeRepository;
    private final BusRepository busRepository;
    private final TripScheduleRepository tripScheduleRepository;

    // How many calendar days (including today) bookings stay open for. Default: 7.
    @Value("${app.booking.window-days:7}")
    private int bookingWindowDays;

    public List<Route> getActiveRoutes() {
        return routeRepository.findByActiveTrue();
    }

    public List<Route> getTourismRoutes() {
        return routeRepository.findByActiveTrueAndTourismRouteTrueOrderBySourceAscDestinationAsc();
    }

    public List<Bus> getActiveBuses() {
        return busRepository.findByActiveTrue();
    }

    public List<TripSchedule> searchSchedules(ScheduleSearchRequest request) {
        LocalDate today = LocalDate.now();
        LocalTime nowTime = LocalTime.now();
        // Bookings are open for a rolling window starting today: today plus the next
        // (window - 1) days. With the default of 7 that's today + 6, i.e. 7 days total.
        LocalDate maxDate = today.plusDays(Math.max(bookingWindowDays, 1) - 1L);
        LocalDate requestedDate = request.getDate();
        String source = (request.getSource() != null && !request.getSource().isBlank())
                ? request.getSource().trim() : null;
        String destination = (request.getDestination() != null && !request.getDestination().isBlank())
                ? request.getDestination().trim() : null;

        // Reject any date in the past, or beyond the booking window — the app only
        // sells tickets for today through the next few days.
        if (requestedDate != null && (requestedDate.isBefore(today) || requestedDate.isAfter(maxDate))) {
            return List.of();
        }

        // With a specific date, match it exactly; otherwise list everything upcoming
        // within the window. Source and destination each filter independently, so a
        // From-only or To-only search still narrows instead of returning every route.
        LocalDate exactDate = requestedDate;
        LocalDate minDate = requestedDate == null ? today : null;
        List<TripSchedule> results = tripScheduleRepository.search(exactDate, minDate, maxDate, source, destination);

        // Hide trips that have already departed today (it's 4 PM, no point selling the 7 AM bus).
        return results.stream()
                .filter(ts -> !ts.getTravelDate().isEqual(today) || !ts.getDepartureTime().isBefore(nowTime))
                .collect(Collectors.toList());
    }
}
