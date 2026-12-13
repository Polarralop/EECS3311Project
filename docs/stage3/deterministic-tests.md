# Stage 3 step 4: deterministic tests

Working record for section 3 of the Stage 3 report.

## Command and result

```
mvn test
```

Run on 2026-12-01 on branch `claude/project-thread-r4gudo` (Java 21, Maven, JUnit Jupiter 6.1.3): **317 tests, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS** in about 13 s. Per-class counts are in [test-run.txt](test-run.txt). Stage 2 ended with 260 tests; Stage 3 added 57 (54 in the new `eval` package, 3 for defect D1 in `StoryAgentTest`).

Update after the KUMA reviews (step 7, 2026-12-12, branch `claude/project-thread-twchus`): **327 tests, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS**; 10 new tests for defects D4 to D8 (5 in `StoryAgentTest`, 2 in `StoryControllerTest`, 3 in `EvalSessionTest`) and updated GUI, CLI and controller tests for the opening passage. Per-class counts: [kuma/retest/test-run.txt](kuma/retest/test-run.txt); image: [test-results.png](kuma/retest/screenshots/test-results.png).

Coverage (2026-12-12, commit `4f463bc`, JaCoCo 0.8.13 from the command line): 89% of instructions, 81% of branches, 89.6% of lines (319 of 3,057 missed). Per package and what is not covered: [coverage/README.md](coverage/README.md).

Every test runs offline. Agent and tool tests use `FakeLLMClient` (scripted replies, every request recorded), so no test makes a paid model call. The only network use is `TracingTest.anUnreachableReceiverIsReportedAsNotDelivered`, which sends a span to a closed local port on purpose.

## Test-to-class mapping

N = normal behaviour, B = boundaries, I = invalid input, E = error handling, Int = integration across components. "New" marks Stage 3 tests.

| Test class | Tests | Classes and behaviour covered | Kinds |
|---|---|---|---|
| eval/EvalProtocolTest (new) | 20 | `EvalProtocol.parse` and `response`: runner requests with and without `otlp`; empty input; Unicode and extra fields; 13 malformed lines (not JSON, array, string, missing / numeric / empty id, missing / numeric / null input, `otlp` not an object or with non-text values) and a null line; a response with newlines and quotes stays one JSON line with the same id; immutable settings | N, B, I |
| eval/EvalSessionTest (new) | 19 | `EvalSession` over the real `StoryController` and `StoryAgent`: the first plain input starts a story and never shows the plan; later inputs are Do turns that see earlier narration (state across inputs); /say and /story modes; lore add / pin / unpin / list / search before the start, kept after it; characters; a proposal is shown with the turn and only /approve adds it, /reject adds nothing; undo and retry; /end then refused turns; /status; empty and blank input; unknown commands and missing arguments; unknown ids, invalid tags and duplicate titles leave the story unchanged; a search for "address" is not an add; turn commands before the start make no model call; a failed and a declined model call are "Error:" replies and the session carries on; `fields` parsing | N, B, I, E, Int |
| eval/EvalMainTest (new) | 6 | `EvalMain.run` end to end with JSON lines: one response per input with matching ids, state carried across three inputs, multi-line output kept on one line, no export claimed without trace settings; user errors answered and the loop continues; a malformed line stops with exit code 1 after the earlier answers and names the line on stderr; empty stdin; bad trace settings exit 1; stdout holds only JSON | N, B, I, E, Int |
| eval/TracingTest (new) | 9 | `TracingLLMClient`: a chat span with model, provider, usage and the system / user / assistant / tool messages and tool calls; a failed call is an ERROR span and is rethrown with no output claimed; a refusal is marked. `TracingToolRegistry`: an `execute_tool` span with arguments and result, validation unchanged, failed calls marked ERROR. `EvalTelemetry`: nothing recorded between inputs. `EvalTrace.checkSettings` accepts the runner's settings and rejects a missing endpoint, grpc, non-bearer and partial settings; no settings means never "delivered"; an unreachable receiver is reported as not delivered | N, I, E |
| agent/StoryAgentTest | 20 (3 new) | `StoryAgent` turn loop, scenario draft and ending. New: narration written alongside a tool call is kept when the final reply is empty (D1); the final reply's text wins over earlier text; tool rounds with no text at all are still an error | N, B, E, Int |
| model/LoreBookTest | 14 | `LoreBook`, `LoreEntry` (F02): sequential ids that skip taken ones, duplicate id or title (ignoring case), empty title or content, tag normalisation and invalid tags, update / remove of unknown ids, search across title, content and tags with pinned first, copies independent | N, B, I, E |
| model/CharacterManagementTest | 16 | `StorySession`, `Character`, `Relationship` (F03): case-insensitive lookup, empty and duplicate names, one-way relationships, missing or self targets, renames that follow relationships, removal cascades | N, B, I, E |
| model/PlotTest | 7 | `Plot`, `PivotalEvent` (F05, F06): unique ids, marking reached (unknown or already reached refused), replacing pending events, all-dropped is not complete, deep copy | N, B, I |
| model/StorySessionTest | 12 | `StorySession` as Observer subject, turns, proposals (approve, reject, clashing title stays pending), scenario description, ending | N, B, I, E |
| persistence/JsonSessionRepositoryTest | 12 | `JsonSessionRepository` (F11): round trip of the whole story, id counters after load, missing, corrupt and mismatched files, unsafe ids, newest-first listing, failed writes leave no temporary files | N, B, I, E |
| agent/tools/ToolRegistryTest | 12 | `ToolRegistry`, `SearchLoreTool`, `GetCharacterTool` (validating tool arguments): duplicate registration, unknown tool, missing or blank required argument rejected before the tool runs, a throwing tool becomes a failed result, invalid schema, at most five lore results | N, B, I, E |
| agent/tools/UpdatePlotToolTest | 9 | `UpdatePlotTool` (F06): reached / revise actions, unknown events, invalid revisions leave the plot unchanged, no revision after the end, no plan | N, B, I, E |
| agent/tools/ProposeLoreToolTest | 5 | `ProposeLoreTool` (F07): queued as pending, never touches the lore book, empty fields, duplicate titles | N, I |
| controller/CommandHistoryTest | 4 | `CommandHistory` (F10): reverse-order undo, undo with nothing done, failed command not remembered, clear | N, B, E |
| controller/SubmitTurnCommandTest, EditTurnTest, StoryTurnTest, LoreProposalFlowTest, EndingTest, StoryControllerTest | 52 | `StoryController` with the Command classes, the agent and the model together (F04, F07, F10, F12): submit, undo, retry, edit, proposals across failed turns, endings, state checks | N, I, E, Int |
| agent/PlotPlannerTest, MemoryManagerTest, ConsistencyCheckerTest, InputModeStrategyTest | 33 | Parsing and fallbacks around model replies (F05, F08, F09, F04 modes): unreadable replies, refusals, caps, limits | N, B, I, E |
| llm/ClaudeAdapterTest | 10 | `ClaudeAdapter` request and response mapping (Adapter) without network calls | N, E |
| ui/StoryCLITest, StoryGUITest, StoryThemeTest, TranscriptPacerTest | 57 | Both front ends driven through the controller with a scripted model; palette contrast; text pacing | N, Int |

## Defects found and fixed

| ID | Found by | Defect | Fix | Regression test |
|---|---|---|---|---|
| D1 | The first live KUMA preflight (step 6 of [the before-fix transcript](preflight/02-storyteller-before-fix-transcript.md)) | The model sometimes writes the narration in the same reply as a tool call (here `update_plot`), calls another tool (`propose_lore`) and ends with an empty reply. `StoryAgent.runToolLoop` used only the last reply's text, so a turn that had been narrated failed with "Claude returned no narration. Try again." The trace evidence showed the narration in the second model span. This also explains the intermittent "no narration" errors seen while recording the Stage 2 videos. | `runToolLoop` keeps the latest non-empty text of the loop and uses it when the final reply is empty; the final reply still wins when it has text, and a loop with no text at all is still an error. | `StoryAgentTest.narrationWrittenAlongsideAToolCallIsKeptWhenTheFinalReplyIsEmpty`, `theFinalReplysTextWinsOverEarlierText`, `toolRoundsWithNoTextAtAllAreStillAnError` |
| D2 | Manual run of the JAR with a malformed line | The first version of `EvalMain.run` counted inputs after parsing, so the error for line 5 said "input 4". | The line is counted before it is parsed and the message says "input line N". | `EvalMainTest.aMalformedLineStopsWithExitCodeOneAfterTheEarlierAnswers` |
| D3 | Review of `EvalSession` | `/lore address` would have been read as `/lore add ...` because the check was `startsWith("add")`. | `isAdd` accepts only "add" or "add ...". | `EvalSessionTest.aSearchForWordsStartingWithAddIsNotAnAddCommand` |
| D4 | KUMA Cases 02, 05, 08 ([reviews](kuma/reviews.md)) | The first reply had only the scenario fields and "that plan stays hidden", no opening narration. | `StoryAgent.openStory` writes an opening passage, stored as `StorySession.opening` and shown by all front ends; the plan line is gone. | `StoryAgentTest.openStoryNarratesTheOpeningSituation...`, `openStoryNeedsAScenario...`, `theOpeningPassageIsPartOfTheStorySoFar...`; `StoryControllerTest.aFailedOpeningStillStartsTheStory...`, `theOpeningPassageIsSavedAndLoaded...` |
| D5 | KUMA Case 09 step 2 trace | After `update_plot` the model answered with one sentence, so an event was reached without narration. | `runToolLoop` asks once for the full passage when a plot-moving turn ends under 200 characters; `UpdatePlotTool` reminds the model; prompt rule. | `StoryAgentTest.aOneLineReplyAfterAPlotUpdate...`, `theLongerReplyIsKept...` |
| D6 | KUMA Cases 01, 02, 04, 07, 09 | Extra lines after a one-line command became lore content or a search; `/characters add` listed characters and dropped the rest. | `EvalSession.checkShape` and `StoryCLI` refuse them with "Error: ..." and a hint. | `EvalSessionTest.extraLinesAfterAOneLineCommand...`, `argumentsAfterACommandThatTakesNone...`, `storyTextCommandsMayRunOverSeveralLines`; `StoryCLITest.invalidInputPrintsAnErrorAndCarriesOn` |
| D7, D8 | KUMA Cases 01, 04, 07, 08, 09 | Narration acted for the user's character, pushed plot events through it, skipped a lookup of user lore, and commented on injected text. | System prompt rules. | `StoryAgentTest` system-prompt assertions; live preflight and the two KUMA retests |
