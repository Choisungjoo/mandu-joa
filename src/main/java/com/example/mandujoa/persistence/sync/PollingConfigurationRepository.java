package com.example.mandujoa.persistence.sync;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Leases and due configurations are SQL in {@code SyncStore} (ADR 0005), never entity state. */
public interface PollingConfigurationRepository extends JpaRepository<PollingConfiguration, UUID> {

    List<PollingConfiguration> findByConnectedAccountId(UUID connectedAccountId);
}
