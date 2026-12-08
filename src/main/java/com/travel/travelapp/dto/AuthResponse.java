package com.travel.travelapp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.travel.travelapp.entity.UserRole;
import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class AuthResponse {
    private String token;
    private String tokenType;
    private Long userId;
    private String name;
    private String email;
    private UserRole role;

    /** Set only by the email-code login: true when this login created the account. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean newUser;
}
