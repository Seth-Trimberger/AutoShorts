package com.autoshorts.scraper.repository;

import com.autoshorts.scraper.Model.Publication;
import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface PublicationRepository extends JpaRepository<Publication, Long> {
    boolean existsByPlatformAndStatusIn(String platform, List<String> statuses);
    @Query("""
        select p from Publication p
        where p.status = 'SCHEDULED' and p.platform = :platform
          and coalesce(p.retryAt, p.scheduledAt) <= :now
        order by coalesce(p.retryAt, p.scheduledAt), p.id
        """)
    List<Publication> due(String platform, Instant now, Pageable page);
    List<Publication> findByStatus(String status);
    List<Publication> findByStoryIdAndStatusNot(Long storyId, String status);
    boolean existsByStoryIdAndStatusIn(Long id, List<String> states);
}
