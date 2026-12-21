package com.admire.cars.runner.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AffiliateUrlUtilTest {

    @Test
    void landingBase_stripsQueryAndFragment() {
        assertEquals("https://www.eufymake.com/",
                AffiliateUrlUtil.landingBase("https://www.eufymake.com/?irclickid=abc&irgwc=1"));
        // Rakuten link: domain has no trailing slash before '?'
        assertEquals("https://www.waterdropfilter.com",
                AffiliateUrlUtil.landingBase("https://www.waterdropfilter.com?utm_source=RAd&ranMID=1"));
        assertEquals("https://www.codemonkey.com/",
                AffiliateUrlUtil.landingBase("https://www.codemonkey.com/"));
        assertEquals("https://x.com/p",
                AffiliateUrlUtil.landingBase("https://x.com/p#frag?x=1"));
    }

    @Test
    void buildTrackingTemplate_keepsQueryAfterLpurl() {
        assertEquals("{lpurl}?irclickid=abc&irgwc=1&afsrc=1",
                AffiliateUrlUtil.buildTrackingTemplate(
                        "https://www.eufymake.com/?irclickid=abc&irgwc=1&afsrc=1",
                        "https://www.eufymake.com/"));
        assertEquals("{lpurl}?utm_source=RAd&utm_medium=affiliate&ranMID=1",
                AffiliateUrlUtil.buildTrackingTemplate(
                        "https://www.waterdropfilter.com?utm_source=RAd&utm_medium=affiliate&ranMID=1",
                        "https://www.waterdropfilter.com"));
    }

    @Test
    void buildTrackingTemplate_mismatchedStoredLandingFallsBackToFullUrl() {
        // stored brand URL has a trailing slash but the Rakuten full_url does not
        assertEquals("{lpurl}?utm_source=RAd&ranMID=1",
                AffiliateUrlUtil.buildTrackingTemplate(
                        "https://www.waterdropfilter.com?utm_source=RAd&ranMID=1",
                        "https://www.waterdropfilter.com/"));
    }

    @Test
    void buildTrackingTemplate_landingInQueryParam() {
        // some networks put the landing page inside a query value, not the URL prefix
        assertEquals("https://example.com/shift?url={lpurl}",
                AffiliateUrlUtil.buildTrackingTemplate(
                        "https://example.com/shift?url=https://example.com/landing",
                        "https://example.com/landing"));
    }

    @Test
    void buildTrackingTemplate_noQueryYieldsBareLpurl() {
        assertEquals("{lpurl}", AffiliateUrlUtil.buildTrackingTemplate(
                "https://www.codemonkey.com/", "https://www.codemonkey.com/"));
    }

    @Test
    void buildTrackingTemplate_rejectsBlankFullUrl() {
        assertThrows(IllegalArgumentException.class,
                () -> AffiliateUrlUtil.buildTrackingTemplate(null, "https://x.com/"));
        assertThrows(IllegalArgumentException.class,
                () -> AffiliateUrlUtil.buildTrackingTemplate("  ", "https://x.com/"));
    }

    @Test
    void landingBaseMatches_detectsStaleOrMissingStoredLanding() {
        // healthy: stored landing is a substring of full_url
        assertEquals(true, AffiliateUrlUtil.landingBaseMatches(
                "https://www.eufymake.com/?irclickid=abc", "https://www.eufymake.com/"));
        assertEquals(true, AffiliateUrlUtil.landingBaseMatches(
                "https://example.com/shift?url=https://example.com/landing", "https://example.com/landing"));
        // stale: trailing slash mismatch, and null -> flagged for the WARN log
        assertEquals(false, AffiliateUrlUtil.landingBaseMatches(
                "https://www.waterdropfilter.com?utm_source=RAd", "https://www.waterdropfilter.com/"));
        assertEquals(false, AffiliateUrlUtil.landingBaseMatches(
                "https://www.waterdropfilter.com?utm_source=RAd", null));
    }
}
