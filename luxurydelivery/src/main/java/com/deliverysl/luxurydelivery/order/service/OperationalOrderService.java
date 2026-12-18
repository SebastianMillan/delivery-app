package com.deliverysl.luxurydelivery.order.service;

import com.deliverysl.luxurydelivery.order.dto.OperationalOrderDTO;
import com.deliverysl.luxurydelivery.order.dto.OperationalOrderDTO.View;
import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.order.mapper.OrderMapper;
import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.order.repository.OrderRepository;
import com.deliverysl.luxurydelivery.user.dto.AccessScope;
import com.deliverysl.luxurydelivery.user.model.AccessPermission;
import com.deliverysl.luxurydelivery.user.model.AccessRole;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static com.deliverysl.luxurydelivery.order.model.StateOrder.*;
import static com.deliverysl.luxurydelivery.user.model.AccessPermission.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OperationalOrderService {
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "createDate", "id");
    private static final Set<StateOrder> KITCHEN_QUEUE = Set.of(PENDING, IN_KITCHEN, READY);
    private static final Set<StateOrder> DISPATCH_QUEUE = Set.of(IN_KITCHEN, READY, ON_DELIVERY);

    private final OrderRepository orders;
    private final OrderMapper mapper;
    private final AccessScopeService access;
    private final OrderService commands;

    @Value("${app.orders.simulated-payment:false}")
    private boolean simulatedPayment;

    public OperationalOrderDTO.Page list(User actor, View view, Long restaurantId, StateOrder state, int page, int size) {
        var scope = access.resolve(actor.getId());
        var restaurants = visibleRestaurants(scope, view);
        if (restaurantId != null) {
            if (!restaurants.contains(restaurantId)) {
                throw notFound();
            }
            restaurants = List.of(restaurantId);
        }

        var pageable = PageRequest.of(page, size, NEWEST_FIRST);
        if (pageable.getOffset() > Integer.MAX_VALUE) {
            throw new OrderWorkflowException(HttpStatus.BAD_REQUEST, "request.invalid-page", "La página excede el límite.");
        }
        var defaultStates = view == View.KITCHEN ? KITCHEN_QUEUE : DISPATCH_QUEUE;
        var states = state == null ? defaultStates : Set.of(state);
        var slice = orders.findOperational(restaurants, states, null, simulatedPayment, pageable);
        fetchKitchenLines(view, slice.getContent());
        var items = slice.stream().map(order -> response(order, view, scope)).toList();
        return new OperationalOrderDTO.Page(items, page, size, slice.hasNext());
    }

    public OperationalOrderDTO detail(User actor, View view, Long orderId) {
        var scope = access.resolve(actor.getId());
        var restaurants = visibleRestaurants(scope, view);
        var matches = orders.findOperational(restaurants, EnumSet.allOf(StateOrder.class), orderId, simulatedPayment,
                PageRequest.of(0, 1));
        Order order = matches.stream().findFirst().orElseThrow(this::notFound);
        fetchKitchenLines(view, matches.getContent());
        return response(order, view, scope);
    }

    public boolean canReadUpdates(long actorId, long restaurantId) {
        return access.resolve(actorId).memberships().stream()
                .filter(membership -> membership.restaurantId() == restaurantId)
                .anyMatch(membership -> canRead(membership, ORDERS_KITCHEN) || canRead(membership, DISPATCH_WRITE));
    }

    private List<Long> visibleRestaurants(AccessScope scope, View view) {
        var requiredPermission = switch (view) {
            case KITCHEN -> ORDERS_KITCHEN;
            case DISPATCH -> DISPATCH_WRITE;
            default -> throw new AccessDeniedException("Vista operativa no disponible.");
        };
        var restaurants = scope.memberships().stream()
                .filter(membership -> canRead(membership, requiredPermission))
                .map(AccessScope.Membership::restaurantId)
                .toList();
        if (restaurants.isEmpty()) {
            throw new AccessDeniedException("Tu cuenta no tiene acceso a esta vista operativa.");
        }
        return restaurants;
    }

    private boolean canRead(AccessScope.Membership membership, AccessPermission permission) {
        var permissions = membership.permissions();
        return membership.restaurantId() != DefaultsIds.DEFAULT_RESTAURANT_ID
                && (permissions.contains(permission)
                || (membership.roles().contains(AccessRole.RESTAURANT_ADMIN) && permissions.contains(ORDERS_READ)));
    }

    private void fetchKitchenLines(View view, List<Order> page) {
        if (view == View.KITCHEN && !page.isEmpty()) {
            // Fetch to-many lines after pagination; a join on the page query would paginate rows instead of orders.
            orders.findAllByIdIn(page.stream().map(Order::getId).toList());
        }
    }

    private OperationalOrderDTO response(Order order, View view, AccessScope scope) {
        if (view == View.DISPATCH) {
            return mapper.toDispatch(order);
        }
        var actions = scope.permitsAt(order.getRestaurant().getId(), ORDERS_KITCHEN)
                ? commands.kitchenActions(order) : List.<String>of();
        return mapper.toKitchen(order, actions);
    }

    private OrderWorkflowException notFound() {
        return new OrderWorkflowException(HttpStatus.NOT_FOUND, "order.not-found", "No se ha encontrado el pedido o la sede.");
    }
}
