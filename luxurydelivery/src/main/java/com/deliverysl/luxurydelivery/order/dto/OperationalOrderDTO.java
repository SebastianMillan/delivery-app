package com.deliverysl.luxurydelivery.order.dto;

import com.deliverysl.luxurydelivery.order.model.StateOrder;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

@Schema(oneOf = {OperationalOrderDTO.Kitchen.class, OperationalOrderDTO.Dispatch.class}, discriminatorProperty = "view")
public sealed interface OperationalOrderDTO permits OperationalOrderDTO.Kitchen, OperationalOrderDTO.Dispatch {
    enum View { CLIENT, KITCHEN, DISPATCH, RIDER, SUPPORT }

    enum DispatchStatus { UNASSIGNED, ASSIGNED, CLOSED }

    record Line(String productId, String name, int quantity) {}

    record Kitchen(String orderId, String restaurantId, StateOrder state, long version, Instant createdAt,
                   View view, List<String> availableActions, List<Line> lines, Instant acceptBy)
            implements OperationalOrderDTO {}

    record Dispatch(String orderId, String restaurantId, StateOrder state, long version, Instant createdAt,
                    View view, List<String> availableActions, DispatchStatus dispatchStatus)
            implements OperationalOrderDTO {}

    record Page(List<OperationalOrderDTO> items, int page, int size, boolean hasNext) {}
}
