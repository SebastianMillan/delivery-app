package com.deliverysl.luxurydelivery.user.repository;

import com.deliverysl.luxurydelivery.user.model.AccessAudit;
import org.springframework.data.repository.Repository;

import java.util.UUID;

public interface AccessAuditRepository extends Repository<AccessAudit, UUID> {
    AccessAudit save(AccessAudit entry);
}
