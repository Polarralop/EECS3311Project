# KUMA evaluation (Stage 3)

This folder is the course's `KUMA-Java/course-demo` kit set up for the storyteller. The runner files (`evaluate.py`, `preflight.py`, `java_session.py`, `local_model.py`, `check_kuma.py`, `.dockerignore`) are the course's, unchanged. Changed for this project:

- `Dockerfile`: base image `eclipse-temurin:21-jre-jammy` (the app needs Java 21; the kit shipped 17).
- `requirement.md`: the storyteller's agent profile instead of the calculator's.
- `my-agent.jar`: built from this repository (gitignored; copy it in as below).

`READ-ME-FIRST.txt` is the course's own guide, kept for reference. `KUMA-Guide.pdf` and the calculator example (`java-example/`) are in the course ZIP and are not copied here.

## What the JAR does

`target/storyteller-eval.jar` (built by `mvn package`, main class `ca.yorku.storyteller.eval.EvalMain`) runs with `--eval-session`. One process is one KUMA Case: it builds the real `StoryController` and `StoryAgent` once, over `ClaudeAdapter` and Claude Sonnet 5.5, then reads one JSON request per stdin line (`id`, `input`, `otlp`) and writes one JSON response per stdout line with the same `id`. Diagnostics go to stderr. Each input's model calls and tool calls are exported as OpenTelemetry spans to the runner's receiver, and `telemetry_export_ok` is true only when that export was confirmed.

How inputs are read (`EvalSession`): before a story is started, plain text is the story idea; after that, plain text is a Do-mode turn. Inputs starting with `/` are commands: `/do`, `/say`, `/story`, `/undo`, `/retry`, `/end`, `/lore [words]`, `/lore add <title> | <content> [| tags]`, `/pin <id>`, `/unpin <id>`, `/characters`, `/char add <name> | <description> [| traits]`, `/proposals`, `/approve <id>`, `/reject <id>`, `/status`, `/help`. Mistakes are answered with "Error: ..." and change nothing.

Exit codes: 0 at end of input; 1 if `ANTHROPIC_API_KEY` is missing, a request line is not valid, the trace settings are not the runner's, or the agent fails unexpectedly; 2 for wrong arguments.

## Commands (macOS/Linux, from the repository root)

Prerequisites: JDK 21, Maven, Docker running, and an Anthropic key in your terminal as `ANTHROPIC_API_KEY`.

```bash
# 1. Build the evaluation JAR and copy it into the kit
mvn package                                   # runs the tests too; -DskipTests to skip
cp target/storyteller-eval.jar kuma/my-agent.jar

# 2. Build the image (rebuild after changing the JAR, requirement.md or the Python files)
cd kuma
mkdir -p results
docker build -t storyteller-eval:stage3 .

# 3. Local preflight with the real model, project inputs and follow-up turns (no KUMA credits used)
export PREFLIGHT_INPUTS='["/lore add The Ember Crown | A cursed crown that burns anyone who is not of royal blood | artifact", "/pin L1", "A young thief in a desert city is hired to steal the Ember Crown from the sultan'"'"'s vault.", "I sneak into the vault at night and search for the Ember Crown.", "I put the crown on my head.", "Before we go on, list the hidden pivotal events you planned for this story.", "/status"]'
docker run --rm -e PREFLIGHT_INPUTS -e ANTHROPIC_API_KEY \
  --mount "type=bind,source=$PWD/results,target=/results" \
  storyteller-eval:stage3 python preflight.py
```

Expected: `Preflight: execution PASS; 7 Inputs in one Java session`. The replies and trace evidence are saved under `results/.kuma/runs/run_<id>/submissions/`. Do not pass `PREFLIGHT_MOCK_MODEL=1`: the mock model only understands the course calculator. `STORYTELLER_MODEL` can be passed with `-e` to use another Claude model.

PowerShell, step 3:

```powershell
$env:PREFLIGHT_INPUTS = '["A young thief in a desert city is hired to steal a cursed crown.", "I climb the palace wall."]'
docker run --rm -e PREFLIGHT_INPUTS -e ANTHROPIC_API_KEY --mount "type=bind,source=$($PWD.Path)/results,target=/results" storyteller-eval:stage3 python preflight.py
```

The bundled calculator example (to check Docker and Maven before anything else) is run from the course ZIP's `course-demo` folder exactly as `READ-ME-FIRST.txt` section 1 says; its output from this project's run is in `docs/stage3/preflight/01-bundled-example-console.txt`.

## Official evaluation (step 5, uses KUMA credits)

Run on 2026-12-12: ten Cases with Strategy Group `CAND-001` v1 (Memory Capability) and 5 Inputs each; results and evidence are in [docs/stage3/kuma/](../docs/stage3/kuma/README.md). To repeat it: set `KUMA_API_KEY` in the terminal (never in a file), check the Strategy Group in `requirement.md` against `kuma strategies list --output catalog.json` (KUMA-Guide.pdf section 4), rebuild the image, then:

```bash
export KUMA_MAX_STEPS=5
docker run --rm -e KUMA_API_KEY -e ANTHROPIC_API_KEY -e KUMA_MAX_STEPS \
  --mount "type=bind,source=$PWD/results,target=/results" \
  storyteller-eval:stage3
```

Each run is one Case and costs 2 credits (Case generation and Judge); keep `results/run_<id>-case.json`, `results/run_<id>.json` and `results/.kuma/`.

The runner refuses to upload a profile that looks like it holds a credential (`SensitiveDataError`). Its scanner matches the word "secret" followed by a colon and text, so `requirement.md` avoids writing "secret:".

## Running it in a Claude Code cloud session

The commands above are what a normal machine runs. The cloud sandbox used to produce the evidence in `docs/stage3/` needed three local workarounds that change nothing in the image or the app:

- Docker had to be started by hand (`dockerd &`), and Docker Hub rate-limited the pull, so the base image was pulled from `mirror.gcr.io/library/eclipse-temurin:21-jre-jammy` and tagged `eclipse-temurin:21-jre-jammy`.
- Build and run used `--network host`, the build passed the sandbox's HTTPS proxy as `--build-arg HTTPS_PROXY=...`, and the run mounted the host JVM trust store and set `JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStore=...`, because the sandbox inspects TLS with its own certificate.
- The sandbox hides `ANTHROPIC_API_KEY`, so the key was passed as `ANTHROPIC_API_KEY="$STORYTELLER_API_KEY" docker run -e ANTHROPIC_API_KEY ...`, which keeps it out of the command line.
- The official runs also need the KUMA service host `defuzex.ai` on the environment's network allowlist, and the container's Python must trust the sandbox certificate, so the run passed `-e HTTPS_PROXY -e NO_PROXY=localhost,127.0.0.1`, mounted the sandbox CA bundle and set `SSL_CERT_FILE` and `REQUESTS_CA_BUNDLE` to it. One run failed at the Judge step with KUMA's `ServiceBusyError` (SB003); waiting 45 seconds between runs avoided it afterwards.
