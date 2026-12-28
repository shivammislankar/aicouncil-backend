package com.AI.aicouncil.service;

import com.AI.aicouncil.model.CouncilResponse;
import com.AI.aicouncil.model.CouncilRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Covers the analyst answering simple questions itself, so only questions
 *  that need the full council cost five LLM calls. */
class CouncilServiceRoutingTest {

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<String> calls = new ArrayList<>();
    private String analysisSeenByStrategist;

    @AfterEach
    void shutDown() {
        executor.shutdownNow();
    }

    private CouncilResponse ask(String question, String analystOutput) {
        CouncilService service = new CouncilService(
                q -> { calls.add("analyst"); return analystOutput; },
                (q, memory) -> {
                    calls.add("strategist");
                    analysisSeenByStrategist = memory.get(CouncilRole.ANALYST);
                    return "strategy";
                },
                (q, memory) -> { calls.add("critic"); return "critique"; },
                (q, memory) -> { calls.add("optimizer"); return "optimization"; },
                (q, memory) -> { calls.add("synthesizer"); return "Council answer.\nCONFIDENCE: 70"; },
                executor, 150);
        return service.processQuestion(question);
    }

    @Test
    void simpleQuestionUsesOneAgent() {
        CouncilResponse response = ask("who are you",
                "ROUTE: DIRECT\nI'm Veritas, an AI assistant.\nCONFIDENCE: 99");

        assertEquals(List.of("analyst"), calls);
        assertEquals("I'm Veritas, an AI assistant.", response.getFinalAnswer());
        assertEquals(99, response.getConfidence());
        assertEquals(Set.of(CouncilRole.ANALYST), response.getFlow().keySet());
        assertFalse(response.isGreeting());
    }

    @Test
    void complexQuestionUsesFullCouncilWithoutLeakingRouteLine() {
        CouncilResponse response = ask("Should I quit my job?", "ROUTE: COUNCIL\n\nThe analysis.");

        assertEquals(List.of("analyst", "strategist", "critic", "optimizer", "synthesizer"), calls);
        assertEquals("The analysis.", analysisSeenByStrategist);
        assertEquals("Council answer.", response.getFinalAnswer());
        assertEquals(4, response.getFlow().size());
    }

    @Test
    void missingRouteLineOrEmptyDirectAnswerFallsBackToCouncil() {
        ask("question", "Just an analysis that mentions ROUTE: DIRECT later.");
        assertEquals(5, calls.size());

        calls.clear();
        ask("question", "ROUTE: DIRECT\nCONFIDENCE: 90");
        assertEquals(5, calls.size());
    }

    @Test
    void toleratesMarkdownAndCaseInRouteLine() {
        assertTrue(CouncilService.parseAnalysis("**ROUTE: DIRECT**\nParis.").direct());
        assertTrue(CouncilService.parseAnalysis("\nroute: direct\r\nParis.").direct());
        assertEquals("Paris.", CouncilService.parseAnalysis("**Route:** Direct\nParis.").text());
        assertFalse(CouncilService.parseAnalysis(null).direct());
    }

    @Test
    void howAreYouIsAnsweredWithoutAnyAgent() {
        CouncilResponse response = ask("how are you", "unused");

        assertTrue(calls.isEmpty());
        assertTrue(response.getFinalAnswer().startsWith("I'm doing well"));
        assertTrue(ask("howdy", "unused").getFinalAnswer().startsWith("Hello!"));
    }
}
