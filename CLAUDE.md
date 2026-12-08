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

## Flight & weapons (tuned by `ship/ShipTuning.java`, asserted by `AirshipGameTests`)
- **Heading:** the bow is hull-local `-Z`, the stern thrusters `+Z`. Forward is `(sin yaw, -cos yaw)`: yaw 0 flies north (`-Z`), yaw 90 flies east (`+X`).
- **Top speeds:** Fighter 22 m/s, Corvette 18 m/s, Frigate 14 m/s (class = bow-to-stern hull length 7 / 11 / 17). `v = v * 0.94 + thrust`, 70 degrees/s steering. Change speeds only in `ShipTuning`, then update the GameTest numbers.
- **Cannons:** a seated pilot fires with right-click on the ship (not on the Helm: that opens the Helm menu), the `Y` key (`key.airship.fire_cannons`) or left-click. The client only sends `FireCannonsPayload`; the server checks the seat and a 30-tick cooldown. Cannonballs never damage their own ship or its riders.
- **Broadside:** each `CannonBlock` has a horizontal `FACING` (the muzzle side; the kits mount port = WEST, starboard = EAST). A ball leaves along that facing turned by the ship's yaw, lifted by the pilot's pitch (-10 to +30 degrees); the pilot's heading is ignored. Block states (not just blocks) are stored in the ship grid and rotated when docking.
- **Recipes:** all 8 items have shaped recipes in `data/airship/recipe/` (kits chain: fighter -> corvette -> frigate); `everyAirshipItemHasASurvivalRecipe` checks they load.

## Cora (companion)
- `cora/CoraRegistry.java` registers `cora_bot` (drone), `cora_hologram` (docked form), `forge_holo_emitter` and `cora_drone` (the summon item). `CoraCompanions` owns the rules (one Cora per player; summon / dock / follow); `/cora spawn|dock|follow` and the Cora Drone Core call it. `CoraGameTests` drive the real commands.
- Cora's textures are generated: run `python tools/gen_cora_textures.py` (deterministic) and never hand-edit `textures/entity/cora/*`, `block/forge_holo_emitter_*` or `item/cora_drone.png`. Its UV boxes must match `client/CoraBotModel.java`.
- `cora/CoraServiceLauncher.java` starts Cora's brain (`:8082`, llama-server + the brain GGUF from `~/.forge_models.json`) and CPU voice server (`:8085`, `python -m java_forge_mcp.vision.cora_voice_server`) on mod setup if they are not already answering `/health`, logs them to `run/logs/cora_brain.log` / `cora_voice.log`, and stops only what it started when the JVM exits. `-Dcora.services.autostart=false` turns it off (the GameTest run sets it). Overrides: `FORGE_MODELS_JSON`, `CORA_LLAMA_SERVER`, `CORA_BRAIN_GGUF`, `CORA_PYTHON`.
- `./gradlew runClient` / `runServer` first run `freeHeavyGpuWorkers`: it stops llama-server on every `heavy` worker port in the manifest (`:8080` coder, `:8081` eyes) and leaves `:8082` / `:8085` alone.
- **Helm controls (real-client rules):** W/S thrust and A/D steer are read from the key mappings and sent as orders EVERY client tick (`ClientInput`); never rely on `zza` / `xxa` for a player, because vanilla's `LocalPlayer` only fills them while the player is the camera entity and the chase camera makes the ship the camera entity (a mock player in a GameTest does not show this, so helm tests drive `ShipCommandPayload.execute` with `zza = xxa = 0`). Left Shift leaves the Helm (vanilla sneak-to-dismount; `AirshipEntity#getDismountLocationForPassenger` lands the pilot one block behind the Helm), Ctrl descends, R / right-click on the Helm / G open `AirshipHelmScreen`, X exits the Helm, `/airship dismount` is the escape hatch. `canRiderInteract()` must stay true or a seated pilot can never click the ship.
