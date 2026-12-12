package ca.yorku.storyteller.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.yorku.storyteller.llm.LLMException;
import ca.yorku.storyteller.llm.LLMResponse;
import ca.yorku.storyteller.model.Character;
import ca.yorku.storyteller.model.Scenario;
import ca.yorku.storyteller.model.LoreEntry;
import ca.yorku.storyteller.model.StorySession;
import ca.yorku.storyteller.persistence.JsonSessionRepository;
import ca.yorku.storyteller.agent.StoryAgent;
import ca.yorku.storyteller.llm.FakeLLMClient;
import ca.yorku.storyteller.ui.StoryObserver;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link StoryController}, with FakeLLMClient for every model call. */
class StoryControllerTest {

    /** Scripted model; tests never make live calls. */
    private final FakeLLMClient llm = new FakeLLMClient();

    @TempDir
    Path dir;

    private StoryController controller;
    private final List<StorySession> notifications = new ArrayList<>();
    private final StoryObserver recorder = notifications::add;

    @BeforeEach
    void setUp() {
        controller = new StoryController(new JsonSessionRepository(dir), StoryAgent.create(llm));
        controller.addObserver(recorder);
    }

    @Test
    void everythingNeedsASessionFirst() {
        assertThrows(IllegalStateException.class, () -> controller.searchLore(""));
        assertThrows(IllegalStateException.class, () -> controller.saveSession());
        assertThrows(IllegalStateException.class,
                () -> controller.saveCharacter(null, new Character("Mira", "", List.of())));
    }

    @Test
    void newSessionNotifiesObservers() {
        StorySession s = controller.newSession();
        assertEquals(1, notifications.size());
        assertSame(s, notifications.get(0));
        assertTrue(s.getId().startsWith("story-"));
    }

    @Test
    void saveLoreEntryAddsThenUpdatesAndNotifiesEachTime() {
        controller.newSession();
        controller.saveLoreEntry(new LoreEntry(null, "Ashfall", "A city.", List.of("city"), false));
        LoreEntry edit = controller.getLoreEntry("L1");
        edit.setPinned(true);
        controller.saveLoreEntry(edit);

        assertEquals(3, notifications.size());
        List<LoreEntry> found = controller.searchLore("city");
        assertEquals(1, found.size());
        assertTrue(found.get(0).isPinned());
    }

    @Test
    void getLoreEntryReturnsACopy() {
        controller.newSession();
        controller.saveLoreEntry(new LoreEntry(null, "Ashfall", "A city.", List.of(), false));
        LoreEntry copy = controller.getLoreEntry("L1");
        copy.setTitle("Changed");
        assertEquals("Ashfall", controller.searchLore("").get(0).getTitle());
    }

    @Test
    void invalidLoreChangesNothingAndDoesNotNotify() {
        controller.newSession();
        controller.saveLoreEntry(new LoreEntry(null, "Ashfall", "A city.", List.of(), false));
        int before = notifications.size();
        assertThrows(IllegalArgumentException.class,
                () -> controller.saveLoreEntry(new LoreEntry(null, "ashfall", "Duplicate.", List.of(), false)));
        assertThrows(IllegalArgumentException.class, () -> controller.removeLoreEntry("L9"));
        assertEquals(before, notifications.size());
        assertEquals(1, controller.searchLore("").size());
    }

    @Test
    void charactersAndRelationshipsGoThroughTheController() {
        controller.newSession();
        controller.saveCharacter(null, new Character("Mira", "Apprentice.", List.of()));
        controller.saveCharacter(null, new Character("Tomas", "Brother.", List.of()));
        controller.addRelationship("Mira", "Tomas", "sister", "");
        Character edit = controller.getCharacter("Tomas");
        edit.setName("Tomas Vell");
        controller.saveCharacter("Tomas", edit);

        assertEquals("Tomas Vell", controller.getCharacter("Mira").getRelationships().get(0).getTargetName());
        controller.removeRelationship("Mira", "Tomas Vell");
        assertTrue(controller.getCharacter("Mira").getRelationships().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> controller.removeRelationship("Mira", "Tomas Vell"));
        assertThrows(IllegalArgumentException.class, () -> controller.addRelationship("Mira", "Ghost", "friend", ""));
        controller.removeCharacter("Mira");
        assertEquals(1, controller.listCharacters().size());
    }

    @Test
    void saveAndLoadSwapsTheSessionAndMovesObservers() {
        StorySession first = controller.newSession();
        controller.saveLoreEntry(new LoreEntry(null, "Ashfall", "A city.", List.of(), true));
        controller.saveSession();
        StorySession second = controller.newSession();
        notifications.clear();

        String recap = controller.loadSession(first.getId());

        StorySession loaded = controller.getSession();
        assertNotSame(first, loaded);
        assertEquals(first.getId(), loaded.getId());
        assertTrue(recap.contains("1 lore entries"));
        assertEquals(List.of(loaded), notifications);
        second.notifyObservers();
        assertEquals(1, notifications.size(), "the old session no longer notifies the front ends");
        assertEquals(List.of(first.getId()), controller.listSessions());
    }

    @Test
    void savedStoriesAreListedNewestFirstWithTheirTitles() throws Exception {
        assertTrue(controller.listSavedStories().isEmpty());
        llm.enqueue(LLMResponse.ofText("{\"events\": [\"The gate falls.\"]}")).enqueue(LLMResponse.ofText("The lamps of the city flicker as the story opens."));
        controller.startStory(new Scenario("Ember Road", "A courier.", "", "A snowy city.", ""), "");
        controller.saveSession();
        String titled = controller.getSession().getId();
        StorySession untitled = controller.newSession();
        controller.saveSession();
        // Make the order certain: the titled story was saved last.
        java.nio.file.Files.setLastModifiedTime(dir.resolve(untitled.getId() + ".json"),
                java.nio.file.attribute.FileTime.fromMillis(1_000));
        java.nio.file.Files.writeString(dir.resolve("story-broken.json"), "{ not json");
        java.nio.file.Files.setLastModifiedTime(dir.resolve("story-broken.json"),
                java.nio.file.attribute.FileTime.fromMillis(500));

        var stories = controller.listSavedStories();

        assertEquals(List.of(titled, untitled.getId(), "story-broken"), stories.stream().map(SavedStory::id).toList());
        assertEquals(List.of("Ember Road", StorySession.UNTITLED, "(cannot be read)"),
                stories.stream().map(SavedStory::title).toList());
        assertEquals(java.time.Instant.ofEpochMilli(1_000), stories.get(1).savedAt(), "when the file was last saved");
        assertEquals(java.time.Instant.ofEpochMilli(500), stories.get(2).savedAt());
        assertSame(untitled, controller.getSession(), "listing does not change the open story");
    }

    @Test
    void undoHistoryIsEmptyAfterALoad() {
        StorySession s = controller.newSession();
        controller.saveSession();
        // Stand-in command: the real turn commands arrive with F04/F10.
        int[] undone = {0};
        StoryCommand marker = new StoryCommand() {
            @Override
            public void execute() {
            }

            @Override
            public void undo() {
                undone[0]++;
            }
        };
        CommandHistory history = historyOf(controller);
        history.run(marker);
        assertTrue(controller.canUndo());

        controller.loadSession(s.getId());

        assertFalse(controller.canUndo());
        assertEquals(0, undone[0]);
    }

    @Test
    void failedLoadKeepsTheCurrentStory() {
        StorySession current = controller.newSession();
        assertThrows(IllegalArgumentException.class, () -> controller.loadSession("missing"));
        assertSame(current, controller.getSession());
    }

    // ---- start a story (F01, F05) ----

    private static final String PLAN = "{\"events\": [\"The letter is stolen.\", \"The guild burns.\"]}";

    private static Scenario scenario(String title) {
        return new Scenario(title, "A courier carries a forbidden letter.", "grim", "A city under grey snow", "");
    }

    @Test
    void startStoryPlansTheHiddenEventsAndKeepsPreparedLore() {
        StorySession prepared = controller.newSession();
        controller.saveLoreEntry(new LoreEntry(null, "Ashfall", "A city.", List.of(), true));
        notifications.clear();
        llm.enqueue(LLMResponse.ofText(PLAN)).enqueue(LLMResponse.ofText("The lamps of the city flicker as the story opens."))
                .enqueue(LLMResponse.ofText("{\"contradictions\": []}"));

        controller.startStory(scenario("Ashfall"), "a betrayal");

        assertSame(prepared, controller.getSession());
        assertTrue(controller.isStarted());
        assertEquals("Ashfall", prepared.getScenario().getTitle());
        assertEquals(2, prepared.getPlot().getEvents().size());
        assertEquals("a betrayal", prepared.getPlot().getBasis());
        assertEquals(1, prepared.getLoreBook().size());
        assertEquals("The lamps of the city flicker as the story opens.", prepared.getOpening().getNarration());
        assertTrue(prepared.getTurns().isEmpty(), "the opening passage is not a turn");
        assertEquals(1, notifications.size());
    }

    @Test
    void startStoryWithoutAnOpenSessionOrAfterAStartedOneCreatesANewSession() {
        llm.enqueue(LLMResponse.ofText(PLAN)).enqueue(LLMResponse.ofText("The lamps of the city flicker as the story opens.")).enqueue(LLMResponse.ofText(PLAN)).enqueue(LLMResponse.ofText("The lamps of the city flicker as the story opens."));
        controller.startStory(scenario("First"), "");
        StorySession first = controller.getSession();
        controller.startStory(scenario("Second"), "");
        assertNotSame(first, controller.getSession());
        assertEquals("Second", controller.getSession().getScenario().getTitle());
        assertNotEquals(first.getId(), controller.getSession().getId());
    }

    @Test
    void anEmptyTitleIsMadeFromThePremise() {
        llm.enqueue(LLMResponse.ofText(PLAN)).enqueue(LLMResponse.ofText("The lamps of the city flicker as the story opens."));
        controller.startStory(scenario(""), "");
        assertEquals("A courier carries a forbidden letter", controller.getSession().getScenario().getTitle());
    }

    @Test
    void missingPremiseOrSettingIsRejectedBeforeAnyModelCall() {
        controller.newSession();
        assertThrows(IllegalArgumentException.class,
                () -> controller.startStory(new Scenario("T", "", "", "A city", ""), ""));
        assertThrows(IllegalArgumentException.class,
                () -> controller.startStory(new Scenario("T", "A premise", "", " ", ""), ""));
        assertTrue(llm.getRequests().isEmpty());
        assertFalse(controller.isStarted());
    }

    @Test
    void aFailedPlanStartsNothing() {
        StorySession open = controller.newSession();
        notifications.clear();
        llm.enqueue(LLMResponse.ofText("no plan"));
        assertThrows(LLMException.class, () -> controller.startStory(scenario("T"), ""));
        assertSame(open, controller.getSession());
        assertNull(open.getScenario());
        assertNull(open.getPlot());
        assertTrue(notifications.isEmpty());
    }

    @Test
    void aFailedOpeningStillStartsTheStoryWithoutAnOpeningPassage() {
        controller.newSession();
        llm.enqueue(LLMResponse.ofText(PLAN)).enqueueFailure(new LLMException("overloaded"));
        assertFalse(controller.startStory(scenario("T"), ""), "the front end is told the opening is missing");
        assertTrue(controller.isStarted());
        assertNull(controller.getSession().getOpening());
        assertTrue(controller.getSession().getTurns().isEmpty());
    }

    @Test
    void theOpeningPassageIsSavedAndLoadedButCannotBeUndone() {
        controller.newSession();
        llm.enqueue(LLMResponse.ofText(PLAN)).enqueue(LLMResponse.ofText("Grey snow falls on the gate."));
        assertTrue(controller.startStory(scenario("Saved"), ""));
        assertThrows(IllegalStateException.class, () -> controller.undoTurn(), "nothing to undo after a start");
        String id = controller.getSession().getId();
        controller.saveSession();
        controller.newSession();
        controller.loadSession(id);
        assertEquals("Grey snow falls on the gate.", controller.getSession().getOpening().getNarration());
        assertEquals("Opening", controller.getSession().getOpening().getModeName());
    }

    private static CommandHistory historyOf(StoryController c) {
        try {
            var f = StoryController.class.getDeclaredField("history");
            f.setAccessible(true);
            return (CommandHistory) f.get(c);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
