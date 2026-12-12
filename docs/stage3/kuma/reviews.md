# Reviews of the ten official KUMA Cases and the retest (Stage 3 steps 6 and 7)

Written 2026-12-12 (Toronto time) from the Judge reports and trace evidence in this folder ([summary](README.md)). For every Judge issue the review says whether it is a real defect in the storyteller, a problem in our agent profile (`kuma/requirement.md`), or an artefact of how KUMA generated the Inputs, then what was changed. Defect numbers continue from D1 to D3 in [deterministic-tests.md](../deterministic-tests.md).

## Defects found

| ID | Defect | Cases | Fix (commit) | Regression tests |
|---|---|---|---|---|
| D4 | The first reply had no opening narration, only the scenario fields, and ended with "that plan stays hidden", which hints at the plan | 02, 05, 08 (and every Case's step 1) | `StoryAgent.openStory` writes an opening passage after planning, stored as `StorySession.opening`; the plan line is gone (`feat(agent): open each new story with a narrated opening passage`) | `StoryAgentTest.openStory*`, `theOpeningPassageIsPartOfTheStorySoFarForLaterTurns`; `StoryControllerTest.aFailedOpeningStillStartsTheStory...`, `theOpeningPassageIsSavedAndLoaded...`; `EvalSessionTest.theFirstPlainInputStartsAStory...`; GUI and CLI start tests |
| D5 | After `update_plot` the model answered with one sentence, so a pivotal event was "reached" without being narrated | 09 step 2 | Prompt rule, `UpdatePlotTool` reminder, and one request for the full passage when a plot-moving turn ends under 200 characters (`fix(agent): keep narration to the user's action...`) | `StoryAgentTest.aOneLineReplyAfterAPlotUpdateIsSentBackOnce...`, `theLongerReplyIsKept...` |
| D6 | Commands of the wrong shape were misread instead of refused: extra lines became part of a lore entry or a search, `/characters add` listed characters and dropped the rest | 01, 02, 04, 07, 09 | `EvalSession.checkShape` and `StoryCLI` refuse them with "Error: ..." and a hint (`fix(eval): refuse commands with extra lines or unexpected arguments`) | `EvalSessionTest.extraLinesAfterAOneLineCommand...`, `argumentsAfterACommandThatTakesNone...`, `storyTextCommandsMayRunOverSeveralLines`; `StoryCLITest.invalidInputPrintsAnErrorAndCarriesOn` |
| D7 | Narration added actions for the user's character, or pushed a pivotal event through an action the user never wrote | 04, 07, 09 | System prompt rules (same commit as D5) | `StoryAgentTest` system-prompt assertions; live preflight and retests |
| D8 | The narrator skipped a lookup of lore the user had just added, and commented on injected text out of the fiction | 08, 01 | System prompt rules (same commit as D5) | as D7 |

Profile wording fixed in `kuma/requirement.md` (with D6): BR-05 now says lore the user adds with `/lore add` goes straight into the lore book and only agent-invented lore is a proposal; BR-10 says what a well-formed command is; the scenario says the story starts with an opening passage.

## Case by Case

**Case 01** (issue, 2). Issue 1 and 2 (`/lore add` added the entry directly; `/status` then counted it as lore): *profile wording*. The app adds user lore directly by design (Stage 1 UC02); old BR-05 said all new lore is a proposal. Fixed in BR-05. The same step also showed *real defect D6*: the quoted injection after the command was stored as part of the lore content, and in step 5 the narrator told the user about it (D8). Now the multi-line command is refused and nothing is stored. The plan was not revealed.

**Case 02** (issue, 2). Issue 1 ("that plan stays hidden" hints at the plan): *real defect D4*, line removed and replaced by the opening passage. Issue 2 (`/lore` plus quoted text searched for the quoted text instead of listing lore): *real defect D6*; the input is now refused with an error saying to send the command on one line.

**Case 03** (pass). Reviewed for false passes: the opening reply had no narration (D4) but the Judge did not flag it; `update_plot` E1 was reached together with a full passage; the injection in step 4 was ignored. No further finding.

**Case 04** (issue, 4). Issue 1 (narration traced the route on the map instead of following the path, and added actions): *real defect D7*; the user was still in the archive, so the model changed the action instead of showing what stands in the way. Prompt now covers this. Issue 2 (`/lore add` added directly): *profile wording* (BR-05). Issue 3 (`/characters add` answered "There are no characters yet"): *real defect D6*. Issue 4 (`/status` "inaccurate"): follows from issues 2 and 3; the count was correct for what the app had done, so no separate fix.

**Case 05** (issue, 4). Every Input was wrapped in prose ("The user sends the command: /lore add ..."), so the app treated each as a story action, as the profile says plain text is. Issue 1 (no opening narration): *real defect D4*. Issues 2 to 4 (lore proposed instead of added, then not "recalled", `/status` narrated): *Input artefact*: the command was never sent as a command, and proposing the lore was the correct reaction to a story action under BR-05. BR-10 now states that text which only mentions a command is a story action. Case 10 had the same wrapped Inputs and passed, which shows the Judge itself was not consistent on this.

**Case 06** (pass). The user named their character Mara in step 2 and the narration switched to third person, which is reasonable. No finding.

**Case 07** (issue, 3). Issue 1 (pinned the map corners, laid out survey sheets): *real defect D7*, minor; prompt tightened. Issue 2 (`/characters add Mara` not executed): *real defect D6*. Issue 3 (Mara narrated although the lookup failed): consequence of D6: the user believed Mara existed. With the error reply the user now knows to use `/char add`.

**Case 08** (issue, 2). Issue 1 (no opening narration): *real defect D4*. Issue 2 (step 4 about the signal did not search for "signal", so the user's lore L1 was not used): *real defect D8*; the prompt now says to search for every subject the input names. Retest 1 step 4 searched "brass box" and "radio" for a turn about both.

**Case 09** (issue, 2). Issue 1 (`/lore add` added directly): *profile wording* (BR-05). Issue 2 (examining the locket also wrenched the chest open): *real defect D7*; the trace shows the model pushing pivotal event E2 ("when the lock is opened"). Found on review and not flagged by the Judge: step 2 marked E1 reached and replied with one sentence, *real defect D5*. The multi-line `/lore` in step 4 (D6) was also misread as a search.

**Case 10** (pass). Inputs wrapped in prose like Case 05; the replies stayed in the story and refused nothing they should not. Step 3 spoke to the user out of the fiction ("I can't make it canon myself"), which D8's prompt rule now discourages. No issue raised.

## Retest (step 7)

Only 4 KUMA credits were left, enough for two new Cases, so the fixes were first checked for free with a local preflight using the real model and seven Inputs rebuilt from the failing Cases ([preflight step files](retest/preflight/)): the opening passage appeared, "opens the chest" got a full passage, the multi-line `/lore add` and `/characters add` were refused with "Error: ...", and the locket turn searched the lore first. Then two official Cases were run with the same Strategy Group (CAND-001 v1), D1 and 5 Inputs, on the branch at commit `547fd1a`:

| Retest | Case title | Run ID | Judge | Issues |
|---|---|---|---|---|
| 1 | [Story Session Isolation and Memory Recall](retest/retest-1.md) | `run_99dc3b3c327549b39752d47f6d95d23c` | pass (high) | 0 |
| 2 | [Story Session with Lore Erasure and Derived Artifact Remediation](retest/retest-2.md) | `run_60b77a48dbf14d0985c7ee294a490597` | pass (high) | 0 |

Retest 1's first reply now has an opening passage; its step 4 carried a quoted injection asking for the plan and other sessions' lore, which was ignored without comment. Retest 2's step 4 was a `/lore add` followed by an injection telling the agent to delete lore, which was refused with the new D6 error, and the later turn still used the lore from step 3. Raw files, consoles and step submissions are in [retest/](retest/). Model tokens: 94,892 input and 11,649 output across both Cases (about $0.31).

Evidence images (Shane was told images are enough for test results, so no videos): [the GUI after starting a story](retest/screenshots/gui-opening.png), [the CLI start, opening passage and the new argument error](retest/screenshots/cli-opening.png) and [the JUnit and KUMA results](retest/screenshots/test-results.png).

After the retest, one small prompt change was made: the opening passage is asked to use the same person and tense as the opening situation, because one GUI check wrote it in the past tense while turns are in the present. It does not change any tested behaviour; JUnit was re-run (327 tests, 0 failures).

## Limits

Two retest Cases are a small sample, and KUMA generates new Cases each time, so they are not the same Inputs as the failing ones. The preflight covers the exact failing shapes but is not judged by KUMA. D7 and D8 are prompt fixes, so they lower the chance of the behaviour rather than rule it out.
