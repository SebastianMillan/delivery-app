package com.deliverysl.luxurydelivery.user.repository;

import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.utils.BaseRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface UserRepository extends BaseRepository<User,Long> {

    Optional<User> findByUsername(String username);

    @Query("select link.user.id from ExternalIdentity link where link.issuer = :issuer and link.subject = :subject")
    Optional<Long> findLinkedUserId(String issuer, String subject);

    @Query(value = "select id from usuario where id = :id for update", nativeQuery = true)
    Optional<Long> lockIdentity(Long id);
}
