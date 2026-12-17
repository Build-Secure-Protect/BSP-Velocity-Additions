package com.mrgregles.bsp_velocity_additions.access;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Who may join (D48 points 3 and 6). Order: nothing on means everyone; a player on the allow list or with the bypass
 * permission is let in, never locked out; a locked-out IP or name is refused; otherwise maintenance, then the
 * whitelist, refuses and counts the refusal. {@link #decide} is synchronized: logins arrive on several threads.
 */
public final class AccessRules {

    public enum Outcome { ALLOW, MAINTENANCE, WHITELIST, LOCKED_OUT }

    /**
     * @param lockedMs     for {@code LOCKED_OUT}, how long is left
     * @param newlyLocked  this refusal started a lockout (for the one console line)
     */
    public record Decision(Outcome outcome, long lockedMs, boolean newlyLocked) {
        static final Decision ALLOW = new Decision(Outcome.ALLOW, 0L, false);
    }

    private final Map<String, Deque<Long>> failures = new HashMap<>();
    private final Map<String, Long> lockedUntil = new HashMap<>();

    public synchronized Decision decide(boolean maintenanceOn, boolean whitelistOn, boolean allowed, String ip,
                                        String name, AccessSettings.Lockout lockout, long now) {
        if ((!maintenanceOn && !whitelistOn) || allowed) {
            return Decision.ALLOW;
        }
        Outcome refusal = maintenanceOn ? Outcome.MAINTENANCE : Outcome.WHITELIST;
        if (!lockout.enabled()) {
            return new Decision(refusal, 0L, false);
        }
        prune(now);
        String ipKey = lockout.byIp() && ip != null && !ip.isEmpty() ? "ip:" + ip : null;
        String nameKey = lockout.byName() ? "name:" + AccessState.lower(name) : null;
        long left = Math.max(left(ipKey, now), left(nameKey, now));
        if (left > 0L) {
            return new Decision(Outcome.LOCKED_OUT, left, false);
        }
        boolean locked = count(ipKey, lockout, now) | count(nameKey, lockout, now);
        return new Decision(refusal, 0L, locked);
    }

    /** Forgets every refusal and lockout (maintenance and the whitelist both switched off). */
    public synchronized void clear() {
        failures.clear();
        lockedUntil.clear();
    }

    public synchronized int lockedCount(long now) {
        prune(now);
        return lockedUntil.size();
    }

    private long left(String key, long now) {
        if (key == null) {
            return 0L;
        }
        Long until = lockedUntil.get(key);
        return until == null ? 0L : Math.max(0L, until - now);
    }

    /** @return true when this refusal locked the key */
    private boolean count(String key, AccessSettings.Lockout lockout, long now) {
        if (key == null) {
            return false;
        }
        Deque<Long> times = failures.computeIfAbsent(key, k -> new ArrayDeque<>());
        long windowStart = now - lockout.windowSeconds() * 1000L;
        while (!times.isEmpty() && times.peekFirst() <= windowStart) {
            times.pollFirst();
        }
        times.addLast(now);
        if (times.size() >= lockout.maxFailures()) {
            times.clear();
            lockedUntil.put(key, now + lockout.lockoutSeconds() * 1000L);
            return true;
        }
        return false;
    }

    private void prune(long now) {
        lockedUntil.values().removeIf(until -> until <= now);
        for (Iterator<Map.Entry<String, Deque<Long>>> it = failures.entrySet().iterator(); it.hasNext(); ) {
            Deque<Long> times = it.next().getValue();
            // anything older than a day can no longer count in any window
            while (!times.isEmpty() && times.peekFirst() <= now - 86_400_000L) {
                times.pollFirst();
            }
            if (times.isEmpty()) {
                it.remove();
            }
        }
    }

    /** "45 seconds", "10 minutes", "1 h 45 min", "2 h": rounded up, so a player never waits longer than they are told. */
    public static String words(long ms) {
        long seconds = Math.max(1L, (ms + 999L) / 1000L);
        if (seconds < 120L) {
            return seconds == 1L ? "1 second" : seconds + " seconds";
        }
        long minutes = (seconds + 59L) / 60L;
        if (minutes < 60L) {
            return minutes + " minutes";
        }
        long h = minutes / 60L;
        long m = minutes % 60L;
        return m == 0L ? h + " h" : h + " h " + m + " min";
    }
}
