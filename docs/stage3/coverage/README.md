# Code coverage (Stage 3 step 4)

Measured on 2026-12-12 at commit `4f463bc` (main after PR #14) with JaCoCo 0.8.13, run from the command line so the build files stay unchanged:

```
mvn org.jacoco:jacoco-maven-plugin:0.8.13:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.13:report
```

327 tests, 0 failures. The HTML report is written to `target/site/jacoco/index.html` (not committed); [jacoco.csv](jacoco.csv) is its per-class data and [jacoco-summary.png](jacoco-summary.png) its summary page.

| Package | Instructions | Branches | Lines (missed / total) |
|---|---|---|---|
| ui | 83% | 75% | 244 / 1,339 |
| eval | 89% | 85% | 37 / 339 |
| model | 95% | 79% | 10 / 440 |
| llm | 92% | 71% | 13 / 174 |
| persistence | 91% | 78% | 6 / 54 |
| agent | 98% | 91% | 4 / 296 |
| controller | 98% | 90% | 3 / 251 |
| agent.tools | 97% | 87% | 2 / 164 |
| **Total** | **89%** | **81%** | **319 / 3,057 (89.6% of lines covered)** |

What is not covered, by design: the parts that need a live network or a real screen: the live call in `ClaudeAdapter.generate` and part of `ClaudeAdapter.create` (tests check the request and response mapping only), `EvalMain.main` and `EvalMain.createSession`, which build the real Claude client and exit the process, and parts of `StoryGUI` and `StoryCLI` such as their `main` methods. These are exercised by the live preflight, the KUMA runs and the screenshots instead.
