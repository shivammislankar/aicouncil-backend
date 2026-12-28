package com.AI.aicouncil.controller;

import com.AI.aicouncil.dto.CouncilRequest;
import com.AI.aicouncil.model.CouncilResponse;
import com.AI.aicouncil.security.DailyUsageQuota;
import com.AI.aicouncil.security.UserRateLimiter;
import com.AI.aicouncil.service.CouncilService;
import com.AI.aicouncil.service.OtpService;
import com.google.firebase.auth.FirebaseToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What a user sees when a daily limit is reached. */
class CouncilControllerQuotaTest {

    private final CouncilService council = mock(CouncilService.class);
    private final OtpService otp = mock(OtpService.class);

    @BeforeEach
    void setUp() {
        when(otp.isVerified(any(), anyBoolean())).thenReturn(true);
        when(council.processQuestion(anyString()))
                .thenReturn(new CouncilResponse("q", Map.of(), "answer", 80));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void userLimitNamesTheLimitAndTheReset() {
        CouncilController controller = controllerWithLimits(1, 100);

        assertEquals(200, askAs(controller, "a").getStatusCode().value());
        assertLimited(askAs(controller, "a"),
                "You've reached today's limit of 1 questions. It resets at midnight Pacific time.");
    }

    @Test
    void globalLimitSaysItIsSiteWideAndWhenItResets() {
        CouncilController controller = controllerWithLimits(5, 1);

        assertEquals(200, askAs(controller, "a").getStatusCode().value());
        assertLimited(askAs(controller, "b"),
                "Veritas has answered all the questions it can today, across all users. "
                        + "The limit resets at midnight Pacific time.");
    }

    private void assertLimited(ResponseEntity<Map<String, Object>> response, String message) {
        assertEquals(429, response.getStatusCode().value());
        assertEquals(message, response.getBody().get("error"));
        assertTrue(Long.parseLong(response.getHeaders().getFirst("Retry-After")) >= 1);
        verify(council, times(1)).processQuestion(anyString()); // blocked question cost no LLM calls
    }

    private CouncilController controllerWithLimits(int perUser, int global) {
        return new CouncilController(council, new UserRateLimiter(60, 50),
                new DailyUsageQuota(perUser, global, ZoneId.of("America/Los_Angeles")), otp);
    }

    private static ResponseEntity<Map<String, Object>> askAs(CouncilController controller, String uid) {
        FirebaseToken token = mock(FirebaseToken.class);
        when(token.getUid()).thenReturn(uid);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(token, null, List.of()));
        CouncilRequest request = new CouncilRequest();
        request.setQuestion("Should I learn Java or Go?");
        return controller.ask(request);
    }
}
