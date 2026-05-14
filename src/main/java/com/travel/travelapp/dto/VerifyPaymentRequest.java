package com.travel.travelapp.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class VerifyPaymentRequest {

    @NotBlank
    @Size(max = 100)
    private String paymentSessionId;

    @NotBlank
    @Size(max = 100)
    @JsonAlias("gatewayPaymentReference")
    private String paymentId;
}
