package com.deliverysl.luxurydelivery.restaurant.model;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RestaurantDeliveryTests {

    @ParameterizedTest
    @CsvSource({
            "true, 09:00, 22:00, 08:59, false",
            "true, 09:00, 22:00, 09:00, true",
            "true, 09:00, 22:00, 21:59, true",
            "true, 09:00, 22:00, 22:00, false",
            "true, 19:00, 02:00, 19:00, true",
            "true, 19:00, 02:00, 00:01, true",
            "true, 19:00, 02:00, 02:00, false",
            "true, 19:00, 02:00, 14:00, false",
            "true, 00:00, 00:00, 00:00, true",
            "false, 00:00, 00:00, 12:00, false"
    })
    void acceptsOrdersOnlyDuringOpeningHours(boolean accepting, String opensAt, String closesAt,
                                               String time, boolean expected) {
        var delivery = new RestaurantDelivery(accepting, "41001", "Calle de prueba 1",
                LocalTime.parse(opensAt), LocalTime.parse(closesAt), new BigDecimal("4.50"), 35);

        assertEquals(expected, delivery.isOpenAt(LocalTime.parse(time)));
    }
}
