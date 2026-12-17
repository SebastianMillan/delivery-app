package com.deliverysl.luxurydelivery.restaurant.repository;

import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import com.deliverysl.luxurydelivery.utils.BaseRepository;
import org.springframework.data.jpa.repository.EntityGraph;

import java.util.List;

public interface RestaurantRepository extends BaseRepository<Restaurant,Long> {

    List<Restaurant> findByType_id(Long typeId);

    @EntityGraph(attributePaths = "type")
    List<Restaurant> findByActiveTrueAndDeliveryPostalCodeAndIdNotOrderByNameAscIdAsc(String postalCode, long excludedId);

}
