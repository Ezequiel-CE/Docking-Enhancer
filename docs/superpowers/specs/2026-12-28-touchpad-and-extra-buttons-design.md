# Touchpad como mouse, botones extra y menú rápido — diseño

Fecha: 2026-12-28 · Estado: pedido por Ezequiel el 2026-12-28; se prueba en la Odin junto con los avisos del mando

## Touchpad como mouse

### Qué ve el usuario

- Settings → "Touchpad as mouse", apagado de fábrica. Se aplica en vivo, sin reiniciar el mirror.
- Un dedo mueve el puntero mientras el resto del mando sigue jugando. Dos dedos hacen scroll. Apretar el touchpad es
  clic izquierdo; un toque suave no hace nada.
- Apoyar el dedo no hace saltar el puntero: solo cuenta cuánto se mueve. Después de un scroll, el dedo que quede
  apoyado no mueve nada hasta levantar los dos.
- El scroll sigue a los dedos, como en Android: bajarlos muestra lo que está más arriba.
- El puntero se va solo a los ~3 s: eso lo hace Android.
- Solo mandos que lee SDL y que tienen touchpad (PS4, PS5). En los demás el interruptor no hace nada.

### Daemon

- El hilo de SDL manda los toques por el mismo pipe que los botones, como eventos multitouch comunes (`ABS_MT_SLOT`,
  `ABS_MT_TRACKING_ID`, `ABS_MT_POSITION_X/Y`) sobre una superficie de 1920×1080. `sdl_map_touch` los arma.
- `touchpad.c`, pura, convierte toques en movimiento y scroll. `mouse.c` los escribe en el puntero.
- El clic llega como `BTN_TRIGGER_HAPPY9`. Con la opción encendida es del mouse y no llega a la captura, a los combos
  ni al juego. En el GameSir en modo PS4 ese clic es Select y sigue siéndolo.
- **Un solo mouse uinput:** se crea al arrancar el mirror con la opción encendida, o al encenderla, y vive hasta que
  termina o se apaga. Crear o destruir un dispositivo a mitad de juego corta una vibración en curso. Mouse mode usa el
  mismo; si la opción está apagada, Mouse mode lo sigue creando y destruyendo como siempre.
- El clic izquierdo puede venir de dos lados (la A en Mouse mode y el touchpad): se suelta cuando se sueltan los dos.
  Se suelta también al apagar la opción, al salir de Mouse mode (solo la parte de la A) y al terminar.
- Config: `"touchpad_mouse": true`. No hay opción de línea de comandos: la config la lleva siempre.

## Botones extra

### Qué ve el usuario

- En Mapping, el botón "Extra buttons", junto a Presets. Aparece con cualquier mando que lea SDL mientras el mirror
  está activo, aunque SDL no le conozca ninguno.
- Lista los extras que SDL dice que el mando tiene, más los que el usuario encontró: Share/Capture, L4, R4, L5, R5
  y el clic del touchpad (este último, solo con "Touchpad as mouse" apagado).
- Cada uno hace "Nothing" (de fábrica) o cualquiera de las acciones de los otros botones, o L4/R4 si el mando
  de la consola los declara, o un atajo: Quick menu, Back, Home, Recent apps, Mouse mode o Close app (este último,
  manteniendo apretado). Un botón con un atajo no le manda nada al juego.
- Un botón común también puede hacer de L4 o R4.
- "Find a button": el usuario aprieta el botón y la app dice qué llegó:
  - un extra: se suma a la lista de ese mando y se elige qué hace;
  - un botón común: "This button arrives as A. The controller itself copies it, so it can't be changed here.";
  - nada en 6 s: "Nothing arrived. This controller doesn't send that button in this mode."
- "Reset" los devuelve a Nothing. Los presets no los tocan y "Map all buttons" no los pide.
- Sirven también en los combos de Settings, con su nombre.
- "Try it" muestra lo que recibe la consola: un extra asignado enciende su destino. El extra en sí no se dibuja.

### Daemon

- Códigos, los mismos que usa xpad para las paletas: `KEY_RECORD` (MISC1), `BTN_TRIGGER_HAPPY5..8` (paletas derecha
  arriba, derecha abajo, izquierda arriba, izquierda abajo) y `BTN_TRIGGER_HAPPY9` (clic del touchpad).
- Un extra sin asignar, de un mando que lee SDL, no se manda al juego.
- Heartbeat: línea `extras 167 712`, con los códigos de los que SDL dice que el mando tiene, ya pasados por los
  arreglos por modelo. Con SDL la línea va siempre, aunque esté vacía; con el kernel no va.
- Dos botones con el mismo destino se sueltan con el último: `note_key_hold` ya lo hace por fila.

### App

- `ExtraButtons` (dominio): qué códigos son extras, cómo se llaman, y cómo se nombra un botón común que llegó.
- Se guardan en el mismo registro que los remaps (`ProfileCodec`, línea `extra`), aparte de `Remaps`: por eso los
  presets no los pisan y los registros viejos se leen igual.
- **Clave propia, por mando y modo.** La clave de los remaps ignora la versión del mando, así que un GameSir en modo
  PS4 y un DualShock 4 real la comparten. La de los extras usa el GUID entero, con versión. Por Bluetooth SDL informa
  versión 0: ahí se agrega la identidad del propio mando (`stableId`, su dirección Bluetooth).
- `compileBindings` suma una fila por extra asignado.
- Un daemon viejo, sin línea `extras`: el botón no aparece.

### Mandos que lee el kernel (como el 8BitDo Ultimate 2C por Bluetooth)

- Los extras salen de la línea del mando en la base de SDL (`paddle1..4`, `misc1`, `touchpad`). Sus índices cuentan
  sobre los botones del mando real, no los del gemelo del firmware. Se ofrecen los que el gemelo declara; si falta
  alguno, la pantalla dice que en ese modo no llegan a la consola.
- "Find a button" acepta cualquier botón que el mapeo no use. El botón que acompaña a un gatillo o a una cruceta que
  ya es un eje cuenta como copia.
- El daemon no puede saber cuáles son extras, así que uno sin asignar viaja como una fila hacia ningún lado.
- Se guardan con id de fabricante, producto y versión.

## Menú rápido

- Cuadro "Quick menu" en la pantalla principal, apagado de fábrica. Se abre con Select + R1 durante medio segundo
  (cambiable en Settings > Combos) o con un botón extra que lo tenga asignado; el botón anda aunque el cuadro esté apagado.
- Tiene batería, Rumble strength, Screen off, Charging separation, Swap A/B and X/Y y Touchpad as mouse. Cada uno
  aparece solo si la consola o el mando lo admite. No tiene Home, Recent apps, Mouse mode ni Close app.
- Se cierra con B o con lo mismo que lo abrió.
- El daemon decide cuándo se abre, porque es el que ve los botones: suelta lo apretado y deja de mandarle al juego. La
  app dibuja, y avisa cada 2 s que sigue ahí. Si deja de avisar 5 s, el daemon le devuelve el mando al juego.
- La ventana está detrás de una interfaz (`QuickMenuWindow`). La de hoy es un overlay sin foco. El permiso lo da la
  app por PServer.
- Sin probar: el overlay en una TV y encima de un juego.

## GameSir

- En modo Xbox, L4 y R4 van por un canal propio que lee `gamesir.c`. En PS4, un toque fijo del touchpad (480, 466)
  pasa a ser R4; puede ser algo guardado en ese mando y no de fábrica. En Switch no llega ninguno.
- **Una macro guardada en el mando** manda botones comunes junto con la paleta. Llegan iguales a los apretados a mano:
  el daemon no puede filtrarlos. Se borra desde el mando, y hay que hacerlo en cada modo.

## Lo que queda afuera

- **Un combo con el clic del touchpad** deja de funcionar mientras "Touchpad as mouse" está encendido.
- **GameSir por Bluetooth en modo PS4:** no se distingue de un DualShock 4, así que su botón de Select sería el clic.
- **`known_pads`:** los extras que el GameSir en PS4 anuncia y no tiene se quitan solo después de comprobarlo con el
  mando real en la Odin.
