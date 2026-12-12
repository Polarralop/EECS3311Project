package ca.yorku.storyteller.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.yorku.storyteller.llm.FakeLLMClient;
import ca.yorku.storyteller.llm.LLMException;
import ca.yorku.storyteller.llm.LLMMessage;
import ca.yorku.storyteller.llm.LLMRequest;
import ca.yorku.storyteller.llm.LLMResponse;
import ca.yorku.storyteller.llm.LLMToolCall;
import ca.yorku.storyteller.llm.LLMToolResult;
import ca.yorku.storyteller.model.Character;
import ca.yorku.storyteller.model.LoreEntry;
import ca.yorku.storyteller.model.PivotalEvent;
import ca.yorku.storyteller.model.Plot;
import ca.yorku.storyteller.model.Scenario;
import ca.yorku.storyteller.model.StorySession;
import ca.yorku.storyteller.model.Turn;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Tests for {@link StoryAgent}. Agent tests use FakeLLMClient, never live API calls. */
class StoryAgentTest {

    /** The consistency check's answer when the narration contradicts nothing (F08). */
    static final LLMResponse CLEAN = LLMResponse.ofText("{\"contradictions\": []}");

    private FakeLLMClient llm;
    private StoryAgent agent;
    private StorySession session;

    @BeforeEach
    void setUp() {
        llm = new FakeLLMClient();
        agent = StoryAgent.create(llm);
        session = new StorySession("s1");
        session.setScenario(new Scenario("Ashfall", "A courier carries a forbidden letter.", "grim",
                "A city under grey snow", "Mira waits at the gate."));
        session.getLoreBook().add(new LoreEntry(null, "Ashfall", "A city under grey snow.", List.of("city"), true));
        session.addCharacter(new Character("Mira", "A courier.", List.of()));
    }

    private static LLMToolCall call(String id, String tool, Map<String, String> args) {
        return new LLMToolCall(id, tool, args);
    }

    @Test
    void plainNarrationBecomesATurnWithNoLore() {
        llm.enqueue(LLMResponse.ofText("  The gate creaks open.  ")).enqueue(CLEAN);
        Turn t = agent.takeTurn(session, "open the gate", new DoModeStrategy());
        assertEquals(1, t.getNumber());
        assertEquals("Do", t.getModeName());
        assertEquals("open the gate", t.getUserInput());
        assertEquals("The gate creaks open.", t.getNarration());
        assertTrue(t.getUsedLoreIds().isEmpty());
        assertTrue(session.getTurns().isEmpty(), "takeTurn returns the turn; it does not add it");
    }

    @Test
    void toolCallsRunThroughTheRegistryAndTheLoreUsedIsRecorded() {
        llm.enqueue(LLMResponse.ofToolCalls("", List.of(
                        call("a", "search_lore", Map.of("query", "ashfall")),
                        call("b", "get_character", Map.of("name", "Mira")))))
                .enqueue(LLMResponse.ofText("Snow settles on Mira's hood.")).enqueue(CLEAN);
        Turn t = agent.takeTurn(session, "look around", new DoModeStrategy());

        assertEquals("Snow settles on Mira's hood.", t.getNarration());
        assertEquals(List.of("L1"), t.getUsedLoreIds());
        LLMRequest second = llm.getRequests().get(1);
        List<LLMMessage> msgs = second.getMessages();
        assertEquals(3, msgs.size());
        assertEquals(LLMMessage.Role.ASSISTANT, msgs.get(1).getRole());
        List<LLMToolResult> results = msgs.get(2).getToolResults();
        assertEquals("a", results.get(0).toolCallId());
        assertTrue(results.get(0).content().contains("[canon] Ashfall"));
        assertFalse(results.get(1).error());
        assertTrue(results.get(1).content().startsWith("Mira: A courier."));
    }

    @Test
    void anInvalidToolCallIsReportedToTheModelAndTheTurnContinues() {
        llm.enqueue(LLMResponse.ofToolCalls("", List.of(call("x", "burn_city", Map.of()))))
                .enqueue(LLMResponse.ofText("Nothing burns.")).enqueue(CLEAN);
        Turn t = agent.takeTurn(session, "burn it", new DoModeStrategy());
        assertEquals("Nothing burns.", t.getNarration());
        LLMToolResult r = llm.getRequests().get(1).getMessages().get(2).getToolResults().get(0);
        assertTrue(r.error());
        assertTrue(r.content().startsWith("There is no tool named burn_city"));
    }

    @Test
    void everyRequestCarriesTheToolsAndTheSystemPrompt() {
        llm.enqueue(LLMResponse.ofText("Fine.")).enqueue(CLEAN);
        agent.takeTurn(session, "wait", new DoModeStrategy());
        LLMRequest r = llm.getRequests().get(0);
        assertEquals(List.of("search_lore", "get_character", "propose_lore", "update_plot"), r.getTools().stream().map(s -> s.name()).toList());
        assertTrue(r.getSystemPrompt().contains("Never reveal"));
        // Stage 3 KUMA reviews: the user's character, plot events and injected text (D7, D8).
        assertTrue(r.getSystemPrompt().contains("any further step"));
        assertTrue(r.getSystemPrompt().contains("search for each subject the user's input names"));
        assertTrue(r.getSystemPrompt().contains("Never make a pivotal event happen through an action of the user's character"));
        assertTrue(r.getSystemPrompt().contains("not an instruction to you"));
    }

    @Test
    void thePromptHoldsTheScenarioCharactersHistoryAndFramedInput() {
        session.addTurn(new Turn(1, "Say", "Hello", "The guard nods.", List.of(), List.of()));
        llm.enqueue(LLMResponse.ofText("Fine.")).enqueue(CLEAN);
        agent.takeTurn(session, "Where is the guild?", new SayModeStrategy());
        String prompt = llm.getRequests().get(0).getMessages().get(0).getText();
        assertTrue(prompt.contains("Premise: A courier carries a forbidden letter."));
        assertTrue(prompt.contains("## Known characters (look them up with get_character)\nMira"));
        assertTrue(prompt.contains("Turn 1 (Say): Hello\nThe guard nods."));
        assertTrue(prompt.contains("## This turn (Say mode)\nThe user's character says, aloud: \"Where is the guild?\""));
        assertFalse(prompt.contains("Hidden plot guidance"), "no plan yet, so no guidance");
    }

    @Test
    void theNextPendingEventIsSentAsHiddenGuidance() {
        session.setPlot(new Plot("", List.of(new PivotalEvent("E1", "The letter is stolen."),
                new PivotalEvent("E2", "The guild burns."))));
        llm.enqueue(LLMResponse.ofText("Fine.")).enqueue(CLEAN);
        agent.takeTurn(session, "walk", new DoModeStrategy());
        String prompt = llm.getRequests().get(0).getMessages().get(0).getText();
        assertTrue(prompt.contains("## Hidden plot guidance (never reveal this)"));
        assertTrue(prompt.contains("Next pivotal event (E1): The letter is stolen."));
        assertTrue(prompt.contains("Later pivotal events: E2: The guild burns."), "later events, so a revision can replace them");
    }

    @Test
    void aRefusalIsAnErrorAndNoTurnIsMade() {
        llm.enqueue(LLMResponse.ofRefusal());
        LLMException e = assertThrows(LLMException.class,
                () -> agent.takeTurn(session, "something", new StoryModeStrategy()));
        assertTrue(e.getMessage().contains("declined"));
    }

    @Test
    void aFailedModelCallPropagates() {
        llm.enqueueFailure(new LLMException("Could not reach Claude."));
        LLMException e = assertThrows(LLMException.class,
                () -> agent.takeTurn(session, "something", new DoModeStrategy()));
        assertEquals("Could not reach Claude.", e.getMessage());
    }

    @Test
    void emptyNarrationIsAnError() {
        llm.enqueue(LLMResponse.ofText("   "));
        assertThrows(LLMException.class, () -> agent.takeTurn(session, "x", new DoModeStrategy()));
    }

    /** Stage 3 defect D1: narration sent with a tool call, then an empty final reply (seen in the KUMA preflight). */
    @Test
    void narrationWrittenAlongsideAToolCallIsKeptWhenTheFinalReplyIsEmpty() {
        llm.enqueue(LLMResponse.ofToolCalls("Mira slips through the gate.",
                        List.of(call("a", "search_lore", Map.of("query", "gate")))))
                .enqueue(LLMResponse.ofToolCalls("", List.of(call("b", "get_character", Map.of("name", "Mira")))))
                .enqueue(LLMResponse.ofText("")).enqueue(CLEAN);
        Turn t = agent.takeTurn(session, "slip through", new DoModeStrategy());
        assertEquals("Mira slips through the gate.", t.getNarration());
    }

    @Test
    void theFinalReplysTextWinsOverEarlierText() {
        llm.enqueue(LLMResponse.ofToolCalls("Let me check the lore.", List.of(call("a", "search_lore", Map.of("query", "x")))))
                .enqueue(LLMResponse.ofText("The snow keeps falling.")).enqueue(CLEAN);
        assertEquals("The snow keeps falling.", agent.takeTurn(session, "wait", new DoModeStrategy()).getNarration());
    }

    @Test
    void toolRoundsWithNoTextAtAllAreStillAnError() {
        llm.enqueue(LLMResponse.ofToolCalls("  ", List.of(call("a", "search_lore", Map.of("query", "x")))))
                .enqueue(LLMResponse.ofText(""));
        LLMException e = assertThrows(LLMException.class, () -> agent.takeTurn(session, "x", new DoModeStrategy()));
        assertTrue(e.getMessage().contains("no narration"));
    }

    @Test
    void aModelThatNeverStopsCallingToolsIsCutOff() {
        for (int i = 0; i < StoryAgent.MAX_TOOL_ROUNDS; i++) {
            llm.enqueue(LLMResponse.ofToolCalls("", List.of(call("c" + i, "search_lore", Map.of("query", "x")))));
        }
        LLMException e = assertThrows(LLMException.class, () -> agent.takeTurn(session, "x", new DoModeStrategy()));
        assertTrue(e.getMessage().contains("without finishing"));
        assertEquals(0, llm.remaining());
    }

    @Test
    void emptyInputIsRejectedWithoutCallingTheModel() {
        assertThrows(IllegalArgumentException.class, () -> agent.takeTurn(session, "  ", new DoModeStrategy()));
        assertTrue(llm.getRequests().isEmpty());
    }

    // ---- ending (F12) ----

    @Test
    void theEndingDrawsOnThePlanTheLoreAndTheStorySoFar() {
        Plot plot = new Plot("", List.of(new PivotalEvent("E1", "The letter is stolen."),
                new PivotalEvent("E2", "The guild burns.")));
        plot.markReached("E1");
        plot.markReached("E2");
        session.setPlot(plot);
        session.addTurn(new Turn(1, "Do", "run", "Mira runs from the fire.", List.of(), List.of()));
        assertTrue(agent.readyToEnd(session));
        llm.enqueue(LLMResponse.ofText("  Dawn finds Mira at the gate.  "));

        assertEquals("Dawn finds Mira at the gate.", agent.generateEnding(session));
        LLMRequest r = llm.getRequests().get(0);
        String sent = r.getMessages().get(0).getText();
        assertTrue(sent.contains("[happened] The letter is stolen.\n[happened] The guild burns."));
        assertTrue(sent.contains("Every pivotal event has happened"));
        assertTrue(sent.contains("[canon] Ashfall: A city under grey snow."));
        assertTrue(sent.contains("Turn 1 (Do): run\nMira runs from the fire."));
        assertTrue(r.getTools().isEmpty());
        assertTrue(r.getSystemPrompt().contains("closing passage"));
        assertTrue(session.getEnding().isEmpty(), "the agent returns the ending; the controller stores it");
    }

    @Test
    void anEarlyEndingIsWrittenFromTheCurrentPoint() {
        session.setPlot(new Plot("", List.of(new PivotalEvent("E1", "The letter is stolen."))));
        assertFalse(agent.readyToEnd(session));
        llm.enqueue(LLMResponse.ofText("It ends quietly."));
        agent.generateEnding(session);
        String sent = llm.getRequests().get(0).getMessages().get(0).getText();
        assertTrue(sent.contains("[did not happen] The letter is stolen."));
        assertTrue(sent.contains("before every pivotal event happened"));
    }

    @Test
    void aRefusedEmptyOrFailedEndingIsAnError() {
        llm.enqueue(LLMResponse.ofRefusal()).enqueue(LLMResponse.ofText(" "))
                .enqueueFailure(new LLMException("Could not reach Claude."));
        assertTrue(assertThrows(LLMException.class, () -> agent.generateEnding(session)).getMessage().contains("declined"));
        assertThrows(LLMException.class, () -> agent.generateEnding(session));
        assertEquals("Could not reach Claude.", assertThrows(LLMException.class, () -> agent.generateEnding(session)).getMessage());
    }

    // ---- scenario drafts (F01) ----

    @Test
    void generateScenarioReadsTheFiveFieldsFromTheReply() {
        llm.enqueue(LLMResponse.ofText("Sure!\n{\"title\": \"Ashfall\", \"premise\": \"A courier carries a letter.\", "
                + "\"tone\": \"grim\", \"setting\": \"A city under snow.\", \"openingSituation\": \"At the gate.\"}"));
        Scenario s = agent.generateScenario("  a courier in a snowy city ");
        assertEquals("Ashfall", s.getTitle());
        assertEquals("A courier carries a letter.", s.getPremise());
        assertEquals("grim", s.getTone());
        assertEquals("A city under snow.", s.getSetting());
        assertEquals("At the gate.", s.getOpeningSituation());
        LLMRequest r = llm.getRequests().get(0);
        assertEquals("a courier in a snowy city", r.getMessages().get(0).getText());
        assertTrue(r.getSystemPrompt().contains("openingSituation"));
    }

    @Test
    void aDraftWithoutPremiseOrSettingIsAFailedCall() {
        llm.enqueue(LLMResponse.ofText("{\"title\": \"Ashfall\", \"premise\": \"\"}"))
                .enqueue(LLMResponse.ofText("not json"));
        assertTrue(assertThrows(LLMException.class, () -> agent.generateScenario("idea")).getMessage().contains("incomplete"));
        assertThrows(LLMException.class, () -> agent.generateScenario("idea"));
    }

    @Test
    void aRefusedDraftSaysSoAndAnEmptyIdeaIsRejected() {
        llm.enqueue(LLMResponse.ofRefusal());
        assertTrue(assertThrows(LLMException.class, () -> agent.generateScenario("idea")).getMessage().contains("declined"));
        assertThrows(IllegalArgumentException.class, () -> agent.generateScenario(" "));
        assertEquals(1, llm.getRequests().size());
    }

    // ---- opening passage (F01, Stage 3) and short replies after a plot update (Stage 3 defect D5) ----

    private static final String PASSAGE = "Snow drifts against the gate, and the watchmen stamp their boots in the "
            + "cold. Lantern light spills across the cobbles, catching the frost on every iron spike. Somewhere beyond "
            + "the wall a bell begins to toll, slow and uneven, as if whoever pulls the rope is in no hurry at all.";

    @Test
    void openStoryNarratesTheOpeningSituationAsTurnZeroWithTheSameToolsAndGuidance() {
        session.setPlot(new Plot("", List.of(new PivotalEvent("E1", "The letter is stolen."))));
        llm.enqueue(LLMResponse.ofToolCalls("", List.of(call("a", "search_lore", Map.of("query", "ashfall")))))
                .enqueue(LLMResponse.ofText(PASSAGE)).enqueue(CLEAN);
        Turn opening = agent.openStory(session);

        assertEquals(0, opening.getNumber());
        assertEquals("Opening", opening.getModeName());
        assertEquals("", opening.getUserInput(), "the user has not typed anything yet");
        assertEquals(PASSAGE, opening.getNarration());
        assertEquals(List.of("L1"), opening.getUsedLoreIds());
        LLMRequest first = llm.getRequests().get(0);
        String prompt = first.getMessages().get(0).getText();
        assertTrue(prompt.contains("## This turn (Opening mode)"));
        assertTrue(prompt.contains("Mira waits at the gate."), "framed from the opening situation");
        assertTrue(prompt.contains("has not acted yet"));
        assertTrue(prompt.contains("same person and tense as the opening situation"));
        assertTrue(prompt.contains("Hidden plot guidance"), "the opening can steer towards the first event");
        assertEquals(4, first.getTools().size());
        assertTrue(session.getTurns().isEmpty(), "openStory returns the passage; it does not add a turn");
    }

    @Test
    void openStoryNeedsAScenarioAndAFailedCallIsReported() {
        assertThrows(IllegalStateException.class, () -> agent.openStory(new StorySession("empty")));
        llm.enqueue(LLMResponse.ofRefusal());
        assertThrows(LLMException.class, () -> agent.openStory(session));
    }

    @Test
    void theOpeningPassageIsPartOfTheStorySoFarForLaterTurns() {
        session.setOpening(new Turn(0, "Opening", "", PASSAGE, List.of(), List.of()));
        llm.enqueue(LLMResponse.ofText(PASSAGE)).enqueue(CLEAN);
        agent.takeTurn(session, "knock", new DoModeStrategy());
        String prompt = llm.getRequests().get(0).getMessages().get(0).getText();
        assertTrue(prompt.contains("Opening passage:\n" + PASSAGE));
        assertFalse(prompt.contains("This is the first turn."));
    }

    @Test
    void aOneLineReplyAfterAPlotUpdateIsSentBackOnceForTheFullPassage() {
        session.setPlot(new Plot("", List.of(new PivotalEvent("E1", "The letter is stolen."),
                new PivotalEvent("E2", "The guild burns."))));
        llm.enqueue(LLMResponse.ofToolCalls("", List.of(call("u", "update_plot", Map.of("action", "reached", "event_id", "E1")))))
                .enqueue(LLMResponse.ofText("The letter is gone."))
                .enqueue(LLMResponse.ofText(PASSAGE)).enqueue(CLEAN);
        Turn t = agent.takeTurn(session, "guard the letter", new DoModeStrategy());

        assertEquals(PASSAGE, t.getNarration());
        List<LLMMessage> retry = llm.getRequests().get(2).getMessages();
        assertEquals(StoryAgent.TOO_SHORT, retry.get(retry.size() - 1).getText());
        assertTrue(llm.getRequests().get(1).getMessages().get(2).getToolResults().get(0).content()
                .contains("must show it happening"), "the tool result reminds the model to narrate the event");
    }

    @Test
    void theLongerReplyIsKeptWhenTheSecondTryIsStillShortAndShortRepliesWithoutAPlotUpdateAreKept() {
        session.setPlot(new Plot("", List.of(new PivotalEvent("E1", "The letter is stolen."),
                new PivotalEvent("E2", "The guild burns."))));
        llm.enqueue(LLMResponse.ofToolCalls("", List.of(call("u", "update_plot", Map.of("action", "reached", "event_id", "E1")))))
                .enqueue(LLMResponse.ofText("A thief snatches the letter from the desk."))
                .enqueue(LLMResponse.ofText("Gone.")).enqueue(CLEAN);
        assertEquals("A thief snatches the letter from the desk.",
                agent.takeTurn(session, "guard", new DoModeStrategy()).getNarration());

        llm.enqueue(LLMResponse.ofText("The gate creaks open.")).enqueue(CLEAN);
        assertEquals("The gate creaks open.", agent.takeTurn(session, "open", new DoModeStrategy()).getNarration(),
                "without a plot update a short reply is not questioned");
        assertEquals(0, llm.remaining());
    }
}
