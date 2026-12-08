package com.travel.travelapp.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

@Getter
@Setter
@Entity
@Table(name = "app_users")
public class AppUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 80)
    private String name;

    @Column(nullable = false, unique = true, length = 120)
    private String email;

    @Column(nullable = false, length = 120)
    @JsonIgnore
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UserRole role;

    @Column(nullable = false)
    private Boolean active = true;

    /** LOCAL or GOOGLE — null treated as LOCAL for legacy rows */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private AuthProvider provider = AuthProvider.LOCAL;

    /** Google subject (sub) identifier */
    @Column(length = 100)
    private String googleId;

    /** URL of the user's Google profile picture */
    @Column(length = 500)
    private String profilePicture;

    /** Reserved for mobile login: +91XXXXXXXXXX. */
    @Column(unique = true, length = 15)
    private String phone;

    /** True once the user proved the address (email code or Google). Existing rows default to false. */
    @ColumnDefault("false")
    @Column
    private Boolean emailVerified = false;

    @Column(length = 120)
    @JsonIgnore
    private String passwordResetToken;

    @Column
    @JsonIgnore
    private LocalDateTime passwordResetTokenExpiresAt;

    /** Returns true if this account was created via Google OAuth2. */
    public boolean isGoogleUser() {
        return AuthProvider.GOOGLE.equals(provider);
    }
}
