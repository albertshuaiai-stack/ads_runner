package com.admire.cars.runner.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 经 /api/click 中转的一次真实点击, 带 Google Ads 的 gclid 和关键词
 * One real click through /api/click, with the Google Ads gclid and keyword
 */
@Entity
@Table(name = "ADS_CLICK_HIT")
@Getter
@Setter
public class AdsClickHit {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "ID")
    private Long id;

    @Column(name = "CLICK_ID", nullable = false, length = 64)
    private String clickId;

    @Column(name = "ADS_OWNER", nullable = false, length = 64)
    private String adsOwner;

    @Column(name = "NORMAL_ADS_ID")
    private Long normalAdsId;

    @Column(name = "CAMPAIGN_NAME", length = 128)
    private String campaignName;

    @Column(name = "GCLID", length = 255)
    private String gclid;

    @Column(name = "KEYWORD", length = 255)
    private String keyword;

    // Google Ads {matchtype}: e = 精确, p = 词组, b = 广泛 / e = exact, p = phrase, b = broad
    @Column(name = "MATCH_TYPE", length = 16)
    private String matchType;

    // Google Ads {network}: g = 搜索, s = 搜索合作伙伴, d = 展示 / g = search, s = partners, d = display
    @Column(name = "NETWORK", length = 16)
    private String network;

    @Column(name = "DEVICE", length = 16)
    private String device;

    @Column(name = "HIT_TIME", nullable = false)
    private LocalDateTime hitTime;
}
