package com.deliverysl.luxurydelivery.order.repository;

import com.deliverysl.luxurydelivery.order.model.CheckoutQuote;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface CheckoutQuoteRepository extends JpaRepository<CheckoutQuote, UUID> {
    Optional<CheckoutQuote> findByIdAndClientId(UUID id, Long clientId);
}
