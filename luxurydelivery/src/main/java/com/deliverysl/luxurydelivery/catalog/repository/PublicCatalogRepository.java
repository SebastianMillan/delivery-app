package com.deliverysl.luxurydelivery.catalog.repository;

import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;

import static com.deliverysl.luxurydelivery.utils.DefaultsIds.DEFAULT_RESTAURANT_ID;
import static com.deliverysl.luxurydelivery.utils.DefaultsIds.DEFAULT_TYPE_ID;

public interface PublicCatalogRepository extends Repository<Restaurant, Long> {
    String PUBLIC_RESTAURANT = "r.active = true and r.id <> " + DEFAULT_RESTAURANT_ID + "L\n";
    // The upper price limit keeps minor units exact in JavaScript.
    String PUBLIC_ITEM = """
            c.active = true and p.active = true and p.price between 0 and 90071992547409.91BD
            and p.menuStatus = com.deliverysl.luxurydelivery.product.model.MenuStatus.PUBLISHED
            """;

    @Query("""
            select r from Restaurant r left join fetch r.type t
            where
            """ + PUBLIC_RESTAURANT
            + """
            and r.delivery.postalCode = :postalCode
            """ + "and (:typeId is null or (t.id = :typeId and t.id <> " + DEFAULT_TYPE_ID + "L and t.active = true))\n" + """
            and (:search = '' or locate(lower(:search), lower(r.name)) > 0)
            and exists (select p.id from Product p join p.category c where c.restaurant = r and
            """ + PUBLIC_ITEM + """
            )
            order by r.name, r.id
            """)
    Slice<Restaurant> findRestaurants(String postalCode, Long typeId, String search, Pageable pageable);

    @Query("""
            select r from Restaurant r left join fetch r.type
            where r.id = :restaurantId and
            """ + PUBLIC_RESTAURANT + """
            and (:postalCode is null or r.delivery.postalCode = :postalCode)
            """)
    Optional<Restaurant> findRestaurant(String postalCode, long restaurantId);

    @Query("""
            select p from Product p join fetch p.category c join c.restaurant r
            where r.id = :restaurantId and
            """ + PUBLIC_RESTAURANT + """
            and (:postalCode is null or r.delivery.postalCode = :postalCode)
            and
            """ + PUBLIC_ITEM + """
            and (:categoryId is null or c.id = :categoryId)
            and (:search = '' or locate(lower(:search), lower(p.name)) > 0)
            order by c.name, p.name, p.id
            """)
    Slice<Product> findMenu(String postalCode, long restaurantId, Long categoryId, String search, Pageable pageable);

    interface AllergenName {
        Long getProductId();
        String getName();
    }

    @Query("""
            select p.id as productId, a.name as name from Product p join p.allergensList a
            where p.id in :productIds and a.name is not null
            order by a.name
            """)
    List<AllergenName> findAllergenNames(List<Long> productIds);
}
