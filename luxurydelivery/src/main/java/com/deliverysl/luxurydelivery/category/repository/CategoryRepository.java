package com.deliverysl.luxurydelivery.category.repository;

import com.deliverysl.luxurydelivery.category.model.Category;
import com.deliverysl.luxurydelivery.utils.BaseRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;

import java.util.Optional;

public interface CategoryRepository extends BaseRepository<Category, Long> {
    Optional<Category> findByRestaurantIdAndNoCategoryTrue(Long idRestaurant);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Category> findByIdAndRestaurantIdAndActiveTrue(Long id, Long restaurantId);
}
