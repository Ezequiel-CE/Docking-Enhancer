# Combos configurables: plan de implementación

> **Para agentes:** SUB-SKILL REQUERIDA: usar superpowers:subagent-driven-development o superpowers:executing-plans para implementar este plan tarea por tarea. Los pasos usan casillas (`- [ ]`) para el seguimiento.

**Objetivo:** que los disparadores de Cerrar app, Modo ratón y Atrás se puedan cambiar desde Ajustes, capturándolos del mando, con los valores de fábrica de hoy.

**Arquitectura:** la app manda un bloque `triggers` en la config en caliente y el daemon reemplaza las comprobaciones fijas (`is_select_button`, `is_start_button`, `BTN_THUMBR`, `is_home_button`) por un módulo nuevo `combos.c`, que evalúa cualquier disparador de 1 o 2 botones. La captura suma un modo `capture chord` que reporta el conjunto de botones apretados juntos.

**Tecnología:** C (daemon, NDK, pruebas de host con `run.sh`), Kotlin y Compose (`:domain`, `:data`, `:app`).

**Diseño:** `docs/superpowers/specs/2026-12-16-configurable-combos-design.md` (hoy en `/mnt/project-files/designs/`; la Tarea 1 lo copia al repo).

## Restricciones globales

- Valores de fábrica: Cerrar app = Select + Start, mantener 3000 ms; Modo ratón = Select + R3, mantener 500 ms; Atrás = Home, toque de menos de 700 ms.
- Cerrar app y Modo ratón: exactamente 2 botones. Atrás: 1 o 2 botones.
- Códigos guardados: los crudos del mando de origen (`button CODE` de la captura), antes del mapeo.
- Alias: un disparador con `BTN_SELECT` (314) acepta también `KEY_SELECT`; `BTN_START` (315) acepta `KEY_START` cuando existe; `BTN_MODE` (316) acepta `KEY_HOMEPAGE` (172) y `KEY_HOME` (102). Es lo que hoy hacen `is_select_button`, `is_start_button` e `is_home_button`, y mantiene igual a quien actualiza.
- Config: `"triggers": {"kill_app": [314, 315], "mouse": [314, 318], "back": [316]}`. Bloque o acción ausente: se conserva el valor en curso (regla actual de `parse_config`). Lista presente pero inválida (cantidad equivocada, código repetido, código ≥ `KEY_CNT`): valor de fábrica, nunca "sin disparador".
- Los gatillos analógicos no se aceptan en esta versión.
- Cambiar un combo no reinicia el mirror: viaja por `reload` y se confirma por la generación del heartbeat.
- Textos de la app en inglés, como el resto de la UI (`strings.xml` y `MirrorScreen.kt` están en inglés). Mi llamada: los textos en castellano del diseño se traducen. Ver la tabla de textos en la Tarea 6.
- Git: commits locales en una rama de feature desde `development` en la PC del usuario, merge local a `development`. Nunca push ni PR. Conventional Commits, sin trailers de IA. El binario `assets/input_mirror/input_mirror` y su `.sha256` van en el mismo commit que el cambio en C (`scripts/build-input-mirror.ps1`).
- En el Odin se instala la build de debug con `-PforceDock=true`, y el flag se revierte en el repo después.

## Foco de revisión

1. **Botón del combo soltado durante la captura.** Abrir y cerrar el diálogo con un botón del combo apretado no puede dejarlo "pegado": `reset_combos` tiene que limpiar los estados nuevos (prueba `test_capture_resets_trigger_state`, Tarea 2).
2. **Reload a mitad de un combo.** Cambiar el disparador de Atrás mientras su botón está tragado tiene que terminar esa pulsación con las reglas viejas, como hoy hace `home_swallowed` al apagar el interruptor (prueba `test_back_trigger_change_mid_press_finishes_old_press`, Tarea 2).
3. **Atrás con combo y el primer botón soltado antes que el segundo.** El segundo ya fue tragado: su suelta también se traga, y Atrás sale solo si fue toque (prueba `test_back_chord_first_released_first`, Tarea 2).
4. **Mando sin nombres conocidos.** Un código sin etiqueta se muestra como "Button 307" y no rompe la pantalla (prueba `labelFallsBackToCode`, Tarea 4).
5. **Config vieja sin `triggers`.** Un daemon que arranca con una config anterior a esta versión usa los valores de fábrica (prueba `test_config_without_triggers_keeps_defaults`, Tarea 1).

---

### Tarea 1: Disparadores en la config del daemon

**Archivos:**
- Crear: `android/app/src/main/native/combos.h` (solo `struct trigger` y los valores de fábrica en esta tarea)
- Modificar: `android/app/src/main/native/config.h`, `android/app/src/main/native/config.c`
- Prueba: `android/app/src/test/native/daemon_test.c`
- Copiar el diseño a `docs/superpowers/specs/2026-12-16-configurable-combos-design.md`

**Interfaces:**
- Produce:
  - `#define TRIGGER_MAX_KEYS 2`
  - `struct trigger { int count; unsigned short codes[TRIGGER_MAX_KEYS]; };`
  - `extern const struct trigger TRIGGER_DEFAULT_KILL_APP, TRIGGER_DEFAULT_MOUSE, TRIGGER_DEFAULT_BACK;`
  - `struct config` suma `struct trigger kill_app_trigger, mouse_trigger, back_trigger;`
  - `static int json_int_list(const char *json, const char *key, int *out, int max)` en `config.c`: devuelve la cantidad leída, o -1 si la clave no está.

- [ ] **Paso 1: Escribir las pruebas que fallan**

```c
static void test_config_reads_triggers(void);            // {"generation":1,"triggers":{"kill_app":[304,305],"mouse":[314,318],"back":[314,305]}} → kill_app {2,{304,305}}, back {2,{314,305}}
static void test_config_without_triggers_keeps_defaults(void); // current = fábrica, sin bloque → los tres iguales a TRIGGER_DEFAULT_*
static void test_config_invalid_trigger_falls_back(void); // "kill_app":[304] → TRIGGER_DEFAULT_KILL_APP; "back":[] → TRIGGER_DEFAULT_BACK; "mouse":[314,314] → TRIGGER_DEFAULT_MOUSE; "back":[70000] → TRIGGER_DEFAULT_BACK
static void test_config_absent_action_keeps_current(void); // current.back = {1,{304}}, documento solo con kill_app → back sigue {1,{304}}
```

- [ ] **Paso 2: Correr y ver que fallan**

Correr: `sh android/app/src/test/native/run.sh`
Esperado: error de compilación (`struct trigger` no existe).

- [ ] **Paso 3: Implementar**

`parse_config` lee las tres listas con `json_int_list` (las claves `kill_app`, `mouse` y `back` son únicas en el documento, así que el escáner plano alcanza). Validación según las restricciones globales. En `main`, `from_flags` y `running` arrancan con los valores de fábrica y con los disparadores en curso, respectivamente.

- [ ] **Paso 4: Correr y ver que pasan**

Correr: `sh android/app/src/test/native/run.sh`
Esperado: `all tests passed` (o la línea final equivalente del runner) y salida 0.

- [ ] **Paso 5: Commit** (todavía sin cambio de comportamiento; el binario se reconstruye en la Tarea 2)

```bash
git add docs/superpowers/specs/2026-12-16-configurable-combos-design.md android/app/src/main/native/combos.h android/app/src/main/native/config.* android/app/src/test/native/daemon_test.c
git commit -m "feat(daemon): parse configurable combo triggers"
```

### Tarea 2: Evaluación genérica de combos en el daemon

**Archivos:**
- Crear: `android/app/src/main/native/combos.c`
- Modificar: `combos.h`, `input_mirror.c` (sacar `is_select_button`, `is_start_button`, `is_home_button`, `update_combo_tracking`, `handle_kill_combo_event`, `handle_home_as_back`, los campos `select_pressed`, `start_pressed`, `thumbr_pressed`, `combo_*`, `mouse_combo_*`, `home_*` de `mirror_state`), `scripts/build-input-mirror.ps1` si lista los `.c` a mano, `daemon_test.c` (sumar `#include "../../main/native/combos.c"`)
- Binario: `android/app/src/main/assets/input_mirror/input_mirror` y `.sha256`

**Interfaces:**
- Consume: `struct trigger` (Tarea 1).
- Produce (en `combos.h`):
  - `int trigger_key_matches(unsigned short trigger_code, unsigned short event_code);` con las clases de alias de las restricciones globales.
  - `int trigger_slot(const struct trigger *t, unsigned short event_code);` devuelve 0, 1 o -1.
  - `struct hold_combo { int held[TRIGGER_MAX_KEYS]; int triggered; long long armed_at_ms; };`
  - `void hold_combo_feed(struct hold_combo *c, const struct trigger *t, const struct input_event *ev, long long now_ms);` arma el temporizador solo con la pulsación de una tecla propia que completa el combo (la regla de hoy) y lo desarma cuando se suelta cualquiera.
  - `int hold_combo_due(struct hold_combo *c, long long hold_ms, long long now_ms);` devuelve 1 una sola vez por pulsación sostenida y marca `triggered`.
  - `int hold_combo_pending(const struct hold_combo *c);` para `compute_loop_timeout`.
  - `void hold_combo_reset(struct hold_combo *c);`
  - `struct tap_combo { int first_held; int swallowing; int swallowed_code; long long pressed_at_ms; };`
  - `enum tap_result { TAP_PASS = 0, TAP_SWALLOW, TAP_FIRE };`
  - `enum tap_result tap_combo_feed(struct tap_combo *c, const struct trigger *t, int enabled, const struct input_event *ev, long long now_ms, long long max_press_ms);`
  - `void tap_combo_reset(struct tap_combo *c);`
  - `mirror_state` gana `struct trigger kill_app_trigger, mouse_trigger, back_trigger; struct hold_combo kill_combo, mouse_combo; struct tap_combo back_combo;`

- [ ] **Paso 1: Portar las pruebas de combos que ya existen**

Las pruebas actuales de `daemon_test.c` que usan `key()`, `select_pressed`, `combo_pressed_at_ms` y `handle_home_as_back` se reescriben contra la API nueva con los disparadores de fábrica, **sin cambiar ninguna aserción**. Son la red de que quien actualiza no nota nada.

- [ ] **Paso 2: Escribir las pruebas nuevas**

```c
static void test_alias_select_matches_key_select(void);    // trigger_key_matches(BTN_SELECT, KEY_SELECT) == 1; (BTN_SELECT, BTN_START) == 0
static void test_alias_home_matches_homepage(void);        // trigger_key_matches(BTN_MODE, 172) == 1; (BTN_MODE, KEY_HOME) == 1
static void test_custom_kill_trigger_fires(void);          // kill = {304,305}: apretar 304, 305, now+3000 → hold_combo_due == 1; select+start ya no dispara
static void test_hold_fires_once_until_release(void);      // tras disparar, now+6000 sin soltar → 0; soltar y volver a mantener → 1
static void test_back_single_custom_swallows(void);        // back = {304}: press → TAP_SWALLOW, release a los 200 ms → TAP_FIRE; release a los 900 ms → TAP_SWALLOW
static void test_back_chord_passes_first(void);            // back = {314,305}: 314 press → TAP_PASS; 305 press → TAP_SWALLOW; 305 release a 200 ms → TAP_FIRE; 314 release → TAP_PASS
static void test_back_chord_second_alone_passes(void);     // 305 sin 314 → TAP_PASS en press y release
static void test_back_chord_first_released_first(void);   // 314 press, 305 press (tragado), 314 release → TAP_PASS, 305 release a 200 ms → TAP_FIRE
static void test_back_disabled_mid_press_finishes(void);   // press tragado, enabled=0, release → TAP_SWALLOW o TAP_FIRE, nunca TAP_PASS (la regla de hoy)
static void test_back_trigger_change_mid_press_finishes_old_press(void); // press de 316 tragado, apply_config con back={304}, release de 316 → no llega al target
static void test_capture_resets_trigger_state(void);       // held de kill_combo y back_combo en 0 tras reset_combos
static void test_loop_timeout_fast_while_custom_hold_pending(void); // kill={304,305} ambos apretados → compute_loop_timeout == 50
```

- [ ] **Paso 3: Correr y ver que fallan**

Correr: `sh android/app/src/test/native/run.sh`
Esperado: falla de compilación por la API nueva.

- [ ] **Paso 4: Implementar `combos.c` y conectar `input_mirror.c`**

Orden en el bucle, igual que hoy: captura, después `hold_combo_feed` para los dos combos de mantener (con cualquier interruptor, como el seguimiento actual), después `tap_combo_feed` del Atrás (`TAP_FIRE` ejecuta `run_command("input keyevent 4")`; `TAP_SWALLOW` y `TAP_FIRE` hacen `continue`), después ratón y reenvío. `maybe_fire_kill_combo` y `maybe_toggle_mouse_mode` usan `hold_combo_due` con 3000 y 500 ms. `apply_config` copia los disparadores; si un disparador cambió, resetea el `hold_combo` de esa acción, y para Atrás conserva `swallowing` hasta la suelta del código tragado (Foco de revisión 2).

- [ ] **Paso 5: Correr y ver que pasan**

Correr: `sh android/app/src/test/native/run.sh`
Esperado: todo pasa, sin avisos de ASan ni UBSan.

- [ ] **Paso 6: Reconstruir el binario y comprobar la sincronía**

Correr (PowerShell): `.\scripts\build-input-mirror.ps1` y después `powershell -File scripts/check-input-mirror-sync.ps1`
Esperado: el chequeo dice que el binario coincide con las fuentes.

- [ ] **Paso 7: Commit**

```bash
git add android/app/src/main/native android/app/src/test/native android/app/src/main/assets/input_mirror scripts/build-input-mirror.ps1
git commit -m "feat(daemon): evaluate combos from configurable triggers"
```

### Tarea 3: Captura de un acorde en el daemon

**Archivos:**
- Modificar: `capture.h`, `capture.c`, `input_mirror.c` (`drain_control` reconoce `capture chord` **antes** que `capture button`, porque usa `strstr`), `daemon_test.c`
- Binario: igual que la Tarea 2

**Interfaces:**
- Produce: `CAPTURE_CHORD` en `enum capture_want`; `struct capture` suma `unsigned short chord_codes[2]; int chord_count; int chord_down;`; líneas de log `chord A` o `chord A B` (en orden de pulsación) y `chord_axis`.

- [ ] **Paso 1: Pruebas que fallan**

```c
static void test_chord_single_button(void);        // press 304, release 304 → log "chord 304\n", latched
static void test_chord_two_buttons(void);          // press 314, press 305, release 305, release 314 → "chord 314 305\n"
static void test_chord_third_button_ignored(void); // 314, 305, 304 juntos → "chord 314 305\n"
static void test_chord_waits_for_all_released(void); // tras soltar solo uno, el log sigue vacío
static void test_chord_axis_rejected(void);        // ABS_Z más allá del 35 % → "chord_axis\n", latched
static void test_drain_control_chord(void);        // "capture chord\n" → CONTROL_CAPTURE_CHORD
```

- [ ] **Paso 2: Correr y ver que fallan** (`sh android/app/src/test/native/run.sh`, falla de compilación)
- [ ] **Paso 3: Implementar.** Mientras el modo chord está abierto, todo se traga, como en los otros modos. `capture_begin` limpia el acorde.
- [ ] **Paso 4: Correr y ver que pasan**
- [ ] **Paso 5: Binario, chequeo de sincronía y commit** `feat(daemon): capture a button chord`

### Tarea 4: Modelo de disparadores en `:domain`

**Archivos:**
- Crear: `android/domain/src/main/java/com/odininputmirror/domain/model/ComboTriggers.kt`
- Modificar: `MirrorSettings.kt` (campo `comboTriggers: ComboTriggers = ComboTriggers.DEFAULT`), `MirrorStatus.kt` (mismo campo), `CaptureResult.kt` (`CaptureKind.CHORD`, `CaptureResult.Chord(codes: List<Int>)`, `data object CaptureResult.ChordAxis`)
- Prueba: `android/domain/src/test/java/com/odininputmirror/domain/model/ComboTriggersTest.kt`

**Interfaces:**
- Produce:
  - `enum class ComboAction { KILL_APP, MOUSE, BACK }` con `val needsTwoButtons: Boolean` (true para KILL_APP y MOUSE)
  - `data class ComboTrigger(val codes: List<Int>)`
  - `data class ComboTriggers(val killApp: ComboTrigger, val mouse: ComboTrigger, val back: ComboTrigger) { fun of(action: ComboAction): ComboTrigger; fun with(action: ComboAction, trigger: ComboTrigger): ComboTriggers; companion object { val DEFAULT: ComboTriggers } }`
  - `object ComboCodes { const val SELECT = 314; const val START = 315; const val HOME = 316; const val THUMBR = 318; fun canonical(code: Int): Int }`: los mismos alias que el daemon.
  - `sealed interface TriggerCheck { data object Ok; data object NeedsTwoButtons; data class UsedBy(val action: ComboAction); data object SwallowsButton }`
  - `fun checkTrigger(action: ComboAction, trigger: ComboTrigger, current: ComboTriggers): TriggerCheck`
  - `object ButtonNames { fun label(code: Int, keyLabels: Map<Int, String>): String }`: primero la etiqueta del `.kl` del mando (`BUTTON_SELECT` → "Select", `BUTTON_A` → "A", `BUTTON_THUMBR` → "R3", etc.), después una tabla fija de códigos evdev estándar, y si no, "Button N".
  - `fun ComboTrigger.describe(keyLabels: Map<Int, String>): String`, que une con " + ".

- [ ] **Paso 1: Pruebas que fallan**

```kotlin
@Test fun defaultsMatchTodaysCombos()      // DEFAULT.killApp.codes == listOf(314, 315); mouse == listOf(314, 318); back == listOf(316)
@Test fun killAppNeedsTwoButtons()         // checkTrigger(KILL_APP, ComboTrigger(listOf(304)), DEFAULT) == NeedsTwoButtons
@Test fun duplicateIsRejected()            // checkTrigger(MOUSE, ComboTrigger(listOf(315, 314)), DEFAULT) == UsedBy(KILL_APP)  (orden no importa)
@Test fun duplicateThroughAliasIsRejected() // checkTrigger(MOUSE, ComboTrigger(listOf(0x161 /* KEY_SELECT */, 315)), DEFAULT) == UsedBy(KILL_APP)
@Test fun ownCurrentTriggerIsNotDuplicate() // checkTrigger(KILL_APP, ComboTrigger(listOf(314, 315)), DEFAULT) == Ok (solo se compara con las OTRAS acciones)
@Test fun backSingleNonHomeWarns()         // checkTrigger(BACK, ComboTrigger(listOf(304)), DEFAULT) == SwallowsButton
@Test fun backSingleHomeIsOk()             // checkTrigger(BACK, ComboTrigger(listOf(316)), DEFAULT) == Ok
@Test fun backChordIsOk()                  // checkTrigger(BACK, ComboTrigger(listOf(314, 304)), DEFAULT) == Ok
@Test fun labelUsesKeyLayout()             // ButtonNames.label(314, mapOf(314 to "BUTTON_SELECT")) == "Select"
@Test fun labelFallsBackToCode()           // ButtonNames.label(307, emptyMap()) == "Button 307"
@Test fun describeJoinsNames()             // ComboTrigger(listOf(314, 315)).describe(emptyMap()) == "Select + Start"
```

- [ ] **Paso 2: Correr y ver que fallan.** Desde `android/`: `./gradlew :domain:test --tests "*ComboTriggersTest*"`. Esperado: no compila.
- [ ] **Paso 3: Implementar.**
- [ ] **Paso 4: Correr y ver que pasan.**
- [ ] **Paso 5: Commit** `feat(domain): model combo triggers and their checks`

### Tarea 5: Guardar disparadores y mandarlos al daemon (`:data`)

**Archivos:**
- Modificar: `MirrorSettingsRepository.kt` (`fun setComboTrigger(action: ComboAction, trigger: ComboTrigger)` y `fun resetComboTriggers()`, los dos avanzan `configGeneration`), `AndroidMirrorSettingsRepository.kt` (claves `trigger_kill_app`, `trigger_mouse`, `trigger_back`, guardadas como `"314,315"`; un valor ilegible se lee como el de fábrica), `InputMirrorConstants.kt` (`CAPTURE_CHORD_COMMAND = "capture chord\n"` y las claves), `RootMirrorProcessRepository.kt` (`configJson` escribe el bloque `triggers`; `beginCapture(CHORD)`; `parseCaptureLine` lee `chord` y `chord_axis`), los fakes de prueba que implementan `MirrorSettingsRepository`
- Pruebas: `RootMirrorProcessRepositoryTest.kt` y una nueva `AndroidMirrorSettingsRepositoryTriggersTest.kt` si el repositorio se puede probar con Robolectric como los demás; si no, la serialización va en una función pura `ComboTriggers.toPrefs()`/`comboTriggersFromPrefs()` con su prueba en `:data`.

- [ ] **Paso 1: Pruebas que fallan**

```kotlin
@Test fun configJsonCarriesTriggers()     // el JSON escrito contiene "triggers": {"kill_app": [314, 315], "mouse": [314, 318], "back": [316]}
@Test fun parsesChordLine()               // parseCaptureLine("chord 314 305") == CaptureResult.Chord(listOf(314, 305))
@Test fun parsesChordAxisLine()           // parseCaptureLine("chord_axis") == CaptureResult.ChordAxis
@Test fun triggersRoundTripThroughPrefs() // con(back = listOf(314, 304)) → guardar → leer == igual
@Test fun unreadableTriggerReadsDefault() // "abc" → ComboTriggers.DEFAULT.back
@Test fun settingTriggerBumpsGeneration() // generation antes + 1
```

- [ ] **Paso 2: Correr y ver que fallan.** `./gradlew :data:testDebugUnitTest`
- [ ] **Paso 3: Implementar.**
- [ ] **Paso 4: Correr y ver que pasan.**
- [ ] **Paso 5: Commit** `feat(data): persist combo triggers and send them live`

### Tarea 6: Sección Combos en Ajustes y textos de la pantalla principal (`:app`)

**Archivos:**
- Crear: `android/app/src/main/java/com/odininputmirror/ui/ComboCaptureController.kt` (máquina de estados de la captura, sin Compose, para poder probarla), `ui/ComboSettings.kt` (la sección y el diálogo en Compose)
- Modificar: `SettingsViewModel.kt` (estado de combos, `startCapture(action)`, `save()`, `retry()`, `cancel()`, `restoreDefaults()`), `SettingsScreen.kt` (la sección va debajo de Notificaciones), `MirrorScreen.kt` y `MirrorViewModel.kt` (títulos y descripciones con el disparador actual)
- Prueba: `android/app/src/test/java/com/odininputmirror/ui/ComboCaptureControllerTest.kt`

**Interfaces:**
- Consume: `ComboAction`, `ComboTrigger`, `checkTrigger`, `ButtonNames` (Tarea 4); `MirrorProcessRepository.beginCapture(CaptureKind.CHORD)`, `readCaptures`, `endCapture`; `MirrorSettingsRepository.setComboTrigger`, `resetComboTriggers` (Tarea 5).
- Produce: `class ComboCaptureController(process: MirrorProcessRepository, settings: MirrorSettingsRepository, clock: () -> Long)` con `val state: StateFlow<ComboCaptureState>` y `sealed interface ComboCaptureState { Idle; Listening(action); NeedsSecond(action, first: Int); AxisRejected(action); Captured(action, trigger, check: TriggerCheck); Saved; Failed(reason) }`. Sondea `readCaptures` como `ControllerTestController`, cada 100 ms, y renueva la captura cada 20 s para que no venza a los 30.

- [ ] **Paso 1: Pruebas que fallan**

```kotlin
@Test fun singleButtonForKillAppAsksForSecond()  // Chord([304]) en KILL_APP → NeedsSecond(KILL_APP, 304) y vuelve a pedir captura
@Test fun secondPressCompletesPair()              // después Chord([305]) → Captured(KILL_APP, [304, 305], Ok)
@Test fun axisIsRejected()                        // ChordAxis → AxisRejected, captura reabierta
@Test fun duplicateIsShownNotSaved()              // Captured(..., UsedBy(KILL_APP)); save() no llama a setComboTrigger
@Test fun swallowWarningNeedsConfirmation()       // Captured(BACK, [304], SwallowsButton); save() sin confirm=true no guarda; con confirm=true guarda
@Test fun cancelEndsCapture()                     // cancel() → endCapture() llamado una vez, Idle
@Test fun undeliveredCaptureFails()               // beginCapture devuelve false → Failed
```

- [ ] **Paso 2: Correr y ver que fallan.** `./gradlew :app:testDebugUnitTest --tests "*ComboCaptureControllerTest*"`
- [ ] **Paso 3: Implementar el controlador, el ViewModel y la UI.** Textos:

| Lugar | Texto |
|---|---|
| Sección | "Combos" / "Choose what the external controller presses for each shortcut." |
| Fila | "Close app" · "Select + Start · hold 3 s" · [Change] |
| Fila | "Mouse mode" · "Select + R3 · hold 0.5 s" · [Change] |
| Fila | "Back" · "Home · tap" · [Change] |
| Botón | "Restore defaults" (sin confirmación; mi llamada: se deshace volviendo a capturar) |
| Diálogo | "Press the button, or two buttons together, for <action>." |
| Diálogo | "This action needs two buttons. Press the second one." |
| Diálogo | "Use buttons, not triggers." |
| Diálogo | "<Back> already uses this." → "Already used by <action>." |
| Diálogo | "This button will stop reaching games. Use it anyway?" |
| Diálogo | [Save] [Try again] [Cancel] |
| Deshabilitado | "Connect the controller and dock to change combos." |
| Pantalla principal | "Home as Back" pasa a "Back"; su descripción, "<trigger> goes back"; "Select + Start closes app" pasa a "Close app" con "Hold <trigger> for 3 seconds to close the current app"; Virtual mouse nombra "<trigger>" en vez de "Select + right-stick (R3)" |

Los nombres de los botones salen de `ButtonNames.label` con las `keyLabels` de `inputDeviceRepository.sourceTraits(mappingKey)` del mando elegido; sin mando, la tabla fija.

- [ ] **Paso 4: Correr y ver que pasan.** Después `./gradlew :domain:test :data:testDebugUnitTest :app:testDebugUnitTest`.
- [ ] **Paso 5: Commit** `feat(app): change combo triggers from settings`

### Tarea 7: Verificación en el Odin

- [ ] **Paso 1: e2e del daemon.** `.\.claude\skills\mirror-e2e\scripts\build-harness.ps1` y `adb shell sh /data/local/tmp/e2e.sh`. Esperado: todo pasa. Si el e2e tiene casos de Select+Start o Home como Atrás, siguen pasando con los valores de fábrica. Se suma un caso: con `triggers.back = [304]` vía `reload`, un toque de 304 en el mando sintético produce `KEYCODE_BACK` y 304 no llega al target.
- [ ] **Paso 2: Build de debug con el flag.** `.\android\gradlew.bat -p .\android :app:assembleDebug -PforceDock=true`, instalar con `adb install -r`.
- [ ] **Paso 3: Prueba manual con el usuario.** Cambiar Atrás a Select + B, comprobar que Select sigue llegando a un juego y que Select + B vuelve atrás; restaurar de fábrica; comprobar que Select + Start (3 s) sigue cerrando la app.
- [ ] **Paso 4: Revertir el flag** si quedó en el repo, comprobar `git status` limpio y hacer el merge local a `development`.
