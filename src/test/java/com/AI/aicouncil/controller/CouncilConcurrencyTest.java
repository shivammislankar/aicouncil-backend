package com.AI.aicouncil.controller;

import com.AI.aicouncil.model.CouncilResponse;
import com.AI.aicouncil.security.DailyUsageQuota;
import com.AI.aicouncil.service.CouncilService;
import com.google.firebase.auth.FirebaseToken;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A council run takes up to 150s, so it must not hold a database connection:
 *  the pool has 10, and the 11th simultaneous question would fail. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:concurrency")
@AutoConfigureMockMvc(addFilters = false)
class CouncilConcurrencyTest {

    @Autowired private MockMvc mvc;
    @Autowired private HikariDataSource dataSource;
    @MockitoBean private CouncilService council;
    @MockitoBean private DailyUsageQuota quota;

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void waitingForTheModelsHoldsNoDatabaseConnection() throws Exception {
        AtomicInteger heldDuringRun = new AtomicInteger(-1);
        when(council.processQuestion(anyString())).thenAnswer(call -> {
            heldDuringRun.set(dataSource.getHikariPoolMXBean().getActiveConnections());
            return new CouncilResponse("q", Map.of(), "answer", 80);
        });
        FirebaseToken token = mock(FirebaseToken.class);
        when(token.getUid()).thenReturn("a");
        when(quota.tryConsume("a")).thenReturn(DailyUsageQuota.Result.ALLOWED);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(token, null, List.of()));

        mvc.perform(post("/api/council/ask").contentType(MediaType.APPLICATION_JSON)
                .content("{\"question\":\"Java or Go?\"}")).andExpect(status().isOk());

        assertEquals(0, heldDuringRun.get());
    }
}
