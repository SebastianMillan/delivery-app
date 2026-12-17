package com.deliverysl.luxurydelivery.user.repository;

import com.deliverysl.luxurydelivery.user.model.AccessInvitation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;
import java.util.UUID;

public interface AccessInvitationRepository extends JpaRepository<AccessInvitation, UUID> {
    @Query("select i.issuerId from AccessInvitation i where i.id = :id and i.userId = :userId")
    Optional<Long> findIssuer(UUID id, Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from AccessInvitation i where i.id = :id")
    Optional<AccessInvitation> findForUpdate(UUID id);
}
