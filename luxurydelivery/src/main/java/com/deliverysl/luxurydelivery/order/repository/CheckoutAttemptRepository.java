package com.deliverysl.luxurydelivery.order.repository;

import com.deliverysl.luxurydelivery.order.model.CheckoutAttempt;
import com.deliverysl.luxurydelivery.order.model.CheckoutAttempt.Status;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface CheckoutAttemptRepository extends JpaRepository<CheckoutAttempt, UUID> {
    @Query("select a.clientId from CheckoutAttempt a where a.id = :id")
    Optional<Long> findClientId(UUID id);

    Optional<CheckoutAttempt> findByIdAndClientId(UUID id, Long clientId);

    Optional<CheckoutAttempt> findByClientIdAndIdempotencyKey(Long clientId, UUID key);

    Optional<CheckoutAttempt> findByClientIdAndCartRevisionAndStatusIn(Long clientId, UUID revision,
                                                                      Set<Status> statuses);

    @Modifying
    @Query("""
            update CheckoutAttempt a set a.refundStatus = REFUND_PENDING
            where a.orderId = :orderId and a.status = COMPLETED and a.refundStatus = NONE
            """)
    void markRefundPending(Long orderId);
}
