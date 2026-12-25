package com.autoshorts.scraper.repository;

import com.autoshorts.scraper.Model.QueueItem;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface QueueRepository extends JpaRepository<QueueItem, Long> {

    // This finds the first (oldest) item where status is 0
    Optional<QueueItem> findFirstByStatusOrderByIdAsc(int status);

    Optional<QueueItem> findFirstByImmediateTrueAndStatusOrderByIdAsc(int status);
    Optional<QueueItem> findByUrl(String url);

    boolean existsByUrl(String url);
}
