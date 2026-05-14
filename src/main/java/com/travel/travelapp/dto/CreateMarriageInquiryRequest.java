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
public class CreateMarriageInquiryRequest {

    @NotBlank
    @Size(max = 100)
    private String contactName;

    @NotBlank
    @Size(max = 20)
    private String contactPhone;

    @NotBlank
    @Size(max = 200)
    private String pickupLocation;

    @NotBlank
    @Size(max = 200)
    private String dropLocation;

    @NotNull
    @Min(1)
    @Max(175)
    private Integer distanceKm;

    @NotNull
    private LocalDate weddingDate;

    @Size(max = 500)
    private String message;
}
