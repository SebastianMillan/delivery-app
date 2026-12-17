package com.deliverysl.luxurydelivery.user.model;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Entity
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "role"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GlobalRoleGrant {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccessRole role;

    public GlobalRoleGrant(Long userId, AccessRole role) {
        this.userId = userId;
        this.role = role;
    }
}
