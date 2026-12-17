package com.mrgregles.bsp_velocity_additions.access;

import org.junit.jupiter.api.Test;

import static com.mrgregles.bsp_velocity_additions.access.AccessRules.Outcome.ALLOW;
import static com.mrgregles.bsp_velocity_additions.access.AccessRules.Outcome.LOCKED_OUT;
import static com.mrgregles.bsp_velocity_additions.access.AccessRules.Outcome.MAINTENANCE;
import static com.mrgregles.bsp_velocity_additions.access.AccessRules.Outcome.WHITELIST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** D48 points 3 and 6: who may join, and the lockout after refused joins. */
class AccessRulesTest {

    static final AccessSettings.Lockout LOCKOUT = AccessSettings.Lockout.DEFAULTS; // 5 in 300 s, 600 s
    static final long T = 1_000_000L;

    @Test
    void nothingOnLetsEveryoneIn() {
        assertEquals(ALLOW, new AccessRules().decide(false, false, false, "1.2.3.4", "Steve", LOCKOUT, T).outcome());
    }

    @Test
    void maintenanceRefusesUnlessAllowedAndWinsOverTheWhitelist() {
        AccessRules r = new AccessRules();
        assertEquals(MAINTENANCE, r.decide(true, true, false, "1.2.3.4", "Steve", LOCKOUT, T).outcome());
        assertEquals(ALLOW, r.decide(true, true, true, "1.2.3.4", "Admin", LOCKOUT, T).outcome());
    }

    @Test
    void theWhitelistAloneRefusesPlayersNotAllowed() {
        assertEquals(WHITELIST, new AccessRules().decide(false, true, false, "1.2.3.4", "Steve", LOCKOUT, T).outcome());
    }

    @Test
    void fiveRefusalsWithinTheWindowLockOutForTenMinutes() {
        AccessRules r = new AccessRules();
        for (int i = 0; i < 4; i++) {
            AccessRules.Decision d = r.decide(true, false, false, "1.2.3.4", "Steve", LOCKOUT, T + i * 1000L);
            assertEquals(MAINTENANCE, d.outcome());
            assertFalse(d.newlyLocked());
        }
        AccessRules.Decision fifth = r.decide(true, false, false, "1.2.3.4", "Steve", LOCKOUT, T + 4000L);
        assertEquals(MAINTENANCE, fifth.outcome());
        assertTrue(fifth.newlyLocked());
        AccessRules.Decision sixth = r.decide(true, false, false, "1.2.3.4", "Steve", LOCKOUT, T + 5000L);
        assertEquals(LOCKED_OUT, sixth.outcome());
        assertEquals(599_000L, sixth.lockedMs());
        assertEquals(1, r.lockedCount(T + 5000L) > 0 ? 1 : 0);
        assertEquals(MAINTENANCE, r.decide(true, false, false, "1.2.3.4", "Steve", LOCKOUT, T + 4000L + 600_000L).outcome());
    }

    @Test
    void refusalsSpreadBeyondTheWindowNeverLock() {
        AccessRules r = new AccessRules();
        for (int i = 0; i < 10; i++) {
            assertEquals(MAINTENANCE, r.decide(true, false, false, "1.2.3.4", "Steve", LOCKOUT, T + i * 80_000L).outcome());
        }
    }

    @Test
    void anIpLockCatchesOtherNamesAndANameLockOtherIps() {
        AccessRules r = new AccessRules();
        for (int i = 0; i < 5; i++) {
            r.decide(true, false, false, "1.2.3.4", "Steve", LOCKOUT, T);
        }
        assertEquals(LOCKED_OUT, r.decide(true, false, false, "1.2.3.4", "Alex", LOCKOUT, T + 1).outcome());
        assertEquals(LOCKED_OUT, r.decide(true, false, false, "9.9.9.9", "STEVE", LOCKOUT, T + 1).outcome());
        assertEquals(MAINTENANCE, r.decide(true, false, false, "9.9.9.9", "Alex", LOCKOUT, T + 1).outcome());
    }

    @Test
    void byIpAndByNameCanBeSwitchedOff() {
        AccessSettings.Lockout nameOnly = new AccessSettings.Lockout(true, 5, 300, 600, false, true);
        AccessRules r = new AccessRules();
        for (int i = 0; i < 5; i++) {
            r.decide(true, false, false, "1.2.3.4", "Steve", nameOnly, T);
        }
        assertEquals(MAINTENANCE, r.decide(true, false, false, "1.2.3.4", "Alex", nameOnly, T + 1).outcome());
        AccessSettings.Lockout off = new AccessSettings.Lockout(false, 5, 300, 600, true, true);
        AccessRules r2 = new AccessRules();
        for (int i = 0; i < 20; i++) {
            assertEquals(MAINTENANCE, r2.decide(true, false, false, "1.2.3.4", "Steve", off, T).outcome());
        }
    }

    @Test
    void allowedPlayersAreNeverLockedOutEvenFromALockedIp() {
        AccessRules r = new AccessRules();
        for (int i = 0; i < 5; i++) {
            r.decide(true, false, false, "1.2.3.4", "Steve", LOCKOUT, T);
        }
        assertEquals(ALLOW, r.decide(true, false, true, "1.2.3.4", "Admin", LOCKOUT, T + 1).outcome());
    }

    @Test
    void clearForgetsLockouts() {
        AccessRules r = new AccessRules();
        for (int i = 0; i < 5; i++) {
            r.decide(true, false, false, "1.2.3.4", "Steve", LOCKOUT, T);
        }
        r.clear();
        assertEquals(MAINTENANCE, r.decide(true, false, false, "1.2.3.4", "Steve", LOCKOUT, T + 1).outcome());
    }

    @Test
    void timesAreRoundedUpIntoWords() {
        assertEquals("1 second", AccessRules.words(1));
        assertEquals("60 seconds", AccessRules.words(60_000));
        assertEquals("10 minutes", AccessRules.words(600_000));
        assertEquals("10 minutes", AccessRules.words(599_001));
        assertEquals("2 h", AccessRules.words(7_200_000));
        assertEquals("1 h 45 min", AccessRules.words(6_300_000));
        assertEquals("1 h 45 min", AccessRules.words(6_299_000));
    }
}
