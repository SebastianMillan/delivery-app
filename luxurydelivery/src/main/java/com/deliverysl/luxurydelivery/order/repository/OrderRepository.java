package com.deliverysl.luxurydelivery.order.repository;

import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.utils.BaseRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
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

    @Query(value = """
            select * from orders
            where state_order = 'PENDING' and verified_payment and payment_status = 'CAPTURED'
                and accept_by <= :now
            order by accept_by, id
            limit :batchSize for update skip locked
            """, nativeQuery = true)
    List<Order> findDueForUpdate(Instant now, int batchSize);

    @EntityGraph(attributePaths = "restaurant")
    @Query("""
            select o from Order o
            where (:admin = true or o.client.id = :clientId or o.restaurant.id = :restaurantId or o.rider.id = :riderId)
              and (:state is null or o.stateOrder = :state)
              and (:activeOnly = false or o.active = true)
            """)
    Page<Order> findVisible(boolean admin, Long clientId, Long restaurantId, Long riderId, StateOrder state,
                            boolean activeOnly, Pageable pageable);

    @Query("""
            select o from Order o
            where o.active = true and o.restaurant.active = true and o.restaurant.id in :restaurantIds
              and o.stateOrder in :states and (:orderId is null or o.id = :orderId)
              and (o.stateOrder <> PENDING
                   or (o.verifiedPayment = true and o.paymentStatus = CAPTURED)
                   or (:simulatedPayment = true and o.verifiedPayment = false and o.paymentStatus = AUTHORIZED))
            """)
    Slice<Order> findOperational(Collection<Long> restaurantIds, Collection<StateOrder> states, Long orderId,
                                 boolean simulatedPayment, Pageable pageable);

    @EntityGraph(attributePaths = {"orderlineList", "orderlineList.product"})
    List<Order> findAllByIdIn(Collection<Long> ids);
}
