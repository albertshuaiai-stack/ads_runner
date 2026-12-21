package com.admire.cars.runner.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 一个广告系列的广告组同步配置 (关键词 / RSA / 站内链接 / 否定词), 供手动 Ad Sync 脚本拉取
 * One campaign's ad-group sync payload (keywords / RSA / sitelinks / negatives) for the manual Ad Sync script
 */
@Entity
@Table(name = "ADS_SYNC_CONFIG", uniqueConstraints = @UniqueConstraint(
        name = "UK_ADS_SYNC_CONFIG_OWNER_CAMPAIGN", columnNames = {"ADS_OWNER", "CAMPAIGN_NAME"}))
@Getter
@Setter
public class AdsSyncConfig {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "ID")
    private Long id;

    @Column(name = "ADS_OWNER", nullable = false, length = 64)
    private String adsOwner;

    @Column(name = "CAMPAIGN_NAME", nullable = false, length = 128)
    private String campaignName;

    @Column(name = "OFFER_ID", length = 64)
    private String offerId;

    @Column(name = "COUNTRY", length = 8)
    private String country;

    @Lob
    @Column(name = "PAYLOAD", nullable = false, columnDefinition = "LONGTEXT")
    private String payload;

    @Column(name = "SOURCE_GENERATED_AT", length = 64)
    private String sourceGeneratedAt;

    @Column(name = "LAST_SYNC_STATUS", length = 16)
    private String lastSyncStatus;

    @Column(name = "LAST_SYNC_MESSAGE", length = 512)
    private String lastSyncMessage;

    @Column(name = "LAST_SYNC_AT")
    private LocalDateTime lastSyncAt;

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
