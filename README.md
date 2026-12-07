# Airship Mod (`airship`)

A Minecraft Java Edition **1.21.1** (NeoForge) airship mod featuring a standalone ship-assembly core, helm, balloon blocks, steam thrusters, and a ship assembler wrench.

## Prerequisites

- **JDK 21** (e.g., Eclipse Temurin 21):
  ```powershell
  winget install EclipseAdoptium.Temurin.21.JDK
  ```
- **Gradle Wrapper** (if not yet generated, run `gradle wrapper` once with Gradle installed, or use your IDE's Gradle integration).

## Build & Run

```powershell
# Build the mod JAR
./gradlew build

# Launch Minecraft 1.21.1 client with the mod loaded
./gradlew runClient
```

## Starter Content

- `airship:helm` — Ship helm block for piloting and anchoring assembled airships.
- `airship:balloon_block` — Buoyant balloon block providing lift.
- `airship:steam_thruster` — Steam-powered thruster block for forward propulsion.
- `airship:ship_assembler_wrench` — Tool item to scan and assemble connected airship structures.
