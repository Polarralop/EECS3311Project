package ca.yorku.storyteller.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.yorku.storyteller.agent.StoryAgent;
import ca.yorku.storyteller.llm.FakeLLMClient;
import ca.yorku.storyteller.llm.LLMException;
import ca.yorku.storyteller.llm.LLMResponse;
import ca.yorku.storyteller.llm.LLMToolCall;
import ca.yorku.storyteller.model.EventStatus;
import ca.yorku.storyteller.model.LoreEntry;
import ca.yorku.storyteller.model.Scenario;
import ca.yorku.storyteller.model.StorySession;
import ca.yorku.storyteller.model.Turn;
import ca.yorku.storyteller.persistence.JsonSessionRepository;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Submit, undo and retry through SubmitTurnCommand and CommandHistory (F04, F10), with FakeLLMClient. */
class StoryTurnTest {

    @TempDir
    Path dir;

    /** The consistency check's answer when nothing is contradicted (the story has a pinned entry, F08). */
    private static final LLMResponse CLEAN = LLMResponse.ofText("{\"contradictions\": []}");

    private final FakeLLMClient llm = new FakeLLMClient();
    private StoryController controller;
    private StorySession session;
    private final List<StorySession> notifications = new ArrayList<>();

    @BeforeEach
    void setUp() {
        controller = new StoryController(new JsonSessionRepository(dir), StoryAgent.create(llm));
        controller.newSession();
        controller.saveLoreEntry(new LoreEntry(null, "Ashfall", "A city under grey snow.", List.of(), true));
        llm.enqueue(LLMResponse.ofText("{\"events\": [\"The letter is stolen.\", \"The guild burns.\"]}")).enqueue(LLMResponse.ofText("The lamps of the city flicker as the story opens.")).enqueue(CLEAN);
        controller.startStory(new Scenario("Ashfall", "A courier.", "", "A city", ""), "");
        session = controller.getSession();
        controller.addObserver(notifications::add);
    }

    @Test
    void submitTurnAddsTheNarratedTurnAndNotifiesOnce() {
        llm.enqueue(LLMResponse.ofToolCalls("", List.of(new LLMToolCall("a", "search_lore", Map.of("query", "ashfall")))))
                .enqueue(LLMResponse.ofText("Snow falls.")).enqueue(CLEAN);
        Turn t = controller.submitTurn("look up", "do");
        assertEquals("Snow falls.", t.getNarration());
        assertEquals("Do", t.getModeName());
        assertEquals(List.of("L1"), t.getUsedLoreIds());
        assertEquals(List.of(t), session.getTurns());
        assertEquals(1, notifications.size());
        assertTrue(controller.canUndo());
    }

    @Test
    void theModeIsPickedByNameIgnoringCase() {
        llm.enqueue(LLMResponse.ofText("A.")).enqueue(CLEAN);
        assertEquals("Say", controller.submitTurn("hi", " SAY ").getModeName());
        assertEquals(List.of("Do", "Say", "Story"), controller.modeNames());
    }

    @Test
    void badInputIsRejectedWithoutAModelCall() {
        int before = llm.getRequests().size();
        assertThrows(IllegalArgumentException.class, () -> controller.submitTurn("  ", "do"));
        assertThrows(IllegalArgumentException.class, () -> controller.submitTurn("hi", "shout"));
        assertEquals(before, llm.getRequests().size());
        assertFalse(controller.canUndo());
    }

    @Test
    void turnsNeedAStartedStory() {
        controller.newSession();
        assertThrows(IllegalStateException.class, () -> controller.submitTurn("hi", "do"));
    }

    @Test
    void aFailedTurnAddsNothingAndCannotBeUndone() {
        llm.enqueueFailure(new LLMException("Could not reach Claude."));
        assertThrows(LLMException.class, () -> controller.submitTurn("hi", "do"));
        assertTrue(session.getTurns().isEmpty());
        assertFalse(controller.canUndo());
        assertTrue(notifications.isEmpty());
    }

    @Test
    void undoRemovesTheTurnAndRestoresThePlotAsItWas() {
        llm.enqueue(LLMResponse.ofText("A.")).enqueue(CLEAN);
        controller.submitTurn("hi", "do");
        session.getPlot().markReached("E1");
        controller.undoTurn();
        assertTrue(session.getTurns().isEmpty());
        assertEquals(EventStatus.PENDING, session.getPlot().getEvents().get(0).getStatus());
        assertFalse(controller.canUndo());
        assertEquals(2, notifications.size());
        assertThrows(IllegalStateException.class, () -> controller.undoTurn());
    }

    @Test
    void theModelSteersThePlotThroughUpdatePlotAndUndoPutsItBack() {
        llm.enqueue(LLMResponse.ofToolCalls("", List.of(new LLMToolCall("u", "update_plot",
                        Map.of("action", "reached", "event_id", "E1")))))
                .enqueue(LLMResponse.ofText("A thief vanishes with the letter."
                        + " The lamp gutters, the shutters bang in the wind, and by the time the guards run up the stairs there is nothing left on the desk but a ring of wax where the seal used to be, and a window swinging open on the dark.")).enqueue(CLEAN);
        controller.submitTurn("guard the letter", "do");
        assertEquals(EventStatus.REACHED, session.getPlot().getEvents().get(0).getStatus());
        String guidance = llm.getRequests().get(1).getMessages().get(0).getText();
        assertTrue(guidance.contains("Next pivotal event (E1)"), "the next event is in the hidden guidance");

        controller.undoTurn();
        assertEquals(EventStatus.PENDING, session.getPlot().getEvents().get(0).getStatus());
    }

    @Test
    void aRevisionDuringAFailedTurnIsRolledBack() {
        llm.enqueue(LLMResponse.ofToolCalls("", List.of(new LLMToolCall("u", "update_plot",
                        Map.of("action", "revise", "new_events", "[\"The courier turns thief.\"]")))))
                .enqueueFailure(new LLMException("overloaded"));
        assertThrows(LLMException.class, () -> controller.submitTurn("burn the letter", "do"));
        assertEquals(2, session.getPlot().getEvents().size());
        assertTrue(session.getPlot().getEvents().stream().allMatch(e -> e.getStatus() == EventStatus.PENDING));
    }

    @Test
    void retryReplacesTheLastTurnFromTheSameInputAndMode() {
        llm.enqueue(LLMResponse.ofText("First.")).enqueue(CLEAN).enqueue(LLMResponse.ofText("Second.")).enqueue(CLEAN);
        controller.submitTurn("open the gate", "say");
        Turn again = controller.retryTurn();
        assertEquals("Second.", again.getNarration());
        assertEquals("Say", again.getModeName());
        assertEquals("open the gate", again.getUserInput());
        assertEquals(List.of(again), session.getTurns());
        assertTrue(llm.getRequests().get(llm.getRequests().size() - 2).getMessages().get(0).getText()
                .contains("says, aloud: \"open the gate\""));
    }

    @Test
    void aFailedRetryLeavesTheTurnUndone() {
        llm.enqueue(LLMResponse.ofText("First.")).enqueue(CLEAN).enqueue(LLMResponse.ofRefusal());
        controller.submitTurn("open the gate", "do");
        notifications.clear();
        assertThrows(LLMException.class, () -> controller.retryTurn());
        assertTrue(session.getTurns().isEmpty());
        assertFalse(controller.canUndo());
        assertEquals(1, notifications.size(), "the front ends still refresh to show the turn is gone");
    }

    @Test
    void retryNeedsATurnFromThisSession() {
        assertThrows(IllegalStateException.class, () -> controller.retryTurn());
    }

    @Test
    void undoHistoryIsClearedWhenAStoryIsLoaded() {
        llm.enqueue(LLMResponse.ofText("A.")).enqueue(CLEAN);
        controller.submitTurn("hi", "do");
        controller.saveSession();
        llm.enqueue(LLMResponse.ofText("Mira said hi at the gate."));
        controller.loadSession(session.getId());
        assertFalse(controller.canUndo());
        assertEquals(1, controller.getSession().getTurns().size());
    }

    @Test
    void loadingAStoryWithTurnsShowsTheAgentsRecap() {
        llm.enqueue(LLMResponse.ofText("A.")).enqueue(CLEAN);
        controller.submitTurn("knock", "do");
        controller.saveSession();
        llm.enqueue(LLMResponse.ofText("  You knocked at the gate of Ashfall.  "));
        String shown = controller.loadSession(session.getId());

        assertEquals("Loaded \"Ashfall\": 1 lore entries, 0 characters, 1 turns.\n\n"
                + "The story so far: You knocked at the gate of Ashfall.", shown);
        String sent = llm.getRequests().get(llm.getRequests().size() - 1).getMessages().get(0).getText();
        assertTrue(sent.contains("Turn 1 (Do): knock\nA."));
        assertFalse(sent.contains("The letter is stolen"), "the recap never sees the hidden plan");
    }

    @Test
    void aFailedRecapStillLoadsTheStory() {
        llm.enqueue(LLMResponse.ofText("A.")).enqueue(CLEAN);
        controller.submitTurn("knock", "do");
        controller.saveSession();
        controller.newSession();
        llm.enqueueFailure(new LLMException("Could not reach Claude."));
        String shown = controller.loadSession(session.getId());
        assertEquals(session.getId(), controller.getSession().getId());
        assertTrue(shown.endsWith("(No recap this time: Could not reach Claude.)"));
    }
}
