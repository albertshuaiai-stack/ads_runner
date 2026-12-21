package com.admire.cars.runner.util;

import org.springframework.util.StringUtils;

/**
 * 联盟落地页 URL 工具 / Affiliate landing-page URL helpers.
 *
 * <p>ShiftLink.landingPageUrl 必须是 fullUrl 去掉 query/hash 后的 origin+path 片段，
 * 跟踪模板才能用 {lpurl} 替换它、保留后面的联盟参数。历史数据里这个字段常被写成
 * 任务配置的品牌官网地址（带或不带斜杠），与 fullUrl 逐字符对不上，导致生成模板抛 400。
 * 落地页片段一律从 fullUrl 自身推导，避免两个来源不一致。</p>
 */
public final class AffiliateUrlUtil {

    private AffiliateUrlUtil() {}

    /**
     * fullUrl 去掉 query 和 fragment 后的 origin+path，作为要被 {lpurl} 替换的片段。
     * 与 java.net.URI 不同，纯字符串切分不会因联盟链接里的 | 等字符失败。
     */
    public static String landingBase(String fullUrl) {
        if (fullUrl == null) {
            return null;
        }
        int end = fullUrl.length();
        int queryIndex = fullUrl.indexOf('?');
        int fragmentIndex = fullUrl.indexOf('#');
        if (queryIndex >= 0) {
            end = Math.min(end, queryIndex);
        }
        if (fragmentIndex >= 0) {
            end = Math.min(end, fragmentIndex);
        }
        return fullUrl.substring(0, end);
    }

    /**
     * 生成跟踪模板：把 fullUrl 中的落地页片段替换成 {lpurl}。
     * <p>优先用库里存的 landingPageUrl 在 fullUrl 中定位——有些联盟链接把落地页放在 query 参数值里
     * (如 "?url=https://shop.example/p", 模板应为 "?url={lpurl}")，不能简单按域名前缀切分。</p>
     * <p>当存的 landingPageUrl 与 fullUrl 对不上时(历史脏数据: 品牌官网带斜杠 vs 联盟链接无斜杠)，
     * 退回从 fullUrl 推导 origin+path，避免抛 400 且仍能生成正确模板。</p>
     */
    /**
     * 库里存的 landingPageUrl 是否为 fullUrl 的子串(能用于定位模板替换点)。
     * 返回 false 表示该行数据已失配/为空, 生成模板时会走兜底——用于打日志排查"哪些 offer 之前有问题"。
     */
    public static boolean landingBaseMatches(String fullUrl, String storedLandingPageUrl) {
        if (!StringUtils.hasText(fullUrl) || !StringUtils.hasText(storedLandingPageUrl)) {
            return false;
        }
        return fullUrl.indexOf(storedLandingPageUrl) >= 0;
    }

    public static String buildTrackingTemplate(String fullUrl, String storedLandingPageUrl) {
        if (!StringUtils.hasText(fullUrl)) {
            throw new IllegalArgumentException("fullUrl is required to build tracking template");
        }
        String landing = StringUtils.hasText(storedLandingPageUrl) ? storedLandingPageUrl : null;
        int index = landing == null ? -1 : fullUrl.indexOf(landing);
        if (index < 0) {
            // 存值失配(斜杠不一致等): 从 fullUrl 自身推导落地页片段兜底, 不再 fail-fast
            landing = landingBase(fullUrl);
            index = fullUrl.indexOf(landing);
        }
        return fullUrl.substring(0, index) + "{lpurl}" + fullUrl.substring(index + landing.length());
    }
}
