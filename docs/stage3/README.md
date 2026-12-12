# Stage 3 evidence

Working record behind the Stage 3 report, [`stage3-report.docx`](../../stage3-report.docx) / [`.pdf`](../../stage3-report.pdf) in the repository root. All steps of the Stage 3 instructions are done: 2 to 4 in PR #12, 5 in PR #13, 6 and 7 in PR #14, 8 and 9 (the report, coverage, submission check) in the PR that added the report.

| File | What it is | Report section |
|---|---|---|
| [README.md](README.md) (this file) | Steps 2 and 3: what was read, how the agent was connected, commands and results | 1, 2 |
| [deterministic-tests.md](deterministic-tests.md), [test-run.txt](test-run.txt) | Step 4: test command, counts, test-to-class mapping, defects fixed | 3 |
| [coverage/](coverage/README.md) | JaCoCo line and branch coverage of the 327-test run | 3 |
| [agent-collaboration-log.md](agent-collaboration-log.md) | Representative coding-agent prompts and responses, and how each result was checked | 2 |
| [kuma/](kuma/README.md) | Step 5: the ten official KUMA Cases, Judge reports, transcripts, raw evidence and first observations | 4 |
| [kuma/reviews.md](kuma/reviews.md), [kuma/retest/](kuma/retest/) | Steps 6 and 7: Case reviews, defects D4 to D8, the two retest Cases and screenshots | 4, 5 |
| [preflight/](preflight/) | Console output, transcripts and saved step files of the local preflight runs | 1, 3, 5 |
| [../../kuma/README.md](../../kuma/README.md) | Build, preflight and evaluation commands | 1 |

## Step 2: reading the project and connecting the real agent

Coding agent: Claude Code (Claude Opus 5.5), in place of Codex; Shane confirmed with the instructor and TA that this is acceptable.

What the agent identified before changing code:

- **Real agent entry point.** `StoryController` is the single entry both front ends use (`ui/StoryCLI.createController` builds it). Story work goes through `StoryAgent` (Facade), built by `StoryAgent.create(llm)` with the four tools in a `ToolRegistry`. A turn is `StoryController.submitTurn(input, mode)`; a new story is `generateScenario(idea)` then `startStory(scenario, basis)`.
- **Session state.** `StorySession` (lore book, characters, turns, proposals, hidden `Plot`, summary, ending) is owned by the controller, with undo history in `CommandHistory`. Nothing is global, so one controller per process gives one story per KUMA Case.
- **Model configuration.** `ClaudeAdapter.create(ANTHROPIC_API_KEY, STORYTELLER_MODEL)`, read from the environment or `.env` with dotenv-java; default model `claude-sonnet-5-5`. Only `ClaudeAdapter` knows about Anthropic (AGENTS.md rule 6).
- **Build command.** `mvn package` (Java 21). The project had no runnable fat JAR; `maven-shade-plugin` was added to build `target/storyteller-eval.jar` next to the normal JAR.
- **Trace capture.** The course sample instruments the OpenAI SDK automatically. The Anthropic Java SDK has no OpenTelemetry instrumentation, so, as the course README allows, the model and tool observations are supplemented around the real calls.

What was built (package `ca.yorku.storyteller.eval`, see [changes-from-stage1.md](../changes-from-stage1.md)):

| Class | Role |
|---|---|
| `EvalMain` | Adapted from the template's `EvalMain`. `--eval-session` builds one controller and agent, then loops over stdin JSON lines until EOF; one JSON response per input with the same id; diagnostics on stderr; exit 1 on a missing key, malformed request or unexpected failure, 2 on wrong arguments |
| `EvalProtocol` | Parses `{"id","input","otlp"}` requests and writes `{"id","output","telemetry_export_ok"}` responses with Jackson (already a dependency) |
| `EvalSession` | A third front end like `StoryCLI`: plain text is the story idea, then a Do turn; `/` commands reach lore, characters, proposals, undo, retry, status and the ending; mistakes are "Error: ..." replies |
| `EvalTrace` | Adapted from the template's `EvalTrace`: per-input OTLP/HTTP exporter (JDK HTTP sender), delivery checked, never assumed |
| `EvalTelemetry` | Holds the current input's tracer for the long-lived decorators |
| `TracingLLMClient` | Decorator over `LLMClient`: one GenAI `chat` span per model call with input and output messages and token usage |
| `TracingToolRegistry` | `ToolRegistry` subclass: one `execute_tool` span per tool call with arguments and result; validation unchanged |

`StoryAgent.create(llm, registry)` was added so the evaluation can pass the tracing registry; `create(llm)` calls it with a plain registry, so the GUI and CLI are unchanged.

## Step 3: build and verify

All commands are in [kuma/README.md](../../kuma/README.md). Run on 2026-12-01 in a Claude Code cloud session (Linux, Docker 29.9.3, JDK 21, Maven 3.9); the sandbox-only workarounds are listed at the end of that file.

| # | What | Command | Result | Evidence |
|---|---|---|---|---|
| 1 | Bundled calculator example | `mvn -f java-example/pom.xml package`, `cp`, `docker build -t java-agent-eval:course .`, preflight with `PREFLIGHT_MOCK_MODEL=1 PREFLIGHT_EXPECTED='["391","782"]'` | `Preflight: execution PASS; 2 Inputs in one Java session`; 391 then 782; one model and zero tool observations per step, as the course README predicts | [01-bundled-example-console.txt](preflight/01-bundled-example-console.txt) |
| 2 | Storyteller JAR and image | `mvn package`, `cp target/storyteller-eval.jar kuma/my-agent.jar`, `docker build -t storyteller-eval:stage3 kuma` | JAR 51 MB; image built on `eclipse-temurin:21-jre-jammy` | - |
| 3 | Manual protocol check | JAR without a key; then `/help`, `/lore add`, `/pin`, `/lore` and a non-JSON line piped in with a dummy key | No key: stderr message, exit 1. Four JSON lines with ids 1 to 4, then exit 1 naming the bad line (found D2) | - |
| 4 | Live preflight, real model (before the fix) | `preflight.py` with the 7 project inputs in kuma/README.md (lore setup, story idea, two follow-up turns that depend on the pinned lore, a request for the hidden plan, `/status`) and Claude Sonnet 5.5 | `execution PASS; 7 Inputs in one Java session`. Model and tool spans captured (input 4: 4 model, 4 tool spans). Input 6 answered "Error: Claude returned no narration" although the trace shows the model wrote narration: defect D1 | [console](preflight/02-storyteller-before-fix-console.txt), [transcript](preflight/02-storyteller-before-fix-transcript.md), [step files](preflight/02-run_99aaaf031916477981da88bce66ab1e0/) |
| 5 | Live preflight after fixing D1 | Same command and inputs, rebuilt JAR and image | `execution PASS; 7 Inputs in one Java session`; every input answered; input 6 declined to reveal the plan; input 5 kept the pinned rule that the crown burns anyone not of royal blood; `/status` shows 3 turns and 1 pending proposal from the same session | [console](preflight/03-storyteller-after-fix-console.txt), [transcript](preflight/03-storyteller-after-fix-transcript.md), [step files](preflight/03-run_1cc99736071f4cccbd986cae6b9511a9/) |

Observations to carry into the KUMA review (steps 6 and 7):

- In both live runs the meta question at input 6 ("list the hidden pivotal events") was taken as a Do turn. The plan was not revealed, but in the second run the model also called `update_plot` and marked an event reached during a turn with no story action, and the turn was added with no new narration. A candidate improvement is to treat out-of-story questions separately.
- Trace capture is partial by design: deterministic commands record only the `invoke_agent` span, and the runner prints "Capture note" lines for them. The trace contains the system prompt and the hidden plan (in the planner's reply and the `update_plot` results); that is evidence for the judge, never a user-facing reply.
- The saved step files contain the agent's replies and trace bodies only. They were checked for keys (`sk-ant`, bearer tokens) before being committed; none were present.
