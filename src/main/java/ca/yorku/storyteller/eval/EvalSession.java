package ca.yorku.storyteller.eval;

import ca.yorku.storyteller.controller.StoryController;
import ca.yorku.storyteller.llm.LLMException;
import ca.yorku.storyteller.model.Character;
import ca.yorku.storyteller.model.LoreEntry;
import ca.yorku.storyteller.model.LoreProposal;
import ca.yorku.storyteller.model.Scenario;
import ca.yorku.storyteller.model.Turn;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The text front end the KUMA evaluation drives: one instance per KUMA Case, so the story, lore,
 * characters, proposals and undo history carry over from one input to the next. Like StoryCLI it only
 * forwards to {@link StoryController} and formats what it gets back; it holds no story logic.
 *
 * <p>Routing: before a story is started, plain text is the story idea (F01, F05); after that, plain
 * text is a Do-mode turn (F04). Inputs starting with "/" are commands (see {@link #HELP}). The hidden
 * pivotal events are never part of a reply.
 *
 * <p>Features: F01-F05, F07, F10, F12 (Stage 3 evaluation entry).
 * <p>Patterns: MVC (View).
 */
public class EvalSession {

    static final String HELP = """
            Commands (plain text before a story starts is the story idea; after that it is a Do-mode turn):
              /do <action>          your character attempts an action
              /say <words>          your character speaks
              /story <text>         write part of the story yourself; the storyteller continues it
              /undo                 undo the last turn
              /retry                write the last turn again from the same input
              /end                  have the storyteller write the ending
              /lore [words]         list lore entries, or search them
              /lore add <title> | <content> [| tag, tag]   add a lore entry
              /pin <id>  /unpin <id>                         mark a lore entry as canon, or not
              /characters           list characters
              /char add <name> | <description> [| trait, trait]   add a character
              /proposals            list lore the storyteller has proposed
              /approve <id>  /reject <id>                    decide on a proposal
              /status               show the story title, turn count and pending proposals
              /help                 show this list
            A command is the whole input. Only /do, /say and /story may run over several lines.""";

    private final StoryController controller;

    /** Opens an empty story, so lore and characters can be added before it starts. */
    public EvalSession(StoryController controller) {
        this.controller = controller;
        controller.newSession();
    }

    /**
     * Handles one evaluation input and returns the text the user would see. Mistakes the app reports to
     * the user (bad input, wrong state, a failed or declined model call) are returned as "Error: ..."
     * replies, as the GUI and CLI show them; any other exception is a defect and is thrown.
     */
    public String answer(String input) {
        String text = input == null ? "" : input.strip();
        if (text.isEmpty()) {
            return "Error: Type something first. Send /help for the commands.";
        }
        try {
            return text.startsWith("/") ? command(text) : plainText(text);
        } catch (IllegalArgumentException | IllegalStateException | LLMException e) {
            return "Error: " + e.getMessage();
        }
    }

    private String plainText(String text) {
        if (!controller.isStarted()) {
            return start(text);
        }
        return turn(text, "Do");
    }

    /** Commands that take no arguments; anything after them is refused instead of silently ignored. */
    private static final Set<String> NO_ARGUMENTS = Set.of("help", "undo", "retry", "end", "characters", "chars",
            "proposals", "status");

    /** Commands whose argument is story text, which may run over several lines. */
    private static final Set<String> TEXT_ARGUMENT = Set.of("do", "say", "story");

    private String command(String text) {
        String[] parts = text.substring(1).strip().split("\\s+", 2);
        String cmd = parts[0].toLowerCase(Locale.ROOT);
        String arg = parts.length > 1 ? parts[1].strip() : "";
        checkShape(cmd, arg, text.contains("\n"));
        return switch (cmd) {
            case "help" -> HELP;
            case "do", "say", "story" -> turn(require(arg, "/" + cmd + " <text>"), cmd);
            case "undo" -> {
                controller.undoTurn();
                yield "Undone. The story now has " + controller.getSession().getTurns().size() + " turns.";
            }
            case "retry" -> describeTurn(controller.retryTurn());
            case "end" -> "The End.\n\n" + controller.requestEnding();
            case "lore" -> lore(arg);
            case "pin", "unpin" -> pin(require(arg, "/" + cmd + " <id>"), cmd.equals("pin"));
            case "characters", "chars" -> listCharacters();
            case "char" -> addCharacter(arg);
            case "proposals" -> listProposals();
            case "approve", "reject" -> resolve(require(arg, "/" + cmd + " <id>"), cmd.equals("approve"));
            case "status" -> status();
            default -> throw new IllegalArgumentException("Unknown command /" + cmd + ". Send /help for the list.");
        };
    }

    /**
     * Refuses a command whose shape is wrong, so nothing is done with input the user did not mean as
     * the command (Stage 3 defect D6, KUMA Cases 01, 02, 04 and 07): extra lines after a one-line command
     * (they used to become part of a lore entry or a search), and arguments after a command that takes
     * none (for example "/characters add ...", which listed the characters and dropped the rest).
     */
    private static void checkShape(String cmd, String arg, boolean severalLines) {
        if (severalLines && !TEXT_ARGUMENT.contains(cmd)) {
            throw new IllegalArgumentException("/" + cmd + " takes one line, but more lines followed it. "
                    + "Nothing was changed; send the command again on a single line.");
        }
        if (!arg.isEmpty() && NO_ARGUMENTS.contains(cmd)) {
            String hint = (cmd.equals("characters") || cmd.equals("chars")) && isAdd(arg)
                    ? " To add a character, use /char add <name> | <description>." : " Send /help for the commands.";
            throw new IllegalArgumentException("/" + cmd + " takes no arguments, so nothing was done." + hint);
        }
    }

    // ---- story ----

    private String start(String idea) {
        Scenario scenario = controller.generateScenario(idea);
        boolean opened = controller.startStory(scenario, "");
        Scenario s = controller.getSession().getScenario();
        StringBuilder sb = new StringBuilder("Started a new story: ").append(s.getTitle()).append('\n');
        appendField(sb, "Premise", s.getPremise());
        appendField(sb, "Tone", s.getTone());
        appendField(sb, "Setting", s.getSetting());
        appendField(sb, "Opening", s.getOpeningSituation());
        if (!opened) {
            return sb.append("\nThe storyteller could not write the opening passage this time. "
                    + "Say what your character does to take the first turn.").toString();
        }
        return sb.append('\n').append(describeTurn(controller.getSession().getOpening())).toString();
    }

    private String turn(String input, String mode) {
        return describeTurn(controller.submitTurn(input, mode));
    }

    private String describeTurn(Turn turn) {
        StringBuilder sb = new StringBuilder(turn.getNarration());
        for (String warning : turn.getWarnings()) {
            sb.append("\n\nConsistency warning: ").append(warning);
        }
        List<LoreProposal> pending = controller.listPendingProposals();
        if (!pending.isEmpty()) {
            sb.append("\n\nProposed lore waiting for your approval (/approve <id> or /reject <id>):");
            for (LoreProposal p : pending) {
                sb.append("\n  [").append(p.getId()).append("] ").append(p.getTitle()).append(": ").append(p.getContent());
            }
        }
        if (controller.isEndingSuggested()) {
            sb.append("\n\nThe story has reached a natural close. Send /end for the ending, or keep playing.");
        }
        return sb.toString();
    }

    // ---- lore, characters, proposals ----

    private String lore(String arg) {
        if (isAdd(arg)) {
            String[] fields = fields(arg.substring(3), 2, "/lore add <title> | <content> [| tag, tag]");
            LoreEntry entry = new LoreEntry(null, fields[0], fields[1], list(fields, 2), false);
            controller.saveLoreEntry(entry);
            return "Added lore [" + entry.getId() + "] " + entry.getTitle() + ".";
        }
        List<LoreEntry> entries = arg.isEmpty() ? controller.getSession().getLoreBook().getAll() : controller.searchLore(arg);
        if (entries.isEmpty()) {
            return arg.isEmpty() ? "The lore book is empty." : "No lore matches \"" + arg + "\".";
        }
        StringBuilder sb = new StringBuilder(arg.isEmpty() ? "Lore:" : "Lore matching \"" + arg + "\":");
        for (LoreEntry e : entries) {
            sb.append("\n  [").append(e.getId()).append("] ").append(e.isPinned() ? "(canon) " : "")
                    .append(e.getTitle()).append(": ").append(e.getContent());
        }
        return sb.toString();
    }

    private String pin(String id, boolean pinned) {
        LoreEntry entry = controller.getLoreEntry(id);
        entry.setPinned(pinned);
        controller.saveLoreEntry(entry);
        return (pinned ? "Pinned [" : "Unpinned [") + entry.getId() + "] " + entry.getTitle() + ".";
    }

    private String listCharacters() {
        List<Character> characters = controller.listCharacters();
        if (characters.isEmpty()) {
            return "There are no characters yet.";
        }
        StringBuilder sb = new StringBuilder("Characters:");
        for (Character c : characters) {
            sb.append("\n  ").append(c.describe().replace("\n", "\n    "));
        }
        return sb.toString();
    }

    private String addCharacter(String arg) {
        if (!isAdd(arg)) {
            throw new IllegalArgumentException("Usage: /char add <name> | <description> [| trait, trait]");
        }
        String[] fields = fields(arg.substring(3), 2, "/char add <name> | <description> [| trait, trait]");
        Character c = new Character(fields[0], fields[1], list(fields, 2));
        controller.saveCharacter(null, c);
        return "Added character " + c.getName() + ".";
    }

    private String listProposals() {
        List<LoreProposal> pending = controller.listPendingProposals();
        if (pending.isEmpty()) {
            return "No lore proposals are waiting.";
        }
        StringBuilder sb = new StringBuilder("Proposed lore waiting for your approval:");
        for (LoreProposal p : pending) {
            sb.append("\n  [").append(p.getId()).append("] ").append(p.getTitle()).append(": ").append(p.getContent());
        }
        return sb.toString();
    }

    private String resolve(String id, boolean approved) {
        controller.resolveProposal(id, approved);
        return approved ? "Approved " + id + "; it is now in the lore book." : "Rejected " + id + "; nothing was added.";
    }

    private String status() {
        var s = controller.getSession();
        if (!controller.isStarted()) {
            return "No story started yet. Send a story idea in plain text to start one. Lore entries: "
                    + s.getLoreBook().size() + ", characters: " + s.getCharacters().size() + ".";
        }
        return "Story: " + s.getScenario().getTitle() + ". Turns: " + s.getTurns().size()
                + ". Lore entries: " + s.getLoreBook().size() + ". Characters: " + s.getCharacters().size()
                + ". Pending proposals: " + s.getPendingProposals().size() + "." + (s.isEnded() ? " The story has ended." : "");
    }

    // ---- parsing helpers ----

    /** True for "add" or "add ...", the sub-command that creates an entry (not a search for "address"). */
    private static boolean isAdd(String arg) {
        String a = arg.toLowerCase(Locale.ROOT);
        return a.equals("add") || a.startsWith("add ");
    }

    private static String require(String arg, String usage) {
        if (arg.isEmpty()) {
            throw new IllegalArgumentException("Usage: " + usage);
        }
        return arg;
    }

    /** Splits "a | b | c" into trimmed fields; at least {@code min} non-empty fields are required. */
    static String[] fields(String text, int min, String usage) {
        String[] f = Arrays.stream(text.split("\\|", -1)).map(String::strip).toArray(String[]::new);
        if (f.length < min || Arrays.stream(f, 0, min).anyMatch(String::isEmpty)) {
            throw new IllegalArgumentException("Usage: " + usage);
        }
        return f;
    }

    /** The comma-separated list in field {@code index}, or an empty list if there is none. */
    private static List<String> list(String[] fields, int index) {
        if (fields.length <= index || fields[index].isBlank()) {
            return List.of();
        }
        return Arrays.stream(fields[index].split(",")).map(String::strip).filter(t -> !t.isEmpty()).toList();
    }

    private static void appendField(StringBuilder sb, String label, String value) {
        if (value != null && !value.isBlank()) {
            sb.append(label).append(": ").append(value.strip()).append('\n');
        }
    }
}
