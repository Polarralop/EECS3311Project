package ca.yorku.storyteller.agent;

import ca.yorku.storyteller.agent.tools.GetCharacterTool;
import ca.yorku.storyteller.agent.tools.ProposeLoreTool;
import ca.yorku.storyteller.agent.tools.SearchLoreTool;
import ca.yorku.storyteller.agent.tools.ToolCall;
import ca.yorku.storyteller.agent.tools.ToolRegistry;
import ca.yorku.storyteller.agent.tools.ToolResult;
import ca.yorku.storyteller.agent.tools.UpdatePlotTool;
import ca.yorku.storyteller.llm.LLMClient;
import ca.yorku.storyteller.llm.LLMException;
import ca.yorku.storyteller.llm.LLMMessage;
import ca.yorku.storyteller.llm.LLMRequest;
import ca.yorku.storyteller.llm.LLMResponse;
import ca.yorku.storyteller.llm.LLMToolCall;
import ca.yorku.storyteller.llm.LLMToolResult;
import ca.yorku.storyteller.model.Character;
import ca.yorku.storyteller.model.EventStatus;
import ca.yorku.storyteller.model.LoreEntry;
import ca.yorku.storyteller.model.PivotalEvent;
import ca.yorku.storyteller.model.Plot;
import ca.yorku.storyteller.model.Scenario;
import ca.yorku.storyteller.model.StorySession;
import ca.yorku.storyteller.model.Turn;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Single front door to the agent subsystem: scenario, plot planning, turns, recaps and endings.
 * Callers never touch the planner, memory, tools or model directly; the order of the steps of a
 * turn lives here.
 *
 * <p>Features: F01 F04-F09 F11 F12.
 * <p>Patterns: Facade (Facade), Strategy (Context).
 */
public class StoryAgent {

    /** Model calls allowed in one turn before the agent gives up, so a confused model cannot loop forever. */
    static final int MAX_TOOL_ROUNDS = 8;

    /** A final reply shorter than this is a stray line, not the two-to-four-paragraph passage asked for. */
    static final int MIN_NARRATION_CHARS = 200;

    static final String TOO_SHORT = "That reply is too short to be this turn's narration. Write the full passage "
            + "now: two to four paragraphs that show what happens, in the story's tone. Do not add actions or "
            + "words for the user's character.";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final LLMClient llm;
    private final ToolRegistry tools;
    private final PlotPlanner planner;
    private final MemoryManager memory;
    private final ConsistencyChecker checker;
    private final String systemPrompt;

    public StoryAgent(LLMClient llm, ToolRegistry tools, PlotPlanner planner, MemoryManager memory,
                      ConsistencyChecker checker) {
        this.llm = llm;
        this.tools = tools;
        this.planner = planner;
        this.memory = memory;
        this.checker = checker;
        this.systemPrompt = loadPrompt("system");
    }

    /** An agent with the standard tools, planner, memory and consistency checker over the given model. */
    public static StoryAgent create(LLMClient llm) {
        return create(llm, new ToolRegistry());
    }

    /**
     * An agent whose standard tools are registered in the given (empty) registry, so a caller can supply
     * a registry subclass, such as the evaluation entry's tracing registry.
     */
    public static StoryAgent create(LLMClient llm, ToolRegistry registry) {
        registry.register(new SearchLoreTool());
        registry.register(new GetCharacterTool());
        registry.register(new ProposeLoreTool());
        registry.register(new UpdatePlotTool());
        return new StoryAgent(llm, registry, new PlotPlanner(llm), new MemoryManager(llm), new ConsistencyChecker(llm));
    }

    /**
     * Drafts a scenario from the user's short idea (F01). The draft is returned for the user to edit;
     * nothing is stored.
     *
     * @throws IllegalArgumentException if the idea is empty
     * @throws LLMException if the model declines, fails, or the draft has no premise or setting
     */
    public Scenario generateScenario(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("Describe the story you want in a few words first.");
        }
        LLMResponse reply = llm.generate(new LLMRequest(loadPrompt("scenario"),
                List.of(LLMMessage.user(prompt.strip())), List.of(), 2_000));
        if (reply.isRefused()) {
            throw new LLMException("Claude declined to draft that story. Rephrase the idea or write the scenario yourself.");
        }
        JsonNode draft = jsonObjectIn(reply.getText());
        Scenario scenario = draft == null ? null : new Scenario(draft.path("title").asText(""),
                draft.path("premise").asText(""), draft.path("tone").asText(""),
                draft.path("setting").asText(""), draft.path("openingSituation").asText(""));
        if (scenario == null || scenario.getPremise().isEmpty() || scenario.getSetting().isEmpty()) {
            throw new LLMException("Claude's draft was incomplete. Try again or write the scenario yourself.");
        }
        return scenario;
    }

    /**
     * Plans the hidden pivotal events for a new story (F05).
     *
     * @throws LLMException if the model declines, fails or returns no events
     */
    public Plot planPlot(Scenario scenario, String basis) {
        return planner.createPlot(scenario, basis);
    }

    /** True when every pivotal event has been reached, so the agent suggests ending the story (F12). */
    public boolean readyToEnd(StorySession session) {
        return planner.readyToEnd(session.getPlot());
    }

    /**
     * Writes the closing passage from the pivotal events, the lore and the story so far (F12). If events
     * are still pending, the ending is written from the current point and they need not happen. The
     * text is returned; the caller stores it.
     *
     * @throws LLMException if Claude declines, fails or writes nothing
     */
    public String generateEnding(StorySession session) {
        boolean complete = planner.readyToEnd(session.getPlot());
        StringBuilder sb = new StringBuilder();
        if (session.getScenario() != null) {
            sb.append("## Scenario\n").append(session.getScenario().describe()).append("\n\n");
        }
        if (session.getPlot() != null) {
            sb.append("## The hidden plan\n");
            for (PivotalEvent e : session.getPlot().getEvents()) {
                if (e.getStatus() != EventStatus.DROPPED) {
                    sb.append(e.isReached() ? "[happened] " : "[did not happen] ").append(e.getDescription()).append('\n');
                }
            }
            sb.append(complete ? "Every pivotal event has happened: resolve the story they built.\n\n"
                    : "The user chose to end the story before every pivotal event happened. End it from where it "
                    + "stands; do not rush the remaining events in.\n\n");
        }
        if (session.getLoreBook().size() > 0) {
            sb.append("## Lore\n");
            for (LoreEntry e : session.getLoreBook().getAll()) {
                sb.append(e.isPinned() ? "[canon] " : "").append(e.getTitle()).append(": ")
                        .append(e.getContent().strip()).append('\n');
            }
            sb.append('\n');
        }
        String context = memory.buildContext(session);
        sb.append("## Story so far\n").append(context.isEmpty() ? "No turns yet." : context);
        LLMResponse reply = llm.generate(new LLMRequest(loadPrompt("ending"), List.of(LLMMessage.user(sb.toString())),
                List.of(), 4_000));
        if (reply.isRefused()) {
            throw new LLMException("Claude declined to write an ending. Try again, or take another turn first.");
        }
        if (reply.getText().isBlank()) {
            throw new LLMException("Claude returned no ending. Try again.");
        }
        return reply.getText().strip();
    }

    /**
     * A recap of the story so far for a story that has just been loaded (F09). Empty when the story has
     * no turns.
     *
     * @throws LLMException if Claude fails or declines; the caller loads the story without a recap
     */
    public String recap(StorySession session) {
        return memory.recap(session);
    }

    /**
     * Narrates one turn: brings the summary up to date (F09), frames the input with the mode, adds the
     * story so far and the hidden plot guidance, then runs the tool-use loop until the model answers with narration. The narration is
     * checked against the pinned and used lore (F08); contradictions become the turn's warnings and
     * never block it. The turn is returned, not added; the caller (SubmitTurnCommand) adds it so it can
     * be undone.
     *
     * @throws IllegalArgumentException if the input is empty
     * @throws LLMException if the model declines, fails or never finishes the narration
     */
    public Turn takeTurn(StorySession session, String input, InputModeStrategy mode) {
        if (input == null || input.isBlank()) {
            throw new IllegalArgumentException("Type something for the turn first.");
        }
        return narrate(session, session.nextTurnNumber(), input, input.strip(), mode);
    }

    /**
     * Writes the opening passage of a story that has just started (F01): the narrator sets the scene from
     * the scenario's opening situation, with the same tools, hidden plot guidance and consistency check
     * as a turn. The result is returned as turn number 0 with no user input; the caller stores it as the
     * session's opening, not as a turn.
     *
     * @throws IllegalStateException if the story has no scenario
     * @throws LLMException if the model declines, fails or never finishes the passage
     */
    public Turn openStory(StorySession session) {
        Scenario scenario = session.getScenario();
        if (scenario == null) {
            throw new IllegalStateException("Start a story before writing its opening.");
        }
        String situation = scenario.getOpeningSituation().isBlank()
                ? "Choose a fitting first scene from the premise and setting." : scenario.getOpeningSituation();
        return narrate(session, 0, situation, "", new OpeningModeStrategy());
    }

    /** Builds the turn prompt, runs the tool-use loop and checks the narration against the lore. */
    private Turn narrate(StorySession session, int number, String input, String userInput, InputModeStrategy mode) {
        String prompt = buildTurnPrompt(session, input, mode);
        LLMRequest request = new LLMRequest(systemPrompt, List.of(LLMMessage.user(prompt)), tools.schemas());
        Set<String> usedLore = new LinkedHashSet<>();
        String narration = runToolLoop(request, session, usedLore).strip();
        List<String> warnings = checker.check(narration, session, usedLore);
        return new Turn(number, mode.getName(), userInput, narration, List.copyOf(usedLore), warnings);
    }

    /**
     * Calls the model and, while it asks for tools, runs each call through the registry and sends the
     * results back. Lore ids returned by successful lookups are collected into {@code usedLore}.
     *
     * <p>The model sometimes writes the narration in the same reply as a tool call (for example marking
     * a pivotal event as reached) and then ends with an empty reply. The narration is then the latest
     * text it wrote during the loop, so a finished turn is not reported as "no narration" (Stage 3
     * defect D1, found by the KUMA preflight).
     *
     * <p>If the model has moved the hidden plot with update_plot and then ends with a reply shorter than
     * {@link #MIN_NARRATION_CHARS}, a stray line rather than the passage that shows the event, it is asked
     * once to write the full passage (Stage 3 defect D5, KUMA Case 09: after update_plot the reply was
     * one sentence). The longer of the two replies is kept.
     *
     * @return the narration
     */
    private String runToolLoop(LLMRequest request, StorySession session, Set<String> usedLore) {
        String latestText = "";
        boolean askedForMore = false;
        boolean plotUpdated = false;
        for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
            LLMResponse reply = llm.generate(request);
            if (reply.isRefused()) {
                throw new LLMException("Claude declined to continue the story with that input. Try rephrasing it.");
            }
            String text = reply.getText().strip();
            if (!text.isEmpty() && (text.length() >= latestText.length() || !askedForMore)) {
                latestText = text;
            }
            if (!reply.hasToolCalls()) {
                if (latestText.isBlank()) {
                    throw new LLMException("Claude returned no narration. Try again.");
                }
                if (plotUpdated && latestText.length() < MIN_NARRATION_CHARS && !askedForMore
                        && round + 1 < MAX_TOOL_ROUNDS) {
                    askedForMore = true;
                    request = request.withMessages(reply.getAssistantMessage(), LLMMessage.user(TOO_SHORT));
                    continue;
                }
                return latestText;
            }
            List<LLMToolResult> results = new ArrayList<>();
            for (LLMToolCall c : reply.getToolCalls()) {
                ToolResult result = tools.execute(new ToolCall(c.id(), c.name(), c.arguments()), session);
                if (result.success()) {
                    usedLore.addAll(result.loreIds());
                    plotUpdated |= UpdatePlotTool.NAME.equals(c.name());
                }
                results.add(new LLMToolResult(c.id(), result.content(), !result.success()));
            }
            request = request.withMessages(reply.getAssistantMessage(), LLMMessage.toolResults(results));
        }
        throw new LLMException("Claude kept looking things up without finishing the turn. Try again.");
    }

    private String buildTurnPrompt(StorySession session, String input, InputModeStrategy mode) {
        memory.summarizeIfNeeded(session);
        StringBuilder sb = new StringBuilder();
        if (session.getScenario() != null) {
            sb.append("## Scenario\n").append(session.getScenario().describe()).append("\n\n");
        }
        if (!session.getCharacters().isEmpty()) {
            sb.append("## Known characters (look them up with get_character)\n")
                    .append(String.join(", ", session.getCharacters().stream().map(Character::getName).toList()))
                    .append("\n\n");
        }
        String context = memory.buildContext(session);
        sb.append("## Story so far\n").append(context.isEmpty() ? "This is the first turn." : context).append("\n\n");
        String guidance = planner.planStep(session, input);
        if (!guidance.isEmpty()) {
            sb.append("## Hidden plot guidance (never reveal this)\n").append(guidance).append("\n\n");
        }
        sb.append("## This turn (").append(mode.getName()).append(" mode)\n").append(mode.frame(input));
        return sb.toString();
    }

    /**
     * The JSON object in a reply, ignoring any text or code fence around it; null if there is none or it
     * cannot be read.
     */
    static JsonNode jsonObjectIn(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            JsonNode node = JSON.readTree(text.substring(start, end + 1));
            return node.isObject() ? node : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Reads src/main/resources/prompts/{name}.txt. */
    static String loadPrompt(String name) {
        try (InputStream in = StoryAgent.class.getResourceAsStream("/prompts/" + name + ".txt")) {
            if (in == null) {
                throw new IllegalStateException("The prompt file prompts/" + name + ".txt is missing.");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
