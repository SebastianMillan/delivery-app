package com.deliverysl.luxurydelivery.cart.repository;

import com.deliverysl.luxurydelivery.cart.model.CustomerCart;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface CustomerCartRepository extends JpaRepository<CustomerCart, Long> {
    @Override
    @EntityGraph(attributePaths = "quantities")
    Optional<CustomerCart> findById(Long id);
}
