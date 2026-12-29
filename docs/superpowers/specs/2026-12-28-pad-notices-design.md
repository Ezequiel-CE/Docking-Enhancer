# Avisos de mando dormido y batería baja — diseño

Fecha: 2026-12-28 · Estado: aprobado por Ezequiel el 2026-12-28

## Para qué

Un mando Bluetooth que se duerme en medio de un juego hoy se anuncia como "Docking Enhancer deactivated": parece
que falló la app. Y un mando que se está por quedar sin batería no avisa nada.

## Qué ve el usuario

- El mando desaparece con el mirror activo, la consola en el dock y Automatic mirror encendido: toast "Controller
  disconnected", una vez por desconexión, en vez de "deactivated".
- Sacar del dock, apagar el mirror o elegir otro mando o favorito: sigue "deactivated".
- El mirror pasa solo a otro mando conectado: ningún aviso de desconexión.
- "Controller battery: 15%", con la carga leída, al bajar a 20 y a 10, una vez cada uno por sesión de mirror. Si ya arranca en 10
  o menos, solo el de 10. Nunca mientras carga.
- Settings → Notifications → "Pop-up messages", prendido de fábrica: apaga los cuatro avisos juntos. No toca la
  notificación de estado ni el porcentaje en la pantalla principal.
- Pantalla principal, junto a la conexión: "Bluetooth · 62%". Si el mando no informa batería, nada.

## Daemon

- **Con SDL:** `SDL_GetGamepadPowerInfo` se llama solo desde el hilo de SDL, que publica el último valor; el bucle
  principal lo lee con `sdl->battery`.
- **Con el kernel:** `capacity` y `status` del `power_supply` del mando real: el que cuelga del mismo dispositivo HID
  o, si la fuente es el gemelo del firmware, el que lleva el `uniq` del mando en el nombre. Solo se acepta con
  `scope` = `Device`, así que nunca es la batería de la consola. Se lee en un hilo propio: el kernel puede tener que
  preguntarle al mando y esperar la respuesta varios segundos, y el bucle principal no puede parar.
- El valor se acota a 0..100 (el 8BitDo marcó 116). "Full" cuenta como cargando: está enchufado.
- **Cadencia:** al abrir y cada 60 s. A los 5 s se relee si el mando todavía no dijo nada (hasta seis veces) o si el
  valor acaba de cruzar un umbral, para que haya una segunda lectura real que lo confirme.
- **Heartbeat:** línea `battery N` o `battery N charging`, antes de la línea `pad`; sin línea si no se sabe.

## App

- `DaemonHeartbeat.battery` y `parseHeartbeat`.
- `BatteryWatch`, pura: decide cuándo avisar. Un valor bajo tiene que sostenerse 15 s, tiempo en el que el daemon ya
  releyó. La sesión termina cuando el mirror deja de correr o pasa a otro mando.
- `PadGoneWatch`, pura: dice si el mirror terminó porque el mando se fue. Con un mando elegido o favorito, la decisión
  es `StopForSourceChange` tanto si se durmió como si el usuario eligió otro; se distinguen porque en el primer caso la
  elección es la misma que en el último tick en que el mirror estaba bien. No se compara con la del arranque: marcar
  como favorito el mando que ya se está usando no reinicia nada, y después se leería como un cambio.
- `MirrorStartAnnouncer` suma `Notice.Disconnected`.

## Casos cuidados

- Un reinicio del daemon en el mismo tick no es desconexión ni repite avisos.
- Un daemon viejo, sin línea `battery`: la app no dice nada.
- Al sacar la consola del dock, un mando USB se va junto con la pantalla: antes de avisar se vuelve a leer el dock.
