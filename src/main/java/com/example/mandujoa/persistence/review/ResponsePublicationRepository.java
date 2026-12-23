package com.example.mandujoa.persistence.review;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ResponsePublicationRepository extends JpaRepository<ResponsePublication, UUID> {
    Optional<ResponsePublication> findByIdempotencyKey(String idempotencyKey);
}
