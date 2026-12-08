package com.travel.travelapp.dto;

import com.travel.travelapp.entity.OtpChannel;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class OtpRequest {

    @NotNull
    private OtpChannel channel;

    @NotBlank
    @Size(max = 120)
    private String destination;

    /** Turnstile token; required only when the bot check is enabled. Cloudflare caps it at 2048 chars. */
    @Size(max = 2048)
    private String captchaToken;
}
