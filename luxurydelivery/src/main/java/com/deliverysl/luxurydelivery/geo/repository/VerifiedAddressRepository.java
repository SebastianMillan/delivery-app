package com.deliverysl.luxurydelivery.geo.repository;

import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage.VerifiedPoint;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver.VerifiedAddress;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
@Profile("postgres & geo-sandbox")
@RequiredArgsConstructor
public class VerifiedAddressRepository {

    private final JdbcClient jdbc;

    public void insert(long customerId, VerifiedAddress address) {
        jdbc.sql("""
                INSERT INTO delivery.verified_delivery_address
                    (id, client_id, street, city, postal_code, instructions, longitude, latitude)
                VALUES (:id, :clientId, :street, :city, :postalCode, :instructions, :longitude, :latitude)
                """)
                .param("id", address.addressId())
                .param("clientId", customerId)
                .param("street", address.street())
                .param("city", address.city())
                .param("postalCode", address.postalCode())
                .param("instructions", address.instructions())
                .param("longitude", address.point().longitude())
                .param("latitude", address.point().latitude())
                .update();
    }

    public Optional<VerifiedAddress> findOwned(UUID addressId, long customerId) {
        return jdbc.sql("""
                SELECT street, city, postal_code, instructions, longitude, latitude
                FROM delivery.verified_delivery_address
                WHERE id = :id AND client_id = :clientId
                """)
                .param("id", addressId)
                .param("clientId", customerId)
                .query((row, index) -> new VerifiedAddress(addressId, row.getString("street"),
                        row.getString("city"), row.getString("postal_code"), row.getString("instructions"),
                        new VerifiedPoint(row.getDouble("longitude"), row.getDouble("latitude"))))
                .optional();
    }
}
