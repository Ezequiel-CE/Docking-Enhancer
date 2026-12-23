# Combos configurables — diseño

Fecha: 2026-12-16 · Estado: aprobado por Ezequiel el 2026-12-16 · Va al repo como `docs/superpowers/specs/2026-12-16-configurable-combos-design.md` cuando se implemente.

## Para qué

Hoy los disparadores de las tres acciones del mando están fijos en el daemon: Select + Start (mantener 3 s) cierra la app, Select + R3 (mantener 0,5 s) activa el ratón virtual y un toque de Home vuelve Atrás. Si un juego usa esa combinación, o al usuario le resulta incómoda, no hay forma de cambiarla. El objetivo es que cada uno pueda elegir el disparador desde Ajustes, sin cambiar nada para quien nunca entre a esa sección.

## Objetivos

- Cambiar el disparador de las tres acciones existentes desde ⚙ Ajustes, leyéndolo del mando.
- Los valores de fábrica son exactamente los de hoy. Al actualizar, nadie nota diferencias.
- "Home como Atrás" pasa a llamarse **Atrás**, en Ajustes y en la pantalla principal.

## Fuera de alcance

- Acciones nuevas (Home, volumen, captura, recientes). Se descartaron: el usuario no las ve útiles.
- Cambiar la forma de disparo (toque o mantener) o los tiempos. Cada acción conserva la suya.
- Configurar los controles internos del modo ratón (A clic, B clic derecho, R1 persiana).
- Perfiles por app o por mando: los combos son globales.

## Lo que lo haría un fracaso aunque funcione

- Que un usuario que actualiza vea un combo distinto al de antes.
- Que un combo mal elegido deje el mando "mudo" o atrapado (por ejemplo, Atrás asignado a A sin aviso).
- Que cambiar un combo reinicie el mirror (el mando se ve un segundo como segundo jugador).

## Comportamiento

### Las tres acciones

| Acción | De fábrica | Forma de disparo | Acepta |
|---|---|---|---|
| Cerrar app | Select + Start | mantener 3 s | solo combo de 2 botones |
| Modo ratón | Select + R3 | mantener 0,5 s | solo combo de 2 botones |
| Atrás | Home | toque (< 700 ms) | 1 botón o combo de 2 |

Los interruptores de la pantalla principal siguen igual: activan o desactivan cada acción. Solo cambia el título "Home as Back" por "Back" y su descripción pasa a nombrar el disparador actual ("El botón Home vuelve atrás", o el que se haya elegido). Las descripciones de Cerrar app y Modo ratón también nombran su combo actual, que hoy está escrito a mano.

### Pantalla en Ajustes

Una sección nueva "Combos" en ⚙ Ajustes, debajo de Notificaciones:

```
Combos
  Cerrar app     Select + Start · mantener 3 s     [Cambiar]
  Modo ratón     Select + R3 · mantener 0,5 s      [Cambiar]
  Atrás          Home · toque                      [Cambiar]
                                     [Restaurar valores de fábrica]
```

Todo se maneja con el mando, como el resto de la app.

### Cambiar un disparador

1. "Cambiar" abre un diálogo: "Apretá en el mando el botón o los dos botones para <acción>". Mientras está abierto, el mando no llega a los juegos ni dispara combos (usa el modo captura que ya tiene el daemon).
2. Se registra lo que el usuario mantiene apretado junto: al soltar todo, eso es el disparador. Uno o dos botones; si aprieta un tercero se queda con los dos primeros.
3. Cerrar app y Modo ratón con un solo botón: el diálogo dice "Esta acción necesita dos botones, apretá el segundo" y sigue esperando.
4. Se muestra el resultado ("Select + B") con **Guardar** y **Probar de nuevo**. Nada se guarda hasta Guardar.
5. Validaciones al guardar:
   - Si otra acción ya usa ese mismo disparador: "Ya lo usa <acción>" y no se guarda.
   - Atrás con un solo botón que no sea Home: aviso "Este botón dejará de llegar a los juegos" y se pide confirmar.
6. Sin mirror activo (no hay mando o no está en el dock) el botón Cambiar queda deshabilitado con el texto "Conectá el mando y dockeá para cambiar combos", porque la captura la hace el daemon.

### Reglas de disparo (las de hoy, generalizadas)

- **Combos de mantener** (Cerrar app, Modo ratón): los dos botones siguen llegando al juego mientras se mantienen; la acción se dispara una vez al cumplirse el tiempo y no se repite hasta soltar. Igual que hoy.
- **Atrás con un botón**: ese botón se traga entero (no llega al juego) y Atrás sale al soltar si fue un toque de menos de 700 ms. Una pulsación larga no manda nada. Igual que hoy con Home.
- **Atrás con combo** (por ejemplo Select + B): el primer botón llega al juego normalmente; el segundo, si se aprieta con el primero mantenido, se traga y Atrás sale al soltarlo si fue un toque. Apretado sin el primero, el segundo funciona normal en el juego.

## Enfoque elegido

Se consideraron tres formas:

1. **Tabla de disparadores en la config (elegida).** La app manda en `input_mirror.config.json` un bloque `triggers` con los códigos de cada acción; el daemon reemplaza las tres comprobaciones fijas (`is_select_button`, `is_start_button`, `BTN_THUMBR`, `is_home_button`) por una lectura genérica de esa tabla. Usa la recarga en caliente que ya existe, así que cambiar un combo no reinicia el mirror.
2. Pasarlos como flags de línea de comandos. Descartada: cada cambio reiniciaría el daemon, que es justo lo que la recarga en caliente evita.
3. Detectar los combos en la app (Kotlin) y mandar la acción al daemon. Descartada: la app no ve el mando agarrado (el daemon lo tiene con `EVIOCGRAB`), y sumaría latencia.

El usuario dejó el cómo en mis manos; la elección es mía.

## Detalles para quien lo construya

- **Formato en la config**: `"triggers": {"kill_app": [314, 315], "mouse": [314, 318], "back": [316]}`. Si falta el bloque o una acción, el daemon usa los valores de fábrica. Una lista vacía o inválida para una acción vale como "de fábrica", nunca como "sin disparador".
- **Qué códigos se guardan**: los crudos del mando de origen, tal como los reporta la captura (`button CODE`). Hoy los combos ya se evalúan sobre los códigos crudos, antes del mapeo, así que es consistente. La UI muestra el nombre buscándolo en el mapeo del mando (el código crudo que corresponde a "Select" en ese mando); si no encuentra nombre, muestra "Botón N".
- **Home de fábrica**: hoy `is_home_button` acepta varios códigos (KEY_HOMEPAGE, KEY_HOME, BTN_MODE, 172). El valor de fábrica de Atrás tiene que seguir aceptándolos todos; se representa como un valor especial "home" y no como un código fijo. Lo mismo para Select y Start, que hoy aceptan alias.
- **Gatillos analógicos**: la captura puede devolver `axis_button` si el usuario aprieta un gatillo. Para esta versión no se aceptan como parte de un combo; el diálogo dice "Usá botones, no gatillos". Mi llamada, para no meter ejes en la detección de combos.
- **Dónde se guarda**: en `AndroidMirrorSettingsRepository`, junto a los interruptores, y avanza `configGeneration` igual que ellos.
- **Captura**: hace falta un modo nuevo `capture chord` en el fifo que reporte el conjunto de botones mantenidos al soltar todo (`chord CODE [CODE]`). Los modos `button` y `stick` actuales terminan en la primera pulsación.
- **Pruebas**: unitarias para validación (duplicados, uno contra dos botones, valores de fábrica) y serialización; pruebas de host del daemon para la detección genérica (incluido "Atrás con combo"); y el e2e en el Odin antes de cerrar, porque toca el daemon.

## Abierto para quien lo construya

- La redacción exacta de los textos.
- Si "Restaurar valores de fábrica" pide confirmación o no.
