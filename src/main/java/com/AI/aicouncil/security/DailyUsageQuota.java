package com.AI.aicouncil.security;

import com.google.api.core.ApiFuture;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.FieldValue;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.SetOptions;
import com.google.cloud.firestore.WriteBatch;
import com.google.cloud.firestore.WriteResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Daily budgets on top of the per-minute {@link UserRateLimiter}.
 *
 * <p>Every council question costs five LLM calls, and the free tiers give the
 * whole site only about 640 calls a day (see application.yaml). The per-minute limiter stops
 * bursts; this stops one account (or a handful of throwaway accounts) from
 * draining the day's quota for everyone.</p>
 *
 * <ul>
 *   <li><b>Per user</b> — at most {@code perUserDaily} questions per day.</li>
 *   <li><b>Global</b> — at most {@code globalDaily} questions per day across
 *       all users, so new accounts can't be farmed to bypass the per-user cap.</li>
 * </ul>
 *
 * <p>Counters reset at midnight in {@code resetZone}. For council questions that
 * is Pacific time, because Gemini's daily quotas reset then: resetting earlier
 * would let two of our days land inside one Gemini day.</p>
 *
 * <p>Counters live in Firestore, so restarts keep them and every running copy
 * of the app shares them: {@code usage/{name}-{day}} holds the site-wide count and
 * {@code usage/{name}-{day}/users/{key}} each user's. If Firestore can't be reached,
 * this copy counts in memory instead of turning every question away.</p>
 */
@Component
public class DailyUsageQuota {

    public enum Result { ALLOWED, USER_LIMIT, GLOBAL_LIMIT }

    private static final Logger log = LoggerFactory.getLogger(DailyUsageQuota.class);
    private static final long FIRESTORE_TIMEOUT_SECONDS = 5;

    private final String name;
    /** Null when counting in memory only. */
    private final Firestore firestore;
    private final int perUserDaily;
    private final int globalDaily;
    private final ZoneId resetZone;
    private Clock clock = Clock.systemUTC();

    private LocalDate day;
    private final Map<String, Integer> perUser = new HashMap<>();
    private int global;

    /** Counts in memory only. */
    public DailyUsageQuota(int perUserDaily, int globalDaily, ZoneId resetZone) {
        this("memory", perUserDaily, globalDaily, resetZone, null);
    }

    @Autowired
    public DailyUsageQuota(
            @Value("questions") String name,
            @Value("${rate-limit.per-user-daily:10}") int perUserDaily,
            @Value("${rate-limit.global-daily:100}") int globalDaily,
            @Value("${rate-limit.reset-zone:America/Los_Angeles}") ZoneId resetZone,
            Firestore firestore) {
        this.name = name;
        this.firestore = firestore;
        this.perUserDaily = Math.max(1, perUserDaily);
        this.globalDaily = Math.max(1, globalDaily);
        this.resetZone = resetZone;
    }

    /** Test hook. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    public Result tryConsume(String key) {
        if (firestore != null) {
            try {
                return consumeInFirestore(key);
            } catch (Exception e) {
                log.warn("Could not count daily {} in Firestore, counting in memory: {}", name, e.toString());
            }
        }
        return consumeInMemory(key);
    }

    /** Gives a unit back, e.g. when the request failed or cost no LLM calls. */
    public void refund(String key) {
        if (firestore != null) {
            try {
                await(add(-1, globalDoc(), userDoc(key)));
                return;
            } catch (Exception e) {
                log.warn("Could not refund daily {} in Firestore, refunding in memory: {}", name, e.toString());
            }
        }
        refundInMemory(key);
    }

    /**
     * Adds first and checks after. Atomic increments don't lock the site-wide
     * counter, so simultaneous questions don't block each other the way
     * read-then-write transactions would, and the limits are never exceeded.
     * The cost: a burst that overshoots the limit can be turned away as a whole
     * while a few questions are still left; asking again then works.
     */
    private Result consumeInFirestore(String key) throws ExecutionException, TimeoutException {
        DocumentReference globalDoc = globalDoc();
        DocumentReference userDoc = userDoc(key);
        await(add(1, globalDoc, userDoc));
        List<DocumentSnapshot> counts = await(firestore.getAll(globalDoc, userDoc));

        Result result = counts.get(0).getLong("count") > globalDaily ? Result.GLOBAL_LIMIT
                : counts.get(1).getLong("count") > perUserDaily ? Result.USER_LIMIT
                : Result.ALLOWED;
        if (result != Result.ALLOWED) {
            refund(key); // never throws, so a rejected question stays rejected
        }
        return result;
    }

    private ApiFuture<List<WriteResult>> add(int amount, DocumentReference... counters) {
        WriteBatch batch = firestore.batch();
        for (DocumentReference counter : counters) {
            batch.set(counter, Map.of("count", FieldValue.increment(amount)), SetOptions.merge());
        }
        return batch.commit();
    }

    private DocumentReference globalDoc() {
        return firestore.collection("usage").document(name + "-" + today());
    }

    private DocumentReference userDoc(String key) {
        return globalDoc().collection("users").document(key);
    }

    private static <T> T await(ApiFuture<T> future) throws ExecutionException, TimeoutException {
        try {
            return future.get(FIRESTORE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ExecutionException(e);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw e;
        }
    }

    private synchronized Result consumeInMemory(String key) {
        rollover();
        if (global >= globalDaily) return Result.GLOBAL_LIMIT;
        int used = perUser.getOrDefault(key, 0);
        if (used >= perUserDaily) return Result.USER_LIMIT;
        perUser.put(key, used + 1);
        global++;
        return Result.ALLOWED;
    }

    private synchronized void refundInMemory(String key) {
        rollover();
        Integer used = perUser.get(key);
        if (used == null || used <= 0) return;
        if (used == 1) perUser.remove(key); else perUser.put(key, used - 1);
        if (global > 0) global--;
    }

    /** Seconds until the counters reset (next midnight in the reset zone), at least 1. */
    public long secondsUntilReset() {
        Instant now = clock.instant();
        Instant midnight = LocalDate.ofInstant(now, resetZone).plusDays(1)
                .atStartOfDay(resetZone).toInstant();
        return Math.max(1, Duration.between(now, midnight).getSeconds());
    }

    public int perUserDaily() {
        return perUserDaily;
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), resetZone);
    }

    private void rollover() {
        LocalDate today = today();
        if (!today.equals(day)) {
            day = today;
            perUser.clear();
            global = 0;
        }
    }
}
