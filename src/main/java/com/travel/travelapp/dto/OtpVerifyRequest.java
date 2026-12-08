package com.travel.travelapp.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class OtpVerifyRequest {

    @NotNull
    private UUID challengeId;

    @NotBlank
    @Pattern(regexp = "\\d{6}", message = "Enter the 6-digit code")
    private String code;
}
