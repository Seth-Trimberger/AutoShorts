package com.autoshorts.scraper.Model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;

@Entity
@Table(name = "stories")
@Data // Lombok: Generates Getters, Setters, toString, etc.
@NoArgsConstructor
@AllArgsConstructor
public class Story {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Reddit post ID for scraped stories, generated from the content for pasted stories.
    @Column(unique = true, nullable = false)
    private String redditId;

    @Column(unique = true, length = 64)
    private String contentFingerprint;

    private String title;

    private String author;

    // "TEXT" allows for long stories, standard String only allows 255 characters
    @Column(columnDefinition = "TEXT")
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AssetStatus assetStatus = AssetStatus.PENDING;

    private String audioPath;
    private String requestedVoice;
    private String background;
    private String renderedBackground;

    @Column(columnDefinition = "TEXT")
    private String backgroundCredit;

    public String creditedCaption(String caption) {
        if (backgroundCredit == null || backgroundCredit.isBlank()) return caption;
        String base = caption.stripTrailing();
        if (base.equals(backgroundCredit) || base.endsWith("\n" + backgroundCredit)) return base;
        String result = base.isEmpty() ? backgroundCredit : base + "\n\n" + backgroundCredit;
        if (result.length() > 2200) throw new IllegalArgumentException(
            "Shorten the caption to leave room for the gameplay credit."
        );
        return result;
    }
    private Integer fontSize;
    private Integer margin;
    private Boolean crop;
    private String color;
    private Integer parts;
    private Integer attempts;
    private java.time.Instant retryAt;
    private Boolean immediate;
    private java.time.Instant createdAt = java.time.Instant.now();

    public void configure(StudioSettings options) {
        requestedVoice = options.getVoice();
        background = options.getBackground();
        fontSize = options.getFontSize();
        margin = options.getMargin();
        crop = options.isCrop();
        color = options.getColor();
    }

    private String videoPath;

    private String ttsVoice;

    @Column(columnDefinition = "TEXT")
    private String errorMessage;
}
