package com.autoshorts.scraper.Model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import java.time.Instant;
import lombok.Data;

@Entity
@Data
public class Publication {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long storyId;
    private int part = 1; // Retained for old rows and rejection of segmented requests.
    private String platform;

    @JsonIgnore
    private String version;

    @Transient
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private boolean previousVersion;

    public boolean completedOnEarlierVersion(String currentVersion) {
        return ("SUBMITTED".equals(status) || "POSTED_MANUALLY".equals(status))
            && version != null && currentVersion != null && !version.equals(currentVersion);
    }

    @Column(unique = true)
    @JsonIgnore
    private String dedupe;

    @Transient
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String accountLabel;

    private Instant scheduledAt;

    // Nullable for publications created before automatic retries were enabled.
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private Integer attempts;

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private Instant retryAt;

    @JsonIgnore
    private String approvedAccount;

    private String status;
    private String title;

    @Column(columnDefinition = "TEXT")
    private String caption;

    private String privacy;
    private Boolean kids;
    private boolean comments;
    private boolean duet;
    private boolean stitch;
    private String creator;
    // A processed draft is not a public post. It needs a separate, explicit publishing decision.
    @JsonIgnore
    private String instagramDraft;
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private Instant draftReadyAt;

    public boolean isInstagramTestable() {
        if (!"Instagram".equals(platform) || remoteId != null || approvedAccount == null) return false;
        // The older uploader put confirmed pre-publish processing errors on an account hold.
        return "FAILED".equals(status) || "IG_TEST_FAILED".equals(status)
            || ("CHECK_ACCOUNT".equals(status) && message != null
                && message.startsWith("Instagram failed while processing the video (")
                && message.contains("subcode 2207077)"));
    }

    private String remoteId;
    private String message;
}
