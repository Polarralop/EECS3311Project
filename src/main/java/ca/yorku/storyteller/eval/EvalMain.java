package ca.yorku.storyteller.eval;

import ca.yorku.storyteller.agent.StoryAgent;
import ca.yorku.storyteller.controller.StoryController;
import ca.yorku.storyteller.llm.ClaudeAdapter;
import ca.yorku.storyteller.llm.LLMException;
import ca.yorku.storyteller.persistence.JsonSessionRepository;
import io.github.cdimascio.dotenv.Dotenv;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * KUMA evaluation entry point, adapted from the course template's EvalMain:
 * {@code java -jar storyteller-eval.jar --eval-session}.
 *
 * <p>One process is one KUMA Case: the controller, agent and story are created once, before the input
 * loop, so every input in the Case continues the same story. Each stdin line is one JSON request; each
 * gets exactly one JSON response line on stdout with the same id. stdout carries only JSON; diagnostics
 * go to stderr. A protocol or agent defect exits with code 1; a missing API key exits with 1 before
 * reading input; wrong arguments exit with 2.
 *
 * <p>Features: Stage 3 evaluation entry.
 */
public final class EvalMain {

    private EvalMain() {
    }

    public static void main(String[] args) {
        if (args.length != 1 || !args[0].equals("--eval-session")) {
            System.err.println("Usage: java -jar storyteller-eval.jar --eval-session");
            System.exit(2);
        }
        EvalTelemetry telemetry = new EvalTelemetry();
        EvalSession session;
        try {
            session = createSession(telemetry);
        } catch (LLMException | IOException e) {
            System.err.println("Cannot start the evaluation session: " + e.getMessage());
            System.exit(1);
            return;
        }
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        PrintWriter out = new PrintWriter(System.out, true, StandardCharsets.UTF_8);
        System.exit(run(session, telemetry, in, out, System.err));
    }

    /**
     * The real app wired for evaluation: Claude through ClaudeAdapter (key from ANTHROPIC_API_KEY, model
     * from STORYTELLER_MODEL, both read from the environment or .env), with the model and tool calls
     * traced, and saves in a throwaway folder.
     *
     * @throws LLMException if no API key is set
     */
    static EvalSession createSession(EvalTelemetry telemetry) throws IOException {
        Dotenv env = Dotenv.configure().ignoreIfMissing().load();
        ClaudeAdapter claude = ClaudeAdapter.create(env.get("ANTHROPIC_API_KEY", ""), env.get("STORYTELLER_MODEL", ""));
        TracingLLMClient llm = new TracingLLMClient(claude, claude.getModelName(), telemetry);
        StoryAgent agent = StoryAgent.create(llm, new TracingToolRegistry(telemetry));
        Path saves = Files.createTempDirectory("storyteller-eval");
        return new EvalSession(new StoryController(new JsonSessionRepository(saves), agent));
    }

    /**
     * Reads requests until end of input and answers each one.
     *
     * @return 0 at end of input; 1 if a request is malformed, the agent fails unexpectedly or the
     *         response pipe is closed
     */
    static int run(EvalSession session, EvalTelemetry telemetry, BufferedReader in, PrintWriter out, PrintStream err) {
        int count = 0;
        try {
            String line;
            while ((line = in.readLine()) != null) {
                count++;
                EvalProtocol.Request request = EvalProtocol.parse(line);
                String answer;
                boolean exported;
                try (EvalTrace trace = EvalTrace.fromSettings(request.otlp())) {
                    answer = answerTraced(session, telemetry, trace, request.input());
                    exported = trace.delivered();
                }
                if (!exported && !request.otlp().isEmpty()) {
                    err.println("Input " + request.id() + ": trace export not confirmed; returning the actual answer.");
                }
                out.println(EvalProtocol.response(request.id(), answer, exported));
                out.flush();
                if (out.checkError()) {
                    err.println("The response pipe is closed.");
                    return 1;
                }
            }
            err.println("Evaluation session finished after " + count + " inputs.");
            return 0;
        } catch (IOException | RuntimeException e) {
            err.println("Evaluation failed on input line " + count + ": "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
            return 1;
        }
    }

    /** Answers one input inside an "invoke_agent" span that parents its model and tool spans. */
    private static String answerTraced(EvalSession session, EvalTelemetry telemetry, EvalTrace trace, String input) {
        telemetry.use(trace.tracer());
        Span span = trace.tracer().spanBuilder("invoke_agent storyteller").startSpan();
        span.setAttribute("gen_ai.operation.name", "invoke_agent");
        try (Scope ignored = span.makeCurrent()) {
            String answer = session.answer(input);
            span.setStatus(answer.startsWith("Error: ") ? StatusCode.ERROR : StatusCode.OK);
            return answer;
        } catch (RuntimeException e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
            telemetry.reset();
        }
    }
}
