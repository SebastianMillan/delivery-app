package com.deliverysl.luxurydelivery.order.model;

import com.deliverysl.luxurydelivery.utils.ActivableEntity;
import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.user.model.Employee;
import com.deliverysl.luxurydelivery.user.model.Rider;
import com.deliverysl.luxurydelivery.orderline.model.Orderline;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(
        name = "orders",
        uniqueConstraints = @UniqueConstraint(columnNames = {"client_id", "checkout_id"})
)
public class Order extends ActivableEntity {

    @Id
    @GeneratedValue(
            strategy = GenerationType.IDENTITY
    )
    private Long id;
    @Version
    @Column(nullable = false)
    private long version;

    @Column(precision = 19, scale = 2)
    private BigDecimal total;
    @Column(precision = 19, scale = 2)
    private BigDecimal subtotal;
    @Column(precision = 10, scale = 2)
    private BigDecimal deliveryFee;
    @Column(length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    private StateOrder stateOrder;

    @Enumerated(EnumType.STRING)
    private PaymentStatus paymentStatus;
    @Column(nullable = false)
    @ColumnDefault("false")
    private boolean verifiedPayment;

    private Instant createDate;
    private Instant acceptBy;
    private Instant estimatedFrom;
    private Instant estimatedUntil;
    private Instant riderAcceptedAt;
    @Column(length = 240)
    private String pickupAddress;
    @Column(length = 160)
    private String deliveryStreet;
    @Column(length = 80)
    private String deliveryCity;
    @Column(length = 5)
    private String deliveryPostalCode;
    @Column(length = 300)
    private String deliveryInstructions;
    @Column(length = 300)
    private String preparationNote;
    @Column(length = 300)
    private String openIncident;
    private UUID checkoutId;
    @Column(length = 64)
    private String checkoutFingerprint;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "restaurant_id")
    private Restaurant restaurant;

    @OneToMany(
            mappedBy = "order",
            cascade = CascadeType.PERSIST
    )
    @Builder.Default
    @OrderBy("id ASC")
    private List<Orderline> orderlineList = new ArrayList<>();

    @OneToMany(mappedBy = "order", cascade = CascadeType.PERSIST)
    @Builder.Default
    @OrderBy("id ASC")
    private List<OrderEvent> history = new ArrayList<>();

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "employee_id")
    private Employee employee;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "rider_id")
    private Rider rider;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id")
    private Client client;

    public void addOrderline(Orderline orderline) {
        this.orderlineList.add(orderline);
        orderline.setOrder(this);
    }

    public void addEvent(OrderEvent event) {
        history.add(event);
        event.setOrder(this);
    }
}
