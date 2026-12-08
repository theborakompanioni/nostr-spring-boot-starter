package org.tbk.nostr.example.relay.domain.event;

import org.jmolecules.ddd.integration.AssociationResolver;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.PagingAndSortingRepository;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;

public interface EventEntities extends JpaRepository<EventEntity, EventEntity.EventEntityId>,
        PagingAndSortingRepository<EventEntity, EventEntity.EventEntityId>,
        JpaSpecificationExecutor<EventEntity>,
        AssociationResolver<EventEntity, EventEntity.EventEntityId> {

    @Modifying(flushAutomatically = true)
    @Query("update EventEntity e set e.deletedAt = :deletedAt where e.id.id in :ids and e.deletedAt is null")
    int markDeleted(@Param("ids") Collection<String> ids, @Param("deletedAt") Instant deletedAt);

    @Modifying(flushAutomatically = true)
    @Query("update EventEntity e set e.expiresAt = :expiresAt where e.id.id = :id")
    int markExpiresAt(@Param("id") String id, @Param("expiresAt") Instant expiresAt);
}
