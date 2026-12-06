# Gamepad Profiles Design

Date: 2026-12-06
Replaces the mapping model of `2026-08-02-custom-button-mapping-design.md`. The daemon side of that
design (capture mode, the binding table, the crossings) stays.

## Why

The first mapping feature grew out of "let the user fix a pad that is wrong", and the bundled
GameControllerDB was bolted on later as a way to pre-fill that fix. The result works, but it is not
how this problem is normally solved, and the seams show:

- **Two different things share one list.** "Which physical control is the A button on this pad"
  (a fact about the hardware) and "I want A and B swapped" (a preference) are both stored as raw
  `source code -> target code` bindings. Nothing can tell them apart afterwards.
- **The database default is frozen into that list.** It is computed once, against the real pad's
  capabilities, and saved. Editing one row turns the whole thing into "user work", so the guard that
  removes a default translated twice by the firmware twin stops applying. That is the open
  double-translation bug.
- **The database lookup is coarser than SDL's.** It matches vendor:product only and takes the first
  hit: it ignores bus (USB and Bluetooth layouts of one pad differ; 77 vendor:product pairs in the
  bundled file have more than one entry) and version, and it can return a `platform:Android` entry,
  whose indices follow Android's numbering, not the Linux walk the translation assumes.
- **The editor speaks raw codes.** Sources show as "Button 304", every one of the 24 rows is its own
  capture, and "Clear all" silently re-seeds the default.

The usual design — SDL's GameController layer, Steam Input, RetroArch autoconfig — separates the
two concerns: a **profile** describes the hardware in terms of a standard gamepad, picked
automatically (user profile, else database, else nothing); **remaps** are user preferences expressed
between standard roles, layered on top. This design moves the app to that model.

## Goals

- A pad the database knows works on first connection, with no interaction, and keeps working when
  the firmware republishes it.
- A pad nobody knows can be described once through a guided "press A, now B…" flow, in about a
  minute, entirely with the handheld's own pad.
- Preferences (swap A/B, a button as a stick direction) are separate from the hardware description
  and survive re-mapping or a database update.
- The user can always see which profile is in force and where it came from.
- A profile can be exported and imported as a GameControllerDB line.

## Non-goals

- Downloading database updates at runtime (no network permission; refresh the bundled file by
  script as today).
- Per-game bindings, stick curves and deadzones, per-player bindings (unchanged from the previous
  design, same reasons).
- Paddles, `misc1`, touchpad, gyro: the internal pad has no slot for them.

## Anti-goals

- A profile applied to a node it was not written for. Every wrong mapping this feature has shipped
  was a correct table read against the wrong layout.
- Anything derived from a profile being persisted. Derived data goes stale; it is recomputed on
  every push instead.
- The common case (a known pad) needing a visit to any screen.

## Constraints

- The daemon's config format (`mapping.bindings` rows) and capture protocol do not change, except
  the one addition in §6. The new model is compiled down to that table in Kotlin.
- No root. Everything stays reachable with the D-pad of the internal pad.
- `domain` stays pure Kotlin; resolution and compilation live there and are unit-tested.
- A daemon change is not done until the e2e suite passes on-device (AGENTS.md).

## Approaches considered

- **A. Profiles + remaps, SDL-style (chosen 2026-12-06).** Standard roles as the vocabulary,
  profile picked by priority, compiled to bindings at push time. Fixes the double translation at the
  root and matches how every comparable tool works. Largest change, mostly in Kotlin.
- **B. Keep the binding table, split default and user edits into two layers, fix the lookup.**
  Less work and fixes the bug, but the editor keeps thinking in raw codes and the 24-row capture
  list stays.
- **C. Generate Android `.kl` key layout files.** Rejected: installing them needs root.

## Design

### 1. Vocabulary: standard roles

`GamepadRole`, named exactly as SDL names them: `a b x y back guide start leftstick rightstick
leftshoulder rightshoulder dpup dpdown dpleft dpright leftx lefty rightx righty lefttrigger
righttrigger`. `MappingSlot` gains a `role` (replacing the role-like use of `SlotIcon`), so
`mappingSlots(target)` becomes "where each role lives on THIS internal pad".

### 2. Profile: what this pad is

A profile is a set of `role -> source` entries in SDL mapping syntax (`a:b0`, `dpup:h0.1`,
`leftx:a0`, `-lefty:a1`, `righttrigger:a5~`), plus the **layout fingerprint** it was written
against: the key and axis capability sets of the node whose events it describes. SDL indices only
mean something counted over a specific capability set (`SdlJoystickIndex`), so a profile without its
fingerprint is not interpretable.

Profiles come from three places, in this priority order:

1. **User profile** — made with the wizard (§5) or imported. Its fingerprint is the node the daemon
   read when it was captured.
2. **Database** — looked up as SDL does (§3). Its fingerprint is the real pad's capabilities, because
   that is what database authors indexed against.
3. **Firmware** — when the node the daemon reads already declares exactly the internal pad's
   capabilities, the firmware has translated it: the profile is the identity, with no lookup at all.

### 3. Database lookup

- Only `platform:Linux` entries are bundled; the filter script drops `platform:Android`.
- The pad's SDL GUID is built from its real `/proc` entry: bus, vendor, product, version, and the
  CRC16 of its name, laid out as SDL does.
- Passes, first hit wins within a pass: exact GUID → GUID with CRC zeroed → also version zeroed →
  vendor:product on the same bus → vendor:product on any bus. The first two follow SDL; the last
  two keep today's coverage for pads whose version or bus changes between firmware revisions.
- The database result records which pass matched, for the UI and for bug reports.

### 4. Resolution and compilation (every push)

A pure use case, `ResolveGamepadProfile`, takes the read node's capabilities `R`, the real pad's
`P`, the internal pad's `T`, the user profile (if any) and the database:

| Condition | Profile in force | Shown as |
|---|---|---|
| `R == T` | identity | "Translated by the console" |
| user profile, fingerprint `== R` | user profile | "Your profile" |
| user profile, fingerprint `!= R` | none (identity) | "Your profile was made for another layout — map again" |
| database hit, `R == P` | database entry | "Database: <entry name>" |
| database hit, `R != P` and `R != T` | none (identity) | "Unrecognised layout — map it" |
| nothing | none (identity) | "Unknown controller — map it" |

Then `CompileBindings(profile, slots, remaps)` produces the daemon's binding list: for each role,
the profile's source → the slot of the role the remap layer sends it to (default: itself). Stick
roles expand to two half-axis bindings, as the seeder does today. This replaces
`DefaultMappingSeeder` and the `seeded` flag entirely: nothing derived is stored.

This is what closes the double-translation bug: a profile is only ever applied to the layout it was
written for, and a republished twin carrying the internal pad's bits short-circuits to identity
before any profile is considered.

### 5. The wizard: making a user profile

A full-screen guided flow, one role at a time, in the internal pad's order (face, shoulders,
triggers, d-pad, sticks, view/menu, stick clicks), only for roles the target has:

- A pad diagram highlights the control; the prompt says "Press A" / "Push the left stick right".
- The daemon's existing `capture button` mode supplies each press; the step auto-advances.
- Skip, Back, and "Done — leave the rest as is" are on the internal pad's buttons.
- A source already used by another role is refused with the role that has it (existing rule).
- A stick axis is captured by one push; its sign gives the orientation.
- Captures arrive as evdev codes; they are stored as SDL indices by running `SdlJoystickIndex` in
  reverse over the read node's capabilities, so user and database profiles share one format.
- Finishing saves the profile with the current read node's fingerprint and opens the test view.

Starting points: "Map from scratch", or "Fix this profile" (pre-filled from the database or the
current user profile, so one wrong button is one step, reached from a list of roles).

### 6. Test view

A pad diagram that lights up what the internal pad **receives**, so the user can check the result
without leaving the app. Needs one daemon addition: `monitor on|off` on the control fifo, which
appends each forwarded (post-mapping) event to the capture log while forwarding normally, with the
same 30 s expiry as capture.

### 7. Remaps: what the user prefers

Per controller, `role -> role` (or `role -> half of a stick role`). Chosen from a list, not
captured: the user picks "A does: B" from the roles the target has. Presets: "Swap A/B and X/Y",
"D-pad drives left stick". Remaps never mention source codes, so they survive a new profile,
a database update and the firmware twin. The target-side Nintendo swap keeps running after them,
unchanged.

### 8. Identity and storage

- Key: vendor + product of the real pad, as before. USB and Bluetooth layouts are kept apart by
  storing one user profile **per fingerprint** under that key; resolution picks the one whose
  fingerprint is the node the daemon reads. (Revised during implementation: same outcome as adding
  the bus to the key, without re-keying stored data.)
- Stored per key: the user profiles (SDL mapping + fingerprint) and the remap list, in a small
  versioned text record. No compiled bindings are stored.
- Export copies the profile as a full GameControllerDB line; import accepts one and takes the
  current read node's fingerprint.

### 9. UI on the main screen

The controller card shows the "Shown as" line from §4, with "Map controls" (the wizard, prefilled
with the profile in force so Skip keeps what works) and "Test & remap", a hub with the live test
view, "Remap buttons" (§7), and copy/paste of the profile as a database line. The "custom mapping" badge means a user profile or any remap exists.

### 10. Migration

- Seeded mappings are dropped: the database is consulted live now.
- A user-edited mapping becomes a user profile when every binding is source → its own slot (a
  hardware fix); the fingerprint is taken from the read node at migration time. Bindings that cross
  roles become remaps. Anything that fits neither is dropped, and the card says the mapping must be
  redone. Runs once, on the first resolve after upgrade.

## Phasing

1. Roles, database lookup, resolution, compilation, storage, migration. Fixes the bug.
2. Wizard and test view (the daemon's `monitor` mode). Replaces the old list editor.
3. Remaps, presets, import/export.

Phases 1 and 2 are merged into `development` together: after phase 1 alone the old editor would
write a format nothing reads, and there would be no way to fix an unknown pad. (Builder's call.)

## Left to the builder

`guide` stays out of the role list until the slot list grows one (the target declares `BTN_MODE`,
but no slot targets it today). Storage layout details, diagram artwork (PromptFont glyphs already exist), exact strings, the CRC16
variant (match SDL's `SDL_crc16`), and test fixtures captured from real `/proc` dumps.
