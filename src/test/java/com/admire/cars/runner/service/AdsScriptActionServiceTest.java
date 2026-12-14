package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsScriptAction;
import com.admire.cars.runner.service.AdsScriptActionService.ParsedKeyword;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AdsScriptActionServiceTest {

    @Test
    void parsesMatchOperators() {
        assertEquals(new ParsedKeyword("green light", AdsScriptAction.MATCH_EXACT),
                AdsScriptActionService.parseKeyword("[Green  Light]", null));
        assertEquals(new ParsedKeyword("log into", AdsScriptAction.MATCH_PHRASE),
                AdsScriptActionService.parseKeyword("\"log into\"", AdsScriptAction.MATCH_EXACT));
        assertEquals(new ParsedKeyword("portal", AdsScriptAction.MATCH_PHRASE),
                AdsScriptActionService.parseKeyword("portal", null));
        assertEquals(new ParsedKeyword("portal", AdsScriptAction.MATCH_EXACT),
                AdsScriptActionService.parseKeyword("portal", "exact"));
    }

    @Test
    void rejectsInvalidKeywords() {
        assertNull(AdsScriptActionService.parseKeyword("  ", null));
        assertNull(AdsScriptActionService.parseKeyword("a b c d e f g h i j k", null));
        assertNull(AdsScriptActionService.parseKeyword("x".repeat(81), null));
        assertNull(AdsScriptActionService.parseKeyword("bad\"quote", null));
    }

    @Test
    void mapsReviewCandidatesToNegatives() {
        assertEquals(new ParsedKeyword("login", AdsScriptAction.MATCH_PHRASE),
                AdsScriptActionService.negativeFromCandidate("italki login", "non-buying intent: login"));
        assertNull(AdsScriptActionService.negativeFromCandidate("nobl luggage", "not a brand search"));
        assertNull(AdsScriptActionService.negativeFromCandidate("x", "something else"));
    }

    @Test
    void fetchedActionsAreHeldForTheClaimWindow() {
        java.time.LocalDateTime now = java.time.LocalDateTime.of(2026, 12, 14, 17, 40);
        org.junit.jupiter.api.Assertions.assertTrue(AdsScriptActionService.claimable(null, now));
        org.junit.jupiter.api.Assertions.assertFalse(AdsScriptActionService.claimable(now.minusMinutes(5), now));
        org.junit.jupiter.api.Assertions.assertTrue(AdsScriptActionService.claimable(now.minusMinutes(15), now));
        org.junit.jupiter.api.Assertions.assertTrue(AdsScriptActionService.claimable(now.minusMinutes(20), now));
    }

    @Test
    void unknownScriptStatusBecomesFailed() {
        assertEquals(AdsScriptAction.STATUS_APPLIED, AdsScriptActionService.normalizeResultStatus("applied"));
        assertEquals(AdsScriptAction.STATUS_SKIPPED, AdsScriptActionService.normalizeResultStatus("SKIPPED"));
        assertEquals(AdsScriptAction.STATUS_FAILED, AdsScriptActionService.normalizeResultStatus("weird"));
    }
}
