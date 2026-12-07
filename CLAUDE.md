# CLAUDE.md — Airship Mod (NeoForge 1.21.1)

## Build & Verification Gates
Every change MUST pass:
1. `bedrock-forge-mcp` -> `java_audit_mod` (mod structure, assets, `neoforge.mods.toml`, and `1.21.1` data layout audit).
2. `bedrock-forge-mcp` -> `java_gradle_gate` (`./gradlew build` with zero warnings/errors and zero `latest.log` errors).
3. `java_gradle_gate(task="runGameTestServer")`: the headless GameTest suite (`gametest/AirshipGameTests.java`, namespace `airship`) must pass 100% (kits, helm assembly, thrust, deck carry, cannons, docking). A failed test is filed as a `PROB-###`.

## Live telemetry
`telemetry/ForgeTelemetryBridge.java` (dev environments only) streams tick time, ship physics and exceptions to Cora at `http://127.0.0.1:8771/api/cora/context`; `/cora status|note` in game. It never blocks the tick and is off in production.

## Architecture Rules
- **Single-Entity Ship (`AirshipEntity`):** Connected hull/balloon/thruster/cannon blocks are captured into a single `AirshipEntity` with a block palette and local `(dx, dy, dz)` voxel grid.
- **Zero Per-Block Entity Lag:** Render the entire captured voxel grid in one `AirshipEntityRenderer` pass.
- **Minecraft 1.21.1 Data Layout:** Recipes live under `data/airship/recipe/*.json` (singular `recipe`), not `recipes/`.
