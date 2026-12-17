package com.deliverysl.luxurydelivery.security.jwt.refresh;

import com.deliverysl.luxurydelivery.user.model.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Optional;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

    Optional<RefreshToken> findByToken(String token);

    boolean existsByIdAndUserIdAndExpiryDateAfter(long id, long userId, Instant now);

    @Modifying
    @Query("delete from RefreshToken r where r.token = :token")
    void revoke(String token);

    @Modifying
    int deleteByUser(User user);
}
