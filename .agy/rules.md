# Antigravity Rules — Airship Mod

- Always run `bedrock-forge-mcp` `java_audit_mod` and `java_gradle_gate` (`./gradlew build`) after code or asset changes.
- Ensure `latest.log` has zero errors when testing with `./gradlew runClient`.
- Keep all ship assembly logic inside `AirshipEntity` + `ShipAssemblyCore` (single rigid-grid entity, no per-block entities).
