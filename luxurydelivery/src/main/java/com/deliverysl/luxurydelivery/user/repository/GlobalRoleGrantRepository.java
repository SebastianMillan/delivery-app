package com.deliverysl.luxurydelivery.user.repository;

import com.deliverysl.luxurydelivery.user.model.AccessRole;
import com.deliverysl.luxurydelivery.user.model.GlobalRoleGrant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GlobalRoleGrantRepository extends JpaRepository<GlobalRoleGrant, UUID> {
    List<GlobalRoleGrant> findByUserId(Long userId);

    Optional<GlobalRoleGrant> findByUserIdAndRole(Long userId, AccessRole role);
}
