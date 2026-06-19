package com.travel.travelapp.dto;

import com.travel.travelapp.entity.TripSchedule;
import java.util.List;
import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class BulkCreateScheduleResponse {

    private int created;
    private int skipped;
    private List<TripSchedule> schedules;
    private List<String> skippedReasons;
}
