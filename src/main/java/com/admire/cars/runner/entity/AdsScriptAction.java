package com.admire.cars.runner.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Google Ads 脚本要执行的一条操作; PROPOSED 要人工批准, APPROVED 才会下发给脚本
 * One action for the Google Ads script; PROPOSED needs approval, only APPROVED is sent to the script
 */
@Entity
@Table(name = "ADS_SCRIPT_ACTION")
@Getter
@Setter
public class AdsScriptAction {

    public static final String TYPE_PAUSE_CAMPAIGN = "PAUSE_CAMPAIGN";
    public static final String TYPE_ADD_NEGATIVE = "ADD_NEGATIVE";

    public static final String MATCH_PHRASE = "PHRASE";
    public static final String MATCH_EXACT = "EXACT";

    public static final String STATUS_PROPOSED = "PROPOSED";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_APPLIED = "APPLIED";
    // 脚本发现已经是目标状态 (已暂停 / 否定词已存在) / the script found it already done
    public static final String STATUS_SKIPPED = "SKIPPED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_REJECTED = "REJECTED";

    public static final String SOURCE_ADVISOR_STOP = "ADVISOR_STOP";
    public static final String SOURCE_SEARCH_TERM = "SEARCH_TERM";
    public static final String SOURCE_PIPELINE = "PIPELINE";
    public static final String SOURCE_MANUAL = "MANUAL";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "ID")
    private Long id;

    @Column(name = "ADS_OWNER", nullable = false, length = 64)
    private String adsOwner;

    @Column(name = "CAMPAIGN_NAME", nullable = false, length = 128)
    private String campaignName;

    @Column(name = "ACTION_TYPE", nullable = false, length = 32)
    private String actionType;

    @Column(name = "KEYWORD_TEXT", length = 255)
    private String keywordText;

    @Column(name = "MATCH_TYPE", length = 16)
    private String matchType;

    @Column(name = "SOURCE", nullable = false, length = 32)
    private String source;

    @Column(name = "REASON", length = 512)
    private String reason;

    @Column(name = "STATUS", nullable = false, length = 16)
    private String status;

    @Column(name = "RESULT_MESSAGE", length = 512)
    private String resultMessage;

    @Column(name = "APPROVED_AT")
    private LocalDateTime approvedAt;

    @Column(name = "APPLIED_AT")
    private LocalDateTime appliedAt;

    // 脚本最近一次拿到/预览这条操作的时间 / last time the script fetched or previewed it
    @Column(name = "LAST_SEEN_AT")
    private LocalDateTime lastSeenAt;

    @Column(name = "CREATE_DATE", nullable = false)
    private LocalDateTime createDate;

    @Column(name = "UPDATE_DATE")
    private LocalDateTime updateDate;

    @PrePersist
    protected void onCreate() {
        createDate = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updateDate = LocalDateTime.now();
    }
}
