package com.autoshorts.scraper.repository;

import com.autoshorts.scraper.Model.StudioSettings;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SettingsRepository extends JpaRepository<StudioSettings, Long> {
    default StudioSettings current() {
        return findById(1L).orElseGet(StudioSettings::new);
    }
}
