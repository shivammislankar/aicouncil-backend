package com.AI.aicouncil.security;

import com.google.api.core.ApiFutures;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Daily counts shared through Firestore. All but the outage test need the emulator, which CI starts. */
class DailyUsageQuotaFirestoreTest {

    private static final String DAY_ONE = "2026-12-28T10:00:00Z";
    private static final String DAY_TWO = "2026-12-29T10:00:00Z";

    /** A fresh set of counters per test. */
    private final String name = "test-" + UUID.randomUUID();

    private DailyUsageQuota appCopy(Firestore firestore, int perUser, int global, String now) {
        DailyUsageQuota quota = new DailyUsageQuota(name, perUser, global, ZoneOffset.UTC, firestore);
        quota.setClock(Clock.fixed(Instant.parse(now), ZoneOffset.UTC));
        return quota;
    }

    private static Firestore emulator() {
        return FirestoreOptions.newBuilder().setProjectId("ci-dummy")
                .setEmulatorHost(System.getenv("FIRESTORE_EMULATOR_HOST")).build().getService();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FIRESTORE_EMULATOR_HOST", matches = ".+")
    void countsSurviveARestartAndResetTheNextDay() throws Exception {
        try (Firestore firestore = emulator()) {
            assertEquals(DailyUsageQuota.Result.ALLOWED, appCopy(firestore, 1, 100, DAY_ONE).tryConsume("a"));
            assertEquals(DailyUsageQuota.Result.USER_LIMIT, appCopy(firestore, 1, 100, DAY_ONE).tryConsume("a"));
            assertEquals(DailyUsageQuota.Result.ALLOWED, appCopy(firestore, 1, 100, DAY_TWO).tryConsume("a"));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FIRESTORE_EMULATOR_HOST", matches = ".+")
    void refundGivesTheUnitBack() throws Exception {
        try (Firestore firestore = emulator()) {
            DailyUsageQuota quota = appCopy(firestore, 1, 1, DAY_ONE);
            assertEquals(DailyUsageQuota.Result.ALLOWED, quota.tryConsume("a"));
            quota.refund("a");
            assertEquals(DailyUsageQuota.Result.ALLOWED, quota.tryConsume("a"));
            assertEquals(DailyUsageQuota.Result.GLOBAL_LIMIT, quota.tryConsume("b"));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FIRESTORE_EMULATOR_HOST", matches = ".+")
    void twoCopiesNeverExceedTheSiteLimitTogether() throws Exception {
        ExecutorService users = Executors.newFixedThreadPool(20);
        try (Firestore first = emulator(); Firestore second = emulator()) {
            List<DailyUsageQuota> copies = List.of(
                    appCopy(first, 5, 10, DAY_ONE), appCopy(second, 5, 10, DAY_ONE));
            List<Callable<DailyUsageQuota.Result>> questions = IntStream.range(0, 20)
                    .<Callable<DailyUsageQuota.Result>>mapToObj(i -> () -> copies.get(i % 2).tryConsume("user" + i))
                    .toList();
            int allowed = 0;
            for (Future<DailyUsageQuota.Result> result : users.invokeAll(questions)) {
                if (result.get() == DailyUsageQuota.Result.ALLOWED) allowed++;
            }
            // Racing for the last places may turn away too many, never too few.
            assertTrue(allowed <= 10, "allowed " + allowed + " questions");
            assertEquals(DailyUsageQuota.Result.ALLOWED, appCopy(first, 5, allowed + 1, DAY_ONE).tryConsume("last"));
            assertEquals(DailyUsageQuota.Result.GLOBAL_LIMIT, appCopy(second, 5, allowed + 1, DAY_ONE).tryConsume("last"));
        } finally {
            users.shutdownNow();
        }
    }

    @Test
    void countsInMemoryWhenFirestoreIsDown() {
        Firestore down = mock(Firestore.class, RETURNS_DEEP_STUBS);
        when(down.batch().commit())
                .thenReturn(ApiFutures.immediateFailedFuture(new IllegalStateException("down")));
        DailyUsageQuota quota = appCopy(down, 1, 100, DAY_ONE);

        assertEquals(DailyUsageQuota.Result.ALLOWED, quota.tryConsume("a"));
        assertEquals(DailyUsageQuota.Result.USER_LIMIT, quota.tryConsume("a"));
        quota.refund("a");
        assertEquals(DailyUsageQuota.Result.ALLOWED, quota.tryConsume("a"));
    }
}
