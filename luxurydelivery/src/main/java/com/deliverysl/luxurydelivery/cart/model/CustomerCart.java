package com.deliverysl.luxurydelivery.cart.model;

import com.deliverysl.luxurydelivery.user.model.Client;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CustomerCart {

    @Id
    private Long id;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "client_id")
    private Client client;

    @Column(nullable = false)
    private Long restaurantId;

    @Column(nullable = false)
    private UUID revision;

    @ElementCollection
    @CollectionTable(name = "customer_cart_item", joinColumns = @JoinColumn(name = "client_id"))
    @MapKeyColumn(name = "product_id")
    @Column(name = "quantity", nullable = false)
    private Map<Long, Integer> quantities = new HashMap<>();

    public CustomerCart(Client client, Long restaurantId) {
        this.client = client;
        this.restaurantId = restaurantId;
        this.revision = UUID.randomUUID();
    }

    public void changeQuantity(Long productId, int quantity) {
        if (quantity == 0) {
            quantities.remove(productId);
        } else {
            quantities.put(productId, quantity);
        }
        revision = UUID.randomUUID();
    }
}
