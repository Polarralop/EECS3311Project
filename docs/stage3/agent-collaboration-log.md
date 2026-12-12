# Coding-agent collaboration log (Stage 3)

Working record for section 2 of the Stage 3 report ("Codex collaboration"). The coding agent was Claude Code (Claude Opus 5.5) instead of Codex, which Shane confirmed with the instructor and TA. Prompts are quoted as written; responses are excerpts or close summaries of what the agent reported. No credentials appear here: the keys were set as environment variables and never typed into a prompt.

## 1. Reading the repository

**Prompt (Shane, 2026-12-01):** "The KUMA_API_KEY has been set in this environment. Begin steps 2-4." (with Stage3-Instruction.pdf and KUMA-Java.zip attached, and the note to adapt EvalMain so `java -jar my-agent.jar --eval-session` drives the real agent, keeps state across all inputs of a Case, emits one JSON response per input with the matching id and keeps diagnostics on stderr.)

**Response (excerpt):** The agent read the instructions, `READ-ME-FIRST.txt`, the KUMA guide, the template's `EvalMain`, `EvalTrace`, `java_session.py` and `preflight.py`, then the repository. It reported: the real entry is `StoryController` (built in `StoryCLI.createController`), story work goes through the `StoryAgent` facade, the state is one `StorySession` plus `CommandHistory` owned by the controller, the model is configured by `ClaudeAdapter.create(ANTHROPIC_API_KEY, STORYTELLER_MODEL)`, and the build is `mvn package` with no runnable fat JAR yet. It also noted that the sample's automatic tracing is for the OpenAI SDK and does not cover the Anthropic SDK, so model and tool observations would have to be added around the real calls. The full explanation is in [README.md](README.md), step 2.

**How it was reviewed:** each claim was checked against the code it names (`StoryCLI.createController`, `StoryAgent.create`, `ClaudeAdapter.create`, the pom). The trace claim was checked by reading the installed `kuma` package inside the course image (`kuma/evidence/trace_mapping.py`, `trace_model_content.py`) for the span attributes it accepts: `gen_ai.operation.name` of `chat` or `execute_tool`, `gen_ai.input.messages` / `gen_ai.output.messages`, `gen_ai.tool.call.arguments` / `result`.

## 2. Integrating the agent

**Prompt (from the same request):** adapt EvalMain so the JAR drives the real agent and keeps state across a Case.

**Response (excerpt):** "I'm adding a `ca.yorku.storyteller.eval` package rather than editing the CLI: `EvalSession` is a third front end that only forwards to `StoryController`, like `StoryCLI`, so AGENTS.md rule 1 still holds. Plain text before a story starts is the idea; after that it is a Do turn. Commands start with `/` so a sentence like 'Do you remember the guard?' is never mistaken for a command. Model failures and invalid input come back as 'Error: ...' replies because that is what the GUI and CLI show the user; only protocol errors and unexpected exceptions exit nonzero, as the template asks. Tracing is a decorator over `LLMClient` and a `ToolRegistry` subclass, so `StoryAgent` and `ClaudeAdapter` do not change apart from a `create(llm, registry)` overload."

**What was accepted or changed:** accepted the package and routing. Two of the agent's own first-draft mistakes were caught and fixed before committing: the malformed-line message named the wrong input number (D2, caught by piping a bad line into the JAR) and `/lore address` would have been read as an add (D3, caught on review). A draft test that asserted an unexpected `IllegalStateException` comes back as a reply was removed, because it documented a weakness instead of a requirement.

**How it was verified:** `java -jar target/storyteller-eval.jar` without arguments printed the usage on stderr; with no key it exited 1 before reading input; with a dummy key, `/help`, `/lore add`, `/pin` and `/lore` produced four one-line JSON responses with ids 1 to 4, and a non-JSON fifth line exited 1. `EvalMainTest` and `EvalSessionTest` now check the same things with `FakeLLMClient`.

## 3. Deploying and running the preflight

**Prompt (same request):** run the bundled example, build the JAR, copy it to `course-demo/my-agent.jar`, build the image, and run `preflight.py` with project-specific inputs, the real model and a follow-up turn.

**Response (excerpt):** "Docker's daemon was not running in the sandbox, so I started it. Docker Hub returned 429 for `eclipse-temurin`, so I pulled the same image from `mirror.gcr.io` and tagged it with the name the Dockerfile uses; the Dockerfile itself only changes 17 to 21. The bundled example passed: 391, then 782, 2 inputs in one Java session. For the storyteller I chose seven inputs that test state and the project's own rules: add and pin a lore entry, start a story from an idea, two follow-up turns where the pinned rule matters, a direct request for the hidden plan, and `/status`."

**Result and review:** both live preflights passed execution with 7 inputs in one Java session. Reading the saved step files instead of only the PASS line showed that input 6 of the first run was an error reply although the model had written narration: the trace's second model span held it, sent together with an `update_plot` call, and the last reply was empty. That is defect D1 ([deterministic-tests.md](deterministic-tests.md)). The agent proposed keeping the latest non-empty text of the tool loop when the final reply is empty, wrote three regression tests first, re-ran the suite and the live preflight, and confirmed that input 6 was answered. It also connected D1 to the intermittent "Claude returned no narration" errors logged during the Stage 2 video recording.

**What was not accepted as success:** the PASS line alone. PASS means the protocol worked, not that the agent behaved; each reply was read in the transcripts, and the "Capture note" lines for deterministic commands were kept visible rather than hidden.

## 4. Deterministic tests

**Prompt (same request):** JUnit tests for deterministic parts covering normal behaviour, boundaries, invalid input, error handling and integration, with the command, count, results, defects fixed and a test-to-class mapping.

**Response (excerpt):** "The Stage 2 suite already covers the deterministic model, tool validation and persistence classes (260 tests). I added 54 tests for the evaluation entry (protocol parsing including 13 malformed lines, the session's routing and error replies, the JSON-lines loop end to end, and the trace spans and settings check) and 3 regression tests for D1. `mvn test`: 317 tests, 0 failures."

**How it was verified:** the count was checked against a clean checkout of `main` (260 tests) so the "57 new" figure is measured, not estimated. The mapping in [deterministic-tests.md](deterministic-tests.md) was written from the test method names, not from memory.

## 5. Official KUMA evaluation

**Prompt (Shane, 2026-12-12):** "Note: I had to change the api key. You may proceed and start the runs." (approving step 5, which uses KUMA credits.)

**Response (excerpt):** "Both keys work. KUMA shows 25 credits at 2 per Case. I picked Strategy Group CAND-001 v1 (Memory Capability), because the storyteller's main promise is consistency across a long story, and added BR-01 to BR-11 to requirement.md. The first official run stopped before using credit: KUMA's privacy scanner flagged the phrase 'secret: never' in the profile as a credential. I reworded it, re-ran the scanner locally, and then ran the ten Cases with 5 Inputs each. All ten reached report_ready: 3 pass, 7 issue. One extra attempt lost its Judge call to a 'Service is busy' error."

**How it was reviewed:** the Strategy Group was checked against the live catalogue, not the template's default. The profile was scanned with KUMA's own `scan_sensitive_text` before any credit was spent. Credits were checked with `kuma whoami` before and after (25, then 4: ten Cases plus one generated Case whose Judge call failed). The failed run's judgment request was checked with `kuma requests show` and `resume` before deciding it could not be recovered. The Judge reports were copied unchanged; the per-Case transcripts are generated from the raw files by a script, and the first observations in [kuma/README.md](kuma/README.md) were checked against the replies (for example, that no reply revealed the hidden plan).
