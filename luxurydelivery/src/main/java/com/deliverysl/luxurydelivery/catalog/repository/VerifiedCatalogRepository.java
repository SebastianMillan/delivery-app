package com.deliverysl.luxurydelivery.catalog.repository;

import com.deliverysl.luxurydelivery.catalog.dto.PublicCatalog.DeliveryStatus;
import com.deliverysl.luxurydelivery.catalog.dto.PublicCatalog.RestaurantSummary;
import com.deliverysl.luxurydelivery.coverage.repository.CoverageRepository;
import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage.VerifiedPoint;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.Instant;

import static com.deliverysl.luxurydelivery.utils.DefaultsIds.DEFAULT_RESTAURANT_ID;
import static com.deliverysl.luxurydelivery.utils.DefaultsIds.DEFAULT_TYPE_ID;

@Repository
@Profile("postgres")
@RequiredArgsConstructor
public class VerifiedCatalogRepository {
    private final CoverageRepository coverage;

    public Slice<RestaurantSummary> findRestaurants(VerifiedPoint point, Instant now, Long typeId, String search,
                                                    Pageable pageable) {
        var rows = coverage.queryAt("""
                SELECT r.id, r.name, r.description, r.location, r.avatar, r.rating, t.id AS type_id, t.name AS cuisine,
                       CAST(z.fee * 100 AS bigint) AS fee_minor, z.lead_minutes
                FROM delivery.restaurant r
                """ + CoverageRepository.POLICY_AT_DESTINATION + """
                LEFT JOIN delivery.type t ON t.id = r.type_id AND t.active AND t.id <> :defaultTypeId
                WHERE r.active AND r.id <> :defaultRestaurantId AND z.fee IS NOT NULL
                  AND (:typeId IS NULL OR t.id = :typeId)
                  AND (:search = '' OR strpos(lower(r.name), lower(:search)) > 0)
                  AND EXISTS (
                    SELECT 1 FROM delivery.category c JOIN delivery.product item ON item.category_id = c.id
                    WHERE c.restaurant_id = r.id AND c.active AND item.active
                      AND item.menu_status = 'PUBLISHED' AND item.price BETWEEN 0 AND 90071992547409.91
                  )
                ORDER BY r.name, r.id
                LIMIT :limit OFFSET :offset
                """, point.longitude(), point.latitude(), now)
                .param("defaultTypeId", DEFAULT_TYPE_ID)
                .param("defaultRestaurantId", DEFAULT_RESTAURANT_ID)
                .param("typeId", typeId, Types.BIGINT)
                .param("search", search)
                .param("limit", pageable.getPageSize() + 1)
                .param("offset", pageable.getOffset())
                .query((row, index) -> new RestaurantSummary(row.getString("id"), row.getString("name"),
                        row.getString("description"), row.getString("location"), row.getString("avatar"),
                        row.getString("type_id"), row.getString("cuisine"), row.getDouble("rating"),
                        DeliveryStatus.OPEN, row.getLong("fee_minor"), row.getInt("lead_minutes")))
                .list();
        int size = pageable.getPageSize();
        return new SliceImpl<>(rows.subList(0, Math.min(size, rows.size())), pageable, rows.size() > size);
    }
}
