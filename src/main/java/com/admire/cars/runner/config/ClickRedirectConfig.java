package com.admire.cars.runner.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 哪些 Normal 广告系列的跟踪模板先经过 /api/click 中转 (记录 gclid + 关键词). 空 = 都不经过, * = 全部
 * Which Normal campaigns route their tracking template through /api/click (records gclid + keyword). Empty = none, * = all
 */
@Component
public class ClickRedirectConfig {

    private final String baseUrl;
    private final boolean all;
    private final Set<String> campaigns;

    public ClickRedirectConfig(@Value("${tracker.base-url:https://track.lunalvabeau.com}") String baseUrl,
                               @Value("${tracker.click-redirect.campaigns:}") String campaigns) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        Set<String> names = Arrays.stream(campaigns.split(","))
                .map(String::trim).filter(StringUtils::hasText)
                .map(s -> s.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        this.all = names.contains("*");
        this.campaigns = names;
    }

    public boolean enabledFor(String campaignName) {
        return StringUtils.hasText(campaignName)
                && (all || campaigns.contains(campaignName.trim().toLowerCase(Locale.ROOT)));
    }

    // {lpurl} 不在开头时 Google 会转义它, /api/click 收到的 lp 是解码后的最终到达网址
    // Google escapes {lpurl} when it is not at the start, so /api/click receives the decoded final URL as lp
    public String wrap(String clickId) {
        return baseUrl + "/api/click?cid=" + clickId
                + "&gclid={gclid}&kw={keyword}&mt={matchtype}&net={network}&dev={device}&lp={lpurl}";
    }
}
