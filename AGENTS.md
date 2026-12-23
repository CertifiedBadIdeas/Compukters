# Repository Guidelines

## Workspace & Working Checkout

Treat this repository root as the Compukters workspace. For repository changes, use a separate Git worktree and task
branch by default; reuse an existing worktree only while the same task is still active. Create each new task worktree
from the current `dev` (or `main` inside a submodule). Keep the user's original checkout and unrelated
changes intact. Read-only investigation may stay in the current checkout. Work in the user's current checkout only
when they explicitly request it. Initialize required submodules at the task checkout's pinned revisions, and do not
push without authorization. For this workspace, verified task changes have standing authorization to merge into
`dev` (submodule changes into `main`) and then remove that task's worktree. Preserve unrelated worktrees and never
force-remove a dirty checkout. Before removal, retain verification evidence outside the task worktree.

Use `./worktree-task <task-branch>` by default to create a parent task checkout: it starts from local `dev`, initializes the
pinned VM and prepares an independent Gradle cache. Add `--submodule addons/create` (repeatable), or
`--all-submodules`, for addon work. Use `--repo host/compukter-vm` or `--repo addons/<name>` to create a task checkout
inside an initialized submodule repository from local `main`. The default location is the main workspace's
`.worktrees/`; invocation from a linked checkout does not nest new worktrees there. Existing branches or destinations
are preserved. Use `--resume` only to finish interrupted setup in its clean registered checkout. Local Git objects
are reused when the pinned revision is available; missing objects may require remote access, so agent setup commands
must run outside the sandbox when that is possible. See `docs/contributors/development.md`.

Do not spawn sub-agents or delegate work to other agents unless the user explicitly requests sub-agent or
parallel-agent involvement for a specific task.

When work touches `host/compukter-vm`, check for `host/compukter-vm/AGENTS.md` and read it completely if it exists.

Use `./worktree-task doctor` (or `doctor --path <checkout>`) to diagnose the checkout, selected JDK, pinned
submodules and Gradle cache prerequisites. Cold caches are reported without claiming offline readiness.
After committing, merging and verifying the integrated change, run `./worktree-task finish <task-branch>`
(with `--repo <submodule-path>` for a submodule task). It requires a helper task record, a clean integrated
checkout and verification evidence in `build/agent-logs` or supplied through repeatable `--evidence <path>`.
It archives evidence and ignored non-build files under the main workspace's `build/agent-logs/worktree-completion/`,
then removes only that task checkout and keeps its branch. It refuses active managed Gradle builds, dirty
submodules, unpublished submodule branch/tag commits and modules with additional worktrees. Git's required
`--force` for clean submodule-containing worktrees is used only after these checks; dirty checkouts are never
force-removed. For older helper checkouts, register them explicitly with setup `--resume` while clean first.

## Visual asset review before integration

Read `.agents/skills/compukters-visual-assets/SKILL.md` for texture and block-model work. Use
`./visual-preview` for supported standalone addon previews and retain its capture/approval records.
For texture, block model and other subjective visual changes, keep the candidate in its task worktree
until the user has reviewed the final appearance and explicitly approved integration. Automated checks do
not replace this review. Before requesting approval, build the candidate, launch the owning development
client when available, and provide the exact worktree, launch command and a bounded comparison scenario.
Use an isolated preview world; do not modify the user's normal worlds. Record the reviewed commit and
observations or screenshots. Resource-only iterations may copy edited assets into the owning resource output and use F3+T;
model variants must be compared in both states and relevant orientations. Managed clients occupy the
workspace Gradle slot, so stop the client before running another Gradle build. Stop the
preview client before rebuilding code or removing the worktree. Merge and remove the task checkout only
after approval and proportional integrated verification. Explicit user instructions can waive this gate.

## Project Structure & Module Organization

Compukters is a Gradle multi-module Kotlin project with native Rust VM components. Minecraft-independent Kotlin modules
live under `modules/common`: `core` contains shared device/runtime logic, `native-runtime/api` contains the Java 21
runtime API and models, `native-runtime/ffm` contains the JDK 25 FFM transport, and `native-runtime/jni` is the Java 21
JNI transport leaf. Minecraft-facing code lives under `modules/minecraft`: `shared` contains the canonical Minecraft
and NeoForge sources compiled by both version families, while `v1_21_1` and `v26_1` contain only their version-specific
compatibility and packaging leaves. Set
`compuktersActiveMinecraftVersion` in `gradle.properties` and reload Gradle to select which target owns the canonical
shared roots in IntelliJ; inactive targets compile generated mirrors. Host-side Rust
VM code lives in `host/compukter-vm`. Player, developer and contributor guides live in
[Compukters-Website](https://github.com/CertifiedBadIdeas/Compukters-Website/tree/main/docs).
Resolve guide paths beginning with `docs/players/`, `docs/developers/` or `docs/contributors/` in these instructions
and skills against that repository. The continuous changelog and Dokka tooling remain in this repository under
`docs/`. Mod metadata is in `config/`, and visual/model assets are in
`models/` and top-level logo files.

## Build, Test, and Development Commands

- AI agents running Gradle from the sandbox should use `./gradlew-sandbox` instead of `./gradlew`. It keeps
  `GRADLE_USER_HOME` in each checkout's `.gradle-sandbox`, disables the Gradle daemon, and avoids sharing host Gradle
  lock files. On first use, it initializes an absent home from the workspace template with required reflinks,
  sharing disk data while keeping writable files and locks independent. Python 3, GNU `cp` and `flock` are required.
- When the template is absent, the wrapper automatically tries idle caches from existing workspace worktrees and
  `~/.gradle`. If none are available, the first build populates its empty home normally and publishes a template after
  success. Homes cloned from the current generation refresh it after successful builds; older homes cannot overwrite
  a newer generation. Cache-template maintenance does not change a Gradle build's exit status.
- Seed or refresh the workspace template with `./gradlew-sandbox-cache seed <idle-gradle-home>`. The default template
  is under the main checkout's `.toolchain/gradle-cache/template`; `COMPUKTERS_GRADLE_CACHE_TEMPLATE` overrides its
  location. Source and destination must support reflinks on the same filesystem; there is no full-copy fallback.
  Existing homes stay intact. Do not seed a home used by an unmanaged Gradle process; managed wrappers reject
  publication while their builds are running. Do not copy caches manually, use hard links, or symlink writable homes.
  See `docs/contributors/verification.md` for initialization and actual disk-usage measurement.
- For non-interactive Gradle tasks, including formatting, compilation, tests, checks, packaging, and verification,
  AI agents should prefer
  `./gradlew-sandbox-dev-parallel-summary <tasks>`. It runs the same parallel wrapper, captures the complete combined
  output under `build/agent-logs/`, prints only the successful build summary, and emits a bounded diagnostic tail on
  failure without changing the Gradle exit code.
- Use `./gradlew-sandbox-dev-parallel <tasks>` only for interactive development runs such as `runClient` or
  `runGameTestServer`, or when the user explicitly requests live per-task output. It delegates to
  `./gradlew-sandbox-dev --parallel <tasks>`. Managed main and `addons/dev` builds share one workspace
  slot and default to eight Gradle workers and eight Rust jobs. Override defaults with
  `COMPUKTERS_GRADLE_WORKERS` / `COMPUKTERS_RUST_JOBS`, or explicit command-line limits.
- `./gradlew-sandbox-dev-parallel verifyLocalFast` is the default fast feedback entrypoint. It runs build-script and
  policy checks plus a curated JVM test slice; it does not claim complete module coverage.
- `./gradlew-sandbox-dev-parallel-summary verifyLocalFull` verifies the complete current checkout while keeping its
  complete output in a log: every Gradle subproject
  `check`, all registered Kotlin-to-VM conformance scenarios, host Rust, FFM, and JNI checks, runtime integrations, the real
  NeoForge GameTest server, and both production artifacts packaged for the locally configured native platform.
- `./gradlew build` builds all Gradle modules and runs standard checks.
- `./gradlew test` runs JVM unit tests across Kotlin modules.
- `./gradlew :core:test`, `./gradlew :native-runtime-api:test`, `./gradlew :native-runtime-ffm:verifyNativeRuntime`, or
  `./gradlew :native-runtime-jni:verifyNativeRuntime` runs focused module tests.
- `./gradlew-sandbox-dev-parallel :v26_1-neoforge:runClient` launches the NeoForge dev client.
- `./gradlew-sandbox-dev-parallel :v26_1-neoforge:runGameTestServer` runs the real NeoForge GameTest server.
- `./gradlew-sandbox-dev-parallel :v26_1-neoforge:buildProductionUniversalJar` builds the official-name production mod jar without a remap stage.
- `./gradlew-sandbox-dev-parallel-summary buildReleaseUniversalJar` is the separate tagged release gate. From the
  repository root, Gradle selects both version-specific tasks. It requires a
  clean exact-tag checkout and the pinned Linux and Windows dual-transport Runtime bundles, then verifies both the
  26.1.2 FFM and 1.21.1 JNI artifacts; local full verification does not claim this release state.
- `cargo test --manifest-path host/compukter-vm/Cargo.toml --locked --offline` runs the managed Compukter VM tests.

## Coding Style & Naming Conventions

Kotlin targets JVM 25 and uses the `org.jmailen.kotlinter` plugin. Run Gradle with JDK 25 selected through `JAVA_HOME`
or a Gradle-discoverable installation. Keep Kotlin package paths under
`ru.lazyhat.compukters`, use four-space indentation, `PascalCase` for types, `camelCase` for members, and `*Test.kt`
for tests. Existing original source files carry an Apache-2.0 header; preserve it when editing or adding comparable
Kotlin, Gradle, and Rust files. Do not apply the project header to vendored or generated third-party material.
Rust crates use edition 2021 conventions: `snake_case` modules/functions, `PascalCase` types, and integration tests in
`tests/*.rs`.

## Testing Guidelines

Kotlin tests use `kotlin.test` on JUnit Platform; build-script tests use JUnit Jupiter. Place tests beside the owning
module in `src/test/kotlin`. NeoForge game tests live under `src/gameTest/kotlin` and are compiled by `check`; run
`:v26_1-neoforge:runGameTestServer` when validating in-game behavior.

## Commit & Pull Request Guidelines

Recent history uses concise Conventional Commit-style messages such as `chore(vm): ...`, `ci(roadmap): ...`, and
`docs(roadmap): ...`. Keep commits scoped and imperative. Pull requests should explain the behavior change, list
verification commands, link related issues or roadmap items, and include screenshots or short recordings for visible
Minecraft/UI changes.

Keep user-visible changes in the continuous `docs/CHANGELOG.md`, under the heading for the version currently declared
in `gradle.properties`. Use release versions as section headings rather than creating one changelog file per release.
Internal refactors, tests, build chores, and documentation-only edits need no entry unless they materially affect users,
contributors, packaging, or the release process. When releasing a version, replace its `In development` marker with the
release date and add the next development-version heading at the top.

Treat an `In development` section as the cumulative user-visible state of the upcoming release, not as a chronological
log of intermediate implementation work. Consolidate additions, later corrections, and architectural moves into the
final capability users will receive. Use wording such as `Fixed` or `Restored` only for regressions relative to an
already published release or previously available user-facing behavior, not for defects introduced and resolved during
the same unreleased development cycle.

After each verified implementation stage, create a focused commit unless the user explicitly asks not to commit.
Commit frequently enough that a clean, build, or tooling failure cannot destroy a large body of uncommitted work.
Stage only files that belong to the current task, and never include unrelated user changes in an agent commit.

### Semantic history per issue

For work started after this policy was adopted, keep a clean semantic history for each issue rather than blindly
squashing the whole issue into one commit. Record the starting commit before the first task commit. Checkpoint commits
remain encouraged during implementation, but before declaring the issue complete, clean only the unpublished commits
created for that issue:

- fold small corrections, formatting-only follow-ups, and missing test adjustments into the commit they belong to,
  preferably with `fixup` and autosquash;
- squash superseded or abandoned intermediate implementations;
- reword the remaining commit messages to be concise, imperative Conventional Commit messages;
- retain one or more genuinely atomic, independently reviewable semantic commits when the issue contains distinct
  stages or concerns.

Do not rewrite existing `dev` history, commits that predate the current issue, commits belonging to another task, or
history that has already been pushed or shared unless the user explicitly authorizes that rewrite. If unrelated or
shared commits make the issue range unsafe to rewrite, preserve the history and report the constraint instead.

## Agent-Specific Instructions

### Verification scope

During development, verify each iteration with the narrowest useful behavioral tests, affected conformance scenarios,
and relevant lint or build checks. Completing a feature or a multi-stage plan does not automatically require
`verifyLocalFull`, including changes spanning multiple modules or the VM submodule. Broaden checks only to address a
concrete remaining risk or an explicit user request. Run `verifyLocalFull` on the exact release candidate before
release preparation is declared complete, then apply the separate tagged release gate when applicable.
This repository policy overrides shared workflow skills that otherwise require full verification at the end of
an implementation plan. Report the scope actually verified; focused checks do not establish full-checkout or release
readiness. See `docs/contributors/verification.md` for boundary-specific evidence.

Respect user changes in the worktree. Prefer focused edits, run the narrowest useful verification, and update docs or
active machine ABI references when behavior changes.
Before changing behavior or packaging, select every applicable repository-local workflow: `compukters-language-feature`
for Guest Kotlin semantics, `compukters-abi-change` for versioned boundaries, `compukters-runtime-change` for VM and
runtime ownership, `compukters-neoforge-integration` for Minecraft/loader behavior,
`compukters-ui-development` for player-facing UI, and `compukters-release` for
distributable artifacts or release-readiness claims. Use `compukters-cross-layer-triage` only while ownership of a
failure is unclear. Shared skills govern the development process; local skills govern Compukters invariants. Combine
applicable local skills for cross-boundary work, but do not load unrelated workflows merely to enumerate them.
For UI changes, read `.agents/skills/compukters-ui-development/SKILL.md` before editing and use the owning shared
components, theme roles, font metrics and drawing layers rather than recreating them in individual screens.
Use the `using-github-roadmap` skill before architecturally significant work: new subsystems, cross-module capabilities,
material component-boundary or public API/ABI changes, or work requiring a design specification or coordinated stages.
Localized fixes, docs, tests, mechanical refactors, routine chores, and read-only investigation do not require an issue.
Keep temporary design specs and implementation plans under `.agents/tmp/specs/` and `.agents/tmp/plans/` respectively;
do not place them under `docs/` or commit them unless the user explicitly requests publication.
For GitHub operations in this repository, do not use the GitHub MCP server or GitHub app connector tools. Use the
`gh` CLI instead, including `gh api` for REST or GraphQL operations that are not covered by first-class `gh` commands.
All `gh` commands and Git commands which access a remote repository must run outside the sandbox. If an SSH remote
cannot use an SSH agent, use the authenticated GitHub CLI HTTPS credential helper for that command instead of retrying
SSH; do not change the stored remote merely to work around the sandbox.

Keep performance reports, benchmark run instructions, raw measurements, compressed profiling logs and recovery bundles outside Git and outside source checkouts. Do not add these materials to documentation.
