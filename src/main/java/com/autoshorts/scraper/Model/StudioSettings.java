package com.autoshorts.scraper.Model;

import jakarta.persistence.*;
import lombok.Data;

@Data
@Entity
public class StudioSettings {

    @Id
    private Long id = 1L;

    private boolean automation = true;
    private int startHour = 9;
    private int endHour = 21;
    private int dailyImports = 9;
    private int intervalMinutes = 30;
    private String communities = "";
    private String voice = "";
    private String background = "";
    // Older installations have a non-null column. Write zero without exposing a duration option.
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "part_seconds")
    private int legacyPartSeconds;

    @PostLoad
    private void resetLegacyDuration() {
        legacyPartSeconds = 0;
    }
    private int fontSize = 28;
    private int margin = 120;
    private String color = "white";
    private boolean crop;
}
