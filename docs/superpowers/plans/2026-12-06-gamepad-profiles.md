# Gamepad Profiles Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the frozen binding-table mapping with SDL-style profiles (hardware description, picked live) plus role-level remaps (user preference), compiled to the daemon's existing binding table on every push.

**Architecture:** `domain` gains the role vocabulary, SDL mapping parsing, index walks, resolution and compilation, all pure and unit-tested. `data` gains the GUID-aware database lookup, a profile/remap store with lazy migration, and the read-node/identity reads from `/proc`. `app` swaps the seeder for resolve+compile in the supervisor, and replaces the slot-list editor with a guided wizard, a test view and a remap list. The daemon only gains `monitor on|off`.

**Tech Stack:** Kotlin 2.0.21, Jetpack Compose/Material 3, JUnit 4, native C (NDK) for the daemon.

**Spec:** `docs/superpowers/specs/2026-12-06-gamepad-profiles-design.md`

## Global Constraints

- Dependency direction `app -> data -> domain`; `domain` stays free of Android.
- The daemon config row format `[source_kind, source_code, source_dir, target_kind, target_code, target_dir]` does not change.
- Only `platform:Linux` database entries are used.
- Nothing compiled from a profile is persisted; bindings are recomputed on every push.
- A profile is applied only when its fingerprint equals the capabilities of the node the daemon reads.
- Conventional Commits, subject ≤50 chars, **no AI attribution trailer** (AGENTS.md).
- `input_mirror.c`/`capture.c` changes are committed together with the rebuilt `assets/input_mirror/input_mirror`, and are not done until the e2e suite passes on-device.
- Never push; work stays on local branch `feature/gamepad-profiles`, merged locally into `development` when phases 1–2 are done.

## Review Focus

1. A twin that carries the internal pad's exact bits must resolve to identity even when a user profile or database entry exists (the double-translation bug). Pinned in Task 6.
2. A pad whose USB and Bluetooth entries differ must get the entry for its bus. Pinned in Task 4.
3. An upgrade from the old store must keep a user's hand-made mapping and drop a seeded one. Pinned in Task 7.
4. A profile captured before the firmware republished the pad must not apply afterwards, and the card must say so. Pinned in Tasks 6 and 8.
5. A remap that targets a role the internal pad lacks must be skipped, not crash or bind to nothing. Pinned in Task 5.

---

## Phase 1 — model, lookup, resolution (fixes the bug)

### Task 1: Standard roles on slots

**Files:**
- Create: `android/domain/src/main/java/com/odininputmirror/domain/model/GamepadRole.kt`
- Modify: `android/domain/src/main/java/com/odininputmirror/domain/model/MappingSlot.kt`
- Test: `android/domain/src/test/java/com/odininputmirror/domain/model/MappingSlotTest.kt`

**Interfaces:**
- Produces: `enum class GamepadRole(val sdlName: String)` with `A B X Y BACK START LEFTSTICK RIGHTSTICK LEFTSHOULDER RIGHTSHOULDER DPUP DPDOWN DPLEFT DPRIGHT LEFTX LEFTY RIGHTX RIGHTY LEFTTRIGGER RIGHTTRIGGER`, `companion fun fromSdl(name: String): GamepadRole?`, `val isStick: Boolean` (LEFTX…RIGHTY).
- Produces: `MappingSlot.role: GamepadRole` and `MappingSlot.roleDirection: Int` (for stick slots: +1/-1 = which half of the stick role; 0 otherwise).

- [ ] Step 1: Test `slotsCarryRoles`: on `odinFallbackTraits()`, slot with icon `A` has role `A`; `LEFT_STICK_UP` has role `LEFTY`, direction -1; `RIGHT_STICK_RIGHT` has `RIGHTX`, +1; `LEFT_TRIGGER` has `LEFTTRIGGER`.
- [ ] Step 2: Run `./gradlew :domain:test --tests '*MappingSlotTest*'` → FAIL (no `role`).
- [ ] Step 3: Add the enum and the two fields; fill them in every `MappingSlot(...)` call in `mappingSlots`.
- [ ] Step 4: Run `./gradlew :domain:test` → PASS.
- [ ] Step 5: Commit `feat(domain): name slots by standard gamepad role`.

### Task 2: SDL mapping strings and the index walk in domain

**Files:**
- Create: `android/domain/src/main/java/com/odininputmirror/domain/profile/SdlMapping.kt`
- Create: `android/domain/src/main/java/com/odininputmirror/domain/profile/SdlJoystickIndex.kt` (moved from `data/GameControllerDb.kt`)
- Test: `android/domain/src/test/java/com/odininputmirror/domain/profile/SdlMappingTest.kt`

**Interfaces:**
- Produces: `sealed interface SdlSource { data class Button(val index: Int); data class Hat(val hat: Int, val mask: Int); data class Axis(val index: Int, val half: Int = 0, val inverted: Boolean = false) }`
- Produces: `data class SdlMapping(val entries: Map<GamepadRole, SdlSource>)` with `companion fun parseFields(fields: List<String>): SdlMapping` (unknown roles and `platform`/`crc`/`hint` fields ignored) and `fun format(): String` (fields in `GamepadRole` order, e.g. `a:b0,b:b1,…`).
- Produces: `object SdlJoystickIndex { fun buttonCodes(keys: Set<Int>): List<Int>; fun axisCodes(axes: Set<Int>): List<Int>; fun buttonIndexOf(code: Int, keys: Set<Int>): Int?; fun axisIndexOf(code: Int, axes: Set<Int>): Int? }`
- Produces: `fun SdlMapping.resolve(layout: Layout): Map<GamepadRole, ControlRef>` where `data class Layout(val keys: Set<Int>, val axes: Set<Int>)` (the fingerprint type, also in `profile/`). Rules exactly as today's `GameControllerDb.parseSource`: hat masks 1/4/8/2 → HAT_Y−/HAT_Y+/HAT_X−/HAT_X+; an axis on a stick role is a whole axis (`~` → direction −1); an axis on a button-like role is its positive half unless `+`/`-` given; an index out of range drops the entry.

- [ ] Step 1: Tests: `parsesAndFormatsRoundTrip` (`a:b0,b:b1,dpup:h0.1,leftx:a0,lefty:a1~,righttrigger:+a5` → format equals the input reordered by role); `ignoresPlatformAndUnknownFields`; `resolveWalksCapabilities` (keys `{0x130,0x131,0x133}`: `b2` → button 0x133); `resolveHalfAndInverted` (`lefty:a1~` → `ControlRef.axis(ABS_Y,-1)`; `righttrigger:a5` → `ControlRef.half(code5,1)`); `indexOfIsInverseOfWalk` for every code in a real 8BitDo key set.
- [ ] Step 2: Run → FAIL.
- [ ] Step 3: Implement; move `SdlJoystickIndex` (keep its doc comment) and delete it from `data`, updating imports.
- [ ] Step 4: Run `./gradlew :domain:test :data:testDebugUnitTest` → PASS.
- [ ] Step 5: Commit `feat(domain): parse SDL mappings over a layout`.

### Task 3: Controller identity and SDL GUID

**Files:**
- Create: `android/domain/src/main/java/com/odininputmirror/domain/profile/ControllerIdentity.kt`
- Modify: `android/data/src/main/java/com/odininputmirror/data/AndroidInputDeviceRepository.kt` (`parseProcInputBlock`: also capture `Version=`; `ProcInputEntry.version: Int`)
- Modify: `android/domain/src/main/java/com/odininputmirror/domain/model/ControllerMapping.kt` (`MappingKey.of(bus, vendorId, productId)` → `"%04x:%04x:%04x"`; keep a `legacy` accessor `"%04x:%04x"` for migration)
- Test: `android/domain/src/test/java/com/odininputmirror/domain/profile/ControllerIdentityTest.kt`, `AndroidInputDeviceRepositoryTest.kt`

**Interfaces:**
- Produces: `data class ControllerIdentity(val bus: Int, val vendor: Int, val product: Int, val version: Int, val name: String)` with `val key: MappingKey`, `fun sdlGuid(withCrc: Boolean = true, withVersion: Boolean = true): String` (32 hex chars: bus LE16, CRC16 LE16, vendor LE16, 0000, product LE16, 0000, version LE16, 0000) and `fun crc16(name: String): Int` matching SDL's `SDL_crc16` (CRC-16/ARC, poly 0xA001 reflected, init 0).
- Produces: `InputDeviceRepository.identity(key: MappingKey): ControllerIdentity?` and `InputDeviceRepository.readNodeLayout(path: String): Layout?` (default `null`).

- [ ] Step 1: Tests: `guidMatchesSdl` — identity (bus 3, vendor 0x2dc8, product 0x3106, version 0x0111, name "8BitDo Ultimate 2C") formats `withCrc=false` to `03000000c82d00000631000011010000`; `crc16KnownVector` (`"123456789"` → `0xBB3D`); `parsesVersion` on a /proc block fixture.
- [ ] Step 2: Run → FAIL.
- [ ] Step 3: Implement; update every `MappingKey.of` caller to pass `bus` (`resolveMappingKey`, `sourceTraits`, `twinTraits`).
- [ ] Step 4: Run all unit tests → PASS (update fixtures whose keys change).
- [ ] Step 5: Commit `feat(devices): read controller identity and GUID`.

### Task 4: GUID-aware database lookup, Linux only

**Files:**
- Modify: `android/data/src/main/java/com/odininputmirror/data/GameControllerDb.kt` (lookup only; `toMapping` is deleted)
- Modify: `android/data/src/main/assets/gamecontrollerdb.txt` and the filter (add `scripts/refresh-gamecontrollerdb.ps1` if none exists; it keeps `platform:Linux` only)
- Modify: `third-party/gamecontrollerdb/NOTICE.md` (Linux only now)
- Test: `android/data/src/test/java/com/odininputmirror/data/GameControllerDbTest.kt`

**Interfaces:**
- Produces: `enum class DbMatch { EXACT, NO_CRC, NO_VERSION, VID_PID_SAME_BUS, VID_PID_ANY_BUS }`
- Produces: `data class DbEntry(val name: String, val mapping: SdlMapping, val match: DbMatch)`
- Produces: `GameControllerDb.lookup(id: ControllerIdentity): DbEntry?` — passes in `DbMatch` order, first line wins inside a pass, lines without `platform:Linux` skipped. A line's CRC field is bytes 2–3 of its GUID; a zero CRC in the line matches any.

- [ ] Step 1: Tests: `prefersEntryForOwnBus` (USB and BT lines for one vid:pid, BT identity → BT line, match `VID_PID_SAME_BUS` or better); `exactBeatsEarlierLooseLine`; `skipsAndroidEntries` (an Android-only line with the same vid:pid → null); `bundledFileIsLinuxOnly` (every non-comment line of the asset contains `platform:Linux`).
- [ ] Step 2: Run → FAIL.
- [ ] Step 3: Implement; re-filter the asset.
- [ ] Step 4: Run `:data:testDebugUnitTest` → PASS.
- [ ] Step 5: Commit `fix(db): match entries by GUID like SDL`.

### Task 5: Remaps and compilation

**Files:**
- Create: `android/domain/src/main/java/com/odininputmirror/domain/profile/Remap.kt`
- Create: `android/domain/src/main/java/com/odininputmirror/domain/profile/CompileBindings.kt`
- Test: `android/domain/src/test/java/com/odininputmirror/domain/profile/CompileBindingsTest.kt`

**Interfaces:**
- Produces: `data class RoleTarget(val role: GamepadRole, val direction: Int = 0)` and `data class Remaps(val map: Map<GamepadRole, RoleTarget> = emptyMap())` with `presets`: `swapFaceButtons()` (A↔B, X↔Y), `dpadAsLeftStick()` (DPUP→LEFTY −1, DPDOWN→LEFTY +1, DPLEFT→LEFTX −1, DPRIGHT→LEFTX +1).
- Produces: `fun compileBindings(sources: Map<GamepadRole, ControlRef>, slots: List<MappingSlot>, remaps: Remaps): ControllerMapping`. `sources` is `SdlMapping.resolve(...)` output, or for identity profiles `identitySources(slots)` (each slot's own target as its source, so a remap still works on an identity profile). A stick role with a whole-axis source expands to two half-axis bindings onto the slots with `roleDirection` ±1 (as `GameControllerDb.toMapping` did). Bindings whose source equals target are omitted (pure identity compiles to an empty mapping).
- Produces: `fun identitySources(slots: List<MappingSlot>): Map<GamepadRole, ControlRef>`.

- [ ] Step 1: Tests: `identityCompilesToNothing`; `stickExpandsToHalves` (`LEFTX` → `axis(ABS_X)` gives two bindings onto left-stick left/right); `swapFacePreset` on identity sources gives `0x130→B slot` and `0x131→A slot`; `remapToMissingRoleIsSkipped` (traits without right stick, remap A→RIGHTX +1 → A keeps its own slot); `invertedAxisFlipsHalves`.
- [ ] Step 2: Run → FAIL.  - [ ] Step 3: Implement.  - [ ] Step 4: Run → PASS.
- [ ] Step 5: Commit `feat(domain): compile profiles and remaps`.

### Task 6: Resolution

**Files:**
- Create: `android/domain/src/main/java/com/odininputmirror/domain/profile/ResolveGamepadProfile.kt`
- Test: `android/domain/src/test/java/com/odininputmirror/domain/profile/ResolveGamepadProfileTest.kt`

**Interfaces:**
- Consumes: `Layout`, `SdlMapping`, `DbEntry` (by an interface, so domain does not see `data`).
- Produces: `data class UserProfile(val mapping: SdlMapping, val fingerprint: Layout)`
- Produces: `sealed interface ProfileSource { object Firmware; object User; data class Database(val name: String, val match: String); object StaleUser; object UnrecognisedLayout; object Unknown }`
- Produces: `data class ResolvedProfile(val source: ProfileSource, val mapping: SdlMapping?, val layout: Layout?)` (`mapping == null` ⇒ identity).
- Produces: `fun resolveGamepadProfile(read: Layout, real: Layout?, target: Layout, user: UserProfile?, database: () -> Pair<String, SdlMapping>?/*name, mapping*/): ResolvedProfile` implementing the spec §4 table, in order: `read == target` → Firmware; user with `fingerprint == read` → User; user otherwise → StaleUser; database hit and `read == real` → Database; hit otherwise → UnrecognisedLayout; else Unknown. The database lambda is only called when needed.

- [ ] Step 1: Tests, one per table row, plus `firmwareTwinWinsOverUserAndDb` (Review Focus 1) and `profileCapturedBeforeRepublishIsStale` (user fingerprint = real bits, read = template bits → Firmware; read = some third set → StaleUser) (Review Focus 4), and `databaseNotParsedWhenFirmware` (lambda throws if called).
- [ ] Step 2: Run → FAIL.  - [ ] Step 3: Implement.  - [ ] Step 4: Run → PASS.
- [ ] Step 5: Commit `feat(domain): resolve the profile in force`.

### Task 7: Profile store and migration

**Files:**
- Create: `android/domain/src/main/java/com/odininputmirror/domain/repository/ProfileRepository.kt`
- Create: `android/data/src/main/java/com/odininputmirror/data/AndroidProfileRepository.kt`
- Create: `android/data/src/main/java/com/odininputmirror/data/LegacyMappingMigration.kt`
- Delete (after Task 8 wires around them): `AndroidMappingRepository.kt`, `MappingRepository.kt`, `DefaultMappingSeeder.kt` and their tests; keep `MappingSerialization.kt` (the daemon config still uses it).
- Test: `android/data/src/test/java/com/odininputmirror/data/LegacyMappingMigrationTest.kt`, `AndroidProfileRepositoryTest.kt` (Robolectric only if already used; otherwise test the JSON codec as a pure function)

**Interfaces:**
- Produces: `interface ProfileRepository { fun user(key: MappingKey): UserProfile?; fun saveUser(key: MappingKey, profile: UserProfile?); fun remaps(key: MappingKey): Remaps; fun saveRemaps(key: MappingKey, remaps: Remaps) }`
- Storage: same prefs file, key `profile_v1_<key>`, JSON `{"sdl":"a:b0,…","keys":[…],"axes":[…],"remaps":{"a":"b","dpup":"lefty-"}}`.
- Produces: `fun migrateLegacy(old: ControllerMapping, seeded: Boolean, slots: List<MappingSlot>, read: Layout): Pair<UserProfile?, Remaps>?` — seeded → `null` (drop); a binding whose target is a slot of role R and whose source is a raw control becomes `R: <SdlSource via buttonIndexOf/axisIndexOf over read>`; when every slot's source is already that slot's own target (pure preference) it becomes a remap instead; anything unexpressible returns `null` and the repo records `needsRemap`. Called lazily from the repo when `profile_v1_<newKey>` is absent and the legacy key (`mapping_<vid:pid>`) is present; the legacy entries are removed after.

- [ ] Step 1: Tests: `seededLegacyIsDropped`; `handMadeHardwareFixBecomesProfile` (8BitDo Switch-mode bindings 0x131→A slot, 0x130→B slot over its read layout → profile `a:b1,b:b0`); `crossRoleBindingBecomesRemap` (identity source 0x130 → B slot ⇒ remap A→B); `jsonRoundTrip`.
- [ ] Step 2: Run → FAIL.  - [ ] Step 3: Implement.  - [ ] Step 4: Run → PASS.
- [ ] Step 5: Commit `feat(data): store profiles and migrate mappings`.

### Task 8: Wire it in: supervisor, graph, card

**Files:**
- Modify: `android/data/src/main/java/com/odininputmirror/data/InputMirrorGraph.kt` (replace `defaultMappingSeeder`/`seedDefaultMapping` with `fun resolveProfile(key: MappingKey, sourcePath: String): ResolvedProfile?` and `fun bindingsFor(key: MappingKey, sourcePath: String): ControllerMapping`; database lines read lazily as today)
- Modify: `android/data/src/main/java/com/odininputmirror/data/AndroidInputDeviceRepository.kt` (`identity`, `readNodeLayout(path)` from the /proc entry at that path)
- Modify: `android/app/src/main/java/com/odininputmirror/InputMirrorSupervisorService.kt:479-488` (`mappingFor` calls `graph.bindingsFor`)
- Modify: `android/app/src/main/java/com/odininputmirror/ui/MirrorViewModel.kt` (replace `mappedControlCount`/`hasSeededMapping` with `profileStatus: ProfileSource?` and `hasCustomizations: Boolean` = user profile or non-empty remaps)
- Modify: `MirrorScreenParts.kt` (card line, strings below)
- Test: `android/app/src/test/...` existing ViewModel/state tests updated; new `InputMirrorGraph`-free test of the card text mapping.

Card strings (spec §4): Firmware "Translated by the console"; User "Your profile"; Database "Database: <name>"; StaleUser "Your profile was made for another layout — map again"; UnrecognisedLayout "Unrecognised layout — map it"; Unknown "Unknown controller — map it".

- [ ] Step 1: Update/add tests for the card text per `ProfileSource`, and a supervisor-level unit (if one exists) asserting `bindingsFor` is what reaches the config.
- [ ] Step 2: Run → FAIL.  - [ ] Step 3: Implement; delete the seeder and old repository; keep the old editor reachable only until Task 11 (it may break — hide its entry point).
- [ ] Step 4: Run `./gradlew :domain:test :data:testDebugUnitTest :app:testDebugUnitTest :app:compileDebugKotlin` → PASS.
- [ ] Step 5: Commit `feat(mirror): resolve profiles on every push`.

## Phase 2 — wizard and test view

### Task 9: Daemon `monitor` mode

**Files:**
- Modify: `android/app/src/main/native/capture.c`, `capture.h`, `input_mirror.c` (command parsing near line 601 and the forward path)
- Test: `android/app/src/test/native/daemon_test.c`; `.claude/skills/mirror-e2e/` add a monitor case
- Rebuild: `android/app/src/main/assets/input_mirror/input_mirror`

**Interfaces:**
- Produces: fifo commands `monitor on` / `monitor off`. While on, every event written to the target is appended to the capture log as `out <type> <code> <value>` and forwarding is unaffected; expires 30 s after the last command, like capture. Capture and monitor are exclusive: `capture …` turns monitor off.
- Produces (Kotlin): `CaptureResult.Forwarded(type: Int, code: Int, value: Int)`; `MirrorProcessRepository.beginMonitor(): Boolean`, `endMonitor(): Boolean`; the capture log parser accepts `out` lines.

- [ ] Step 1: Host test `monitor_echoes_forwarded_events` (button + axis through a mapping produce `out` lines with the TARGET codes) and `monitor_expires`.
- [ ] Step 2: `sh android/app/src/test/native/run.sh` → FAIL.  - [ ] Step 3: Implement.  - [ ] Step 4: → PASS.
- [ ] Step 5: Rebuild the binary (`scripts/build-input-mirror.ps1`), `scripts/check-input-mirror-sync.ps1` passes; run the e2e suite on the handheld (needs the user: it requires the device).
- [ ] Step 6: Commit source + binary together: `feat(daemon): echo forwarded events on demand`.

### Task 10: Wizard controller

**Files:**
- Create: `android/app/src/main/java/com/odininputmirror/ui/profile/MappingWizardController.kt`
- Test: `android/app/src/test/java/com/odininputmirror/ui/profile/MappingWizardControllerTest.kt`
- Reuse from `MappingEditorController`: the capture loop (`startCapture`/`openCapture`/verdicts) — extract into `ui/profile/CaptureSession.kt` so wizard and any later caller share it.

**Interfaces:**
- Produces: `data class WizardUiState(val open: Boolean, val controllerName: String, val steps: List<WizardStep>, val index: Int, val captured: Map<GamepadRole, SdlSource>, val notice: String?, val done: Boolean)`, `data class WizardStep(val role: GamepadRole, val prompt: String, val icon: SlotIcon)`.
- Produces: `open(name: String, key: MappingKey, startFrom: SdlMapping?)`, `skip()`, `back()`, `finishLeavingRest()`, `cancel()`. On save: `ProfileRepository.saveUser(key, UserProfile(mapping, readLayout))`, then `settings.bumpConfigGeneration()` (same NonCancellable unit as today's `close`).
- Steps: one per role the target has, order: A B X Y LEFTSHOULDER RIGHTSHOULDER LEFTTRIGGER RIGHTTRIGGER DPUP DPDOWN DPLEFT DPRIGHT LEFTX ("Push the left stick right") LEFTY ("Push the left stick down") RIGHTX RIGHTY BACK START LEFTSTICK RIGHTSTICK. A stick step stores `Axis(index, inverted = sign < 0)`; a button capture on a stick step stores `Button`.
- Captured codes become `SdlSource` via `SdlJoystickIndex.buttonIndexOf/axisIndexOf` over the read layout; hat codes become `Hat(0, mask)`.

- [ ] Step 1: Tests (fake process/repos as in `MappingEditorControllerTest`): `pressAdvances`; `duplicateIsRefusedWithOwner`; `skipLeavesRoleOut`; `backReopensPrevious`; `stickStepStoresWholeAxisWithSign`; `finishSavesWithReadFingerprintAndBumps`; `cancelWritesNothing`; `startFromPrefills`.
- [ ] Step 2: Run → FAIL.  - [ ] Step 3: Implement.  - [ ] Step 4: Run → PASS.
- [ ] Step 5: Commit `feat(ui): guided controller mapping wizard`.

### Task 11: Wizard screen, test view, remove the old editor

**Files:**
- Create: `ui/profile/MappingWizardScreen.kt`, `ui/profile/PadDiagram.kt` (PromptFont glyphs, highlights a `SlotIcon`), `ui/profile/ControllerTestScreen.kt` (+ small controller that polls `Forwarded` results via `beginMonitor` and maps target codes back to slots)
- Modify: `MirrorScreen.kt`/`MirrorScreenParts.kt` (card actions "Map controller", "Test"), `MirrorViewModel.kt`
- Delete: `MappingEditorController.kt`, `MappingEditorScreen.kt`, `MappingEditorParts.kt`, `MappingEditorControllerTest.kt`
- Test: a pure test for "target event → lit slot" mapping.

- [ ] Step 1: Test `forwardedEventLightsSlot` (target `ABS_HAT0Y -1` → DPAD_UP; `BTN_SOUTH 1` → A).
- [ ] Step 2: Run → FAIL.  - [ ] Step 3: Implement screens; every control reachable by D-pad (reuse the focus-anchoring helper the old editor used).
- [ ] Step 4: Unit tests + `:app:assembleDebug` PASS; manual on-device check by the user.
- [ ] Step 5: Commit `feat(ui): wizard and live test screens`.
- [ ] Step 6: Merge `feature/gamepad-profiles` into local `development` (no push).

## Phase 3 — remaps and sharing

### Task 12: Remap screen and presets

**Files:** Create `ui/profile/RemapScreen.kt`, `ui/profile/RemapController.kt`; test `RemapControllerTest.kt`.
**Interfaces:** Consumes `Remaps`, presets from Task 5, `ProfileRepository.saveRemaps`. Rows: one per role the target has, "A does: A"; picking opens a list of roles (and stick halves) the target has. "Reset" clears all remaps.
- [ ] Tests: `pickSetsRemap`; `presetReplacesAll`; `resetClears`; `saveBumpsGeneration`. Run → FAIL → implement → PASS.
- [ ] Commit `feat(ui): remap buttons between roles`.

### Task 13: Import/export

**Files:** Create `domain/profile/SdlLine.kt`; modify wizard/card actions.
**Interfaces:** `fun exportLine(id: ControllerIdentity, mapping: SdlMapping): String` → `<guid>,<name>,<mapping>,platform:Linux,`; `fun importLine(line: String): SdlMapping?` (rejects non-Linux lines). Export copies to clipboard; import reads clipboard and saves with the current read fingerprint.
- [ ] Tests: `exportImportRoundTrip`; `importRejectsAndroidLine`. Run → FAIL → implement → PASS.
- [ ] Commit `feat(profile): share profiles as database lines`.
- [ ] Merge into local `development`.
