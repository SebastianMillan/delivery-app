package com.deliverysl.luxurydelivery.order.repository;

import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.utils.BaseRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends BaseRepository<Order, Long> {

    Optional<Order> findByClientIdAndCheckoutId(Long clientId, UUID checkoutId);

    @EntityGraph(attributePaths = "restaurant")
    Optional<Order> findFirstByClientIdAndActiveTrueAndStateOrderNotInOrderByCreateDateDescIdDesc(
            Long clientId, Collection<StateOrder> closedStates);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findForUpdate(Long id);

    @EntityGraph(attributePaths = "restaurant")
    @Query("""
            select o from Order o
            where (:admin = true or o.client.id = :clientId or o.restaurant.id = :restaurantId or o.rider.id = :riderId)
              and (:state is null or o.stateOrder = :state)
              and (:activeOnly = false or o.active = true)
            """)
    Page<Order> findVisible(boolean admin, Long clientId, Long restaurantId, Long riderId, StateOrder state,
                            boolean activeOnly, Pageable pageable);
}
