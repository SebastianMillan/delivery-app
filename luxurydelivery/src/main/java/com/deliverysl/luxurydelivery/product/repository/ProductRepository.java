package com.deliverysl.luxurydelivery.product.repository;

import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.utils.BaseRepository;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface ProductRepository extends BaseRepository<Product, Long> {

    @EntityGraph(attributePaths = {"category.restaurant", "allergensList"})
    @Query("select p from Product p where p.id in :ids")
    List<Product> findForQuote(Collection<Long> ids);

    @EntityGraph(attributePaths = {"category", "allergensList"})
    @Query("""
            select p from Product p join p.category c
            where c.restaurant.id in :restaurantIds and c.active = true and p.active = true and p.price >= 0
            order by c.name, p.name, p.id
            """)
    List<Product> findForCustomerCatalog(Collection<Long> restaurantIds);
}
