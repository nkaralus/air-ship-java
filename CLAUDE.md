# CLAUDE.md — Airship Mod (NeoForge 1.21.1)

## Build & Verification Gates
Every change MUST pass:
1. `bedrock-forge-mcp` -> `java_audit_mod` (mod structure, assets, `neoforge.mods.toml`, and `1.21.1` data layout audit).
2. `bedrock-forge-mcp` -> `java_gradle_gate` (`./gradlew build` with zero warnings/errors and zero `latest.log` errors).

## Architecture Rules
- **Single-Entity Ship (`AirshipEntity`):** Connected hull/balloon/thruster/cannon blocks are captured into a single `AirshipEntity` with a block palette and local `(dx, dy, dz)` voxel grid.
- **Zero Per-Block Entity Lag:** Render the entire captured voxel grid in one `AirshipEntityRenderer` pass.
- **Minecraft 1.21.1 Data Layout:** Recipes live under `data/airship/recipe/*.json` (singular `recipe`), not `recipes/`.
