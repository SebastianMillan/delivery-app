package com.deliverysl.luxurydelivery.product.repository;

import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.utils.BaseRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ProductRepository extends BaseRepository<Product, Long> {

    @EntityGraph(attributePaths = {"category.restaurant", "allergensList"})
    @Query("select p from Product p where p.id in :ids")
    List<Product> findForQuote(Collection<Long> ids);

    @EntityGraph(attributePaths = {"category", "allergensList"})
    @Query("""
            select p from Product p join p.category c
            where c.restaurant.id in :restaurantIds and c.active = true and p.active = true and p.price >= 0
              and p.menuStatus = com.deliverysl.luxurydelivery.product.model.MenuStatus.PUBLISHED
            order by c.name, p.name, p.id
            """)
    List<Product> findForCustomerCatalog(Collection<Long> restaurantIds);

    @EntityGraph(attributePaths = "category")
    Slice<Product> findByCategoryRestaurantIdAndNameContainingIgnoreCase(Long restaurantId, String name, Pageable page);

    @EntityGraph(attributePaths = "category")
    Slice<Product> findByCategoryRestaurantId(Long restaurantId, Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Product> findByIdAndCategoryRestaurantId(Long id, Long restaurantId);
}
