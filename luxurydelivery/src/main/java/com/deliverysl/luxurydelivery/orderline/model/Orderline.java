package com.deliverysl.luxurydelivery.orderline.model;

import com.deliverysl.luxurydelivery.utils.ActivableEntity;
import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.product.model.Product;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
public class Orderline extends ActivableEntity {

    @Id
    @GeneratedValue(
            strategy = GenerationType.IDENTITY
    )
    private Long id;

    private int quantity;
    @Column(precision = 19, scale = 2)
    private BigDecimal subtotal;
    private String productName;
    @Column(precision = 19, scale = 2)
    private BigDecimal unitPrice;

    @ElementCollection
    @CollectionTable(name = "orderline_allergen_snapshot", joinColumns = @JoinColumn(name = "orderline_id"))
    @Column(name = "allergen_name", nullable = false)
    @OrderBy
    @Builder.Default
    private List<String> allergenNames = new ArrayList<>();

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "product_id"
    )
    private Product product;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "orders_id"
    )
    private Order order;

}
