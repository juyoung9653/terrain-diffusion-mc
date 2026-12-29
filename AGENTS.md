# Terrain Diffusion MC: local work and validation

Preserve unrelated working-tree changes. Use the user's global orchestration and
approval instructions. Commands and detailed constraints live in
[README.md](README.md#repeatable-local-validation); keep procedures there instead
of duplicating them here.

## Broad biome reviews and fixes

- For a [full realism pass](tools/realism/README.md#전체-바이옴을-다시-검사하기),
  cover every biome declared by the active source, plus river sites even if
  the source has no separate river biome. Keep a per-biome record of rule
  checks, observed blocks and gaps. Never count a predicted location as a visit.
- Use three independent built-in Codex agents when available, one each for
  terrain and water, blocks and caves, and vegetation. Give each disjoint
  ownership and controls. The main agent coordinates shared files, checks
  the evidence and integrates. When all findings are in scope, track all of
  them without ranking. Order work only by dependencies or resource conflicts.
- For remedies, check relevant research and useful methods from other fields.
  Explain how each idea fits the observed failure and how to test it here.
  Report the changes, observed effects, and unresolved cases separately for
  terrain, blocks and plants.
- Run independent offline checks together (start with four CPU jobs on this
  machine). Queue server and GPU work one run at a time. Keep old saved
  profiles reproducible. For requested visual comparisons, use the same seed,
  sites and camera.

## Choose validation

- For biome reports, use the [iteration workflow](README.md#biome-fix-iteration):
  name a failing site, a healthy control, a suspected writer and a result that
  would disprove it. Check the smallest affected rule and compare its output
  in the offline viewer when supported. For a reported defect, freeze the
  acceptance criteria, sites (including controls and required detail views),
  reference observations and round limit before the first review. Use scoped
  capture for this case; reserve the full biome survey for broad changes.
  Use the same criteria for rechecks. Keep unrelated pre-existing
  observations advisory; a new regression needs comparable baseline evidence.
  Only a frozen candidate gets release review.
- Inspect affected callers and existing evidence first. For old/new output
  comparisons, start without launching Minecraft. Compare
  both rules on identical inputs or read matching saved results. Stop when
  that comparison answers the question. Structure checks use
  `tools/structure_placement/run_fast_tests.py --only`
  (default four jobs). See [check selection](README.md#offline-checks).
- For behavior that depends on live mod interactions, prefer a dedicated server
  when it can measure the result. Reserve client captures for effects the simulation
  cannot show or an explicit photo request. Combine applicable
  census, locate, support, serialization and material checks in one lifecycle.
  Do not repeat passing checks without changed dependencies, a new failure or an
  explicit benchmark/restart requirement.
- Reproduce mod interactions with the installed mods, settings and cache policy
  before reducing the fixture. For visual regressions, inspect saved coordinates,
  actual plant/support blocks and generation order before changing models.
  See [reproduction constraints](README.md#fixtures-and-reproductions).
- For zero-start village results, inspect the selected owner and rejection/rival
  before widening bounds or eligibility. Isolated support fixtures are not
  production density evidence; see [density measurements](README.md#density-measurements).
- Terrain replay is only for structure iterations with matching inputs and fresh
  fixtures. Inspect new terrain dependencies; terrain/biome/inference changes and
  final integration require the full pipeline. Never report replay as a full pass.
  See [replay limits](README.md#terrain-replay).

## Run safely

- Use dedicated workspace fixtures, never the original player save. Same-instance
  tests use a separately named copied world. Fresh tests exclude region/entities/
  poi and saved structure indices; record fresh/copied river caches. Copy writable
  models/config/caches, never hardlink them between instances or fixtures.
- Use `tools/structure_placement/prepare_fixture.py`; inspect the input manifest.
  Only unrun targets can be reused. Choose a new destination for fresh-world runs;
  do not delete or overwrite generated chunks.
- Use density/Streams suite runners for prepared fixtures. Keep other Gradle/CUDA
  jobs and compiled-source edits out of an active run. Interrupted parents can
  leave children running: inspect task-specific processes before retrying and
  never stop unrelated Java/game processes. The fast-test lock covers only its
  launcher, not direct scripts. See [probe execution](README.md#probe-execution-and-evidence).
- Reuse a matching prepared, unrun fixture or immutable template when source,
  settings and initial caches match. Completed client runs and FPS templates
  share bulk inputs. FPS trials copy them from the shared store on demand.
  Use `--keep-inputs` only for a baseline that still
  needs its runtime files. At the end of each modification, release task-created
  temporary pins after the last dependent check and retire any finished custom
  copies the task created. Keep one-off dependency extraction and compilation
  in a task-owned temporary directory that closes after its outputs are saved.
  Preserve existing pins, generated worlds, evidence and shared restoration
  objects. See [probe storage](README.md#probe-input-storage).
- Reuse the populated Gradle user home (locally `.gradle`); avoid routine `clean`.
  Use `python -B tools/build_neoforge.py` for the local CUDA disk-library build.
  Installation requires reviewed `--validation` evidence and the matching JAR
  sidecar; do not bypass the installer or fabricate earlier receipts.
  See [build and install checks](README.md#builds-and-installation).
- Keep only the immediately previous distinct installed TD JAR as the default
  rollback backup, with its matching receipt/required companion. Rotate only after
  verified installation; identical reinstalls preserve the prior backup. Apply
  this to manual updates too; see [JAR backup retention](README.md#jar-backup-retention).

## Review evidence and avoid repeated work

- Builds and installation do not require a visual review. Do not generate
  a world, take photos or request appearance approval just to install a build.
  Keep the server validation and matching JAR checks above.
- For requested visual reviews of terrain, surface blocks and vegetation, deliver
  the [interactive 3D block simulation](README.md#offline-simulation-review)
  first. Give the player a browser link to the working viewer. Verify rotation,
  zoom and switching the requested before/after pair at the same coordinates
  and camera. Flat maps, cross sections and numbers are supplementary.
  If the comparison is unsupported, adapt the simulation or obtain the missing
  matching inputs. Explain any remaining gaps to the player.
  Keep saved observations, predictions and live checks separate. A simulation
  does not replace integration evidence. Only the supported independent forest
  iteration can use a player-approved simulation as release visual evidence.
- If an in-game appearance check is needed, show native photos one at a time
  in the [keyboard gallery](README.md#player-photo-review), aerial then oblique
  with matched cameras and light. Add detail only when needed. Skip independent
  AI review. Record visual approval only when the player explicitly gives it.
  Keep technical checks proportional to the change.

- Require process success and a fresh successful diagnostic receipt. A printed
  PASS or `BUILD SUCCESSFUL` is insufficient after a probe or ZIPFS failure;
  inspect selected logs, especially `AccessDeniedException`.
- Review diagnostic callers and final artifacts, including delegated work.
  Measurements must occur after the claimed lifecycle phase and reach the final
  receipt. Plans, initial snapshots and post-tick blocks are different evidence;
  CSV shape checks do not establish measurement semantics or visual acceptance.
- Match source, mods, seed, settings, region, order and initial caches for timing
  comparisons; verify identical starts and repeat promising results. Default
  density prefetch stays 8; it is pending requests, not CPU thread count.
  Distinguish available CPUs, runnable threads and measured utilization.
- Profile repeated work before adding caches or concurrency. Retain basic-village
  byte-equivalence checks; cached test success is not fresh validation.
- Read compact summaries and targeted log matches. Wait 60-180 seconds on running
  work; keep user updates timely. Queue independent probes, and make dependent
  experiments conditional on prior results. Match historical receipts to the
  actual launch, sources and fixture before treating them as a baseline.
- For session audits, filter metadata to this repository before inspecting relevant
  tool records. Do not dump transcripts, images, environment files or unrelated
  project history.
