package com.deliverysl.luxurydelivery.user.repository;

import com.deliverysl.luxurydelivery.user.model.AccessRole;
import com.deliverysl.luxurydelivery.user.model.RestaurantMembership;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RestaurantMembershipRepository extends JpaRepository<RestaurantMembership, UUID> {

    @Query("""
            select m from RestaurantMembership m, Restaurant r
            where m.userId = :userId and r.id = m.restaurantId and r.active = true
            order by m.restaurantId
            """)
    List<RestaurantMembership> findActiveByUserId(Long userId);

    Optional<RestaurantMembership> findByUserIdAndRestaurantIdAndRole(Long userId, Long restaurantId, AccessRole role);
}
