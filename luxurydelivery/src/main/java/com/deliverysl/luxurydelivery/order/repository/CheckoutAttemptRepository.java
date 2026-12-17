package com.deliverysl.luxurydelivery.order.repository;

import com.deliverysl.luxurydelivery.order.model.CheckoutAttempt;
import com.deliverysl.luxurydelivery.order.model.CheckoutAttempt.Status;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface CheckoutAttemptRepository extends JpaRepository<CheckoutAttempt, UUID> {
    Optional<CheckoutAttempt> findByIdAndClientId(UUID id, Long clientId);

    Optional<CheckoutAttempt> findByClientIdAndIdempotencyKey(Long clientId, UUID key);

    Optional<CheckoutAttempt> findByClientIdAndCartRevisionAndStatusIn(Long clientId, UUID revision,
                                                                      Set<Status> statuses);
}
