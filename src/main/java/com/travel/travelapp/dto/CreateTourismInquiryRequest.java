package com.travel.travelapp.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class CreateTourismInquiryRequest {

    @NotBlank
    @Size(max = 100)
    private String contactName;

    @NotBlank
    @Size(max = 20)
    private String contactPhone;

    @NotBlank
    @Size(max = 100)
    private String circuit;

    private Integer distanceKm;

    @NotNull
    private LocalDate travelDate;

    @NotNull
    @Min(1)
    @Max(36)
    private Integer groupSize;

    @Size(max = 500)
    private String message;
}
