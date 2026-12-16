# Notices and attributions

Docking Enhancer (Odin Input Mirror)
Copyright (C) 2026 Ezequiel-CE

This program is free software, distributed under the terms of the GNU General
Public License v2.0. See [LICENSE](LICENSE) for the full text.

## Third-party techniques and code

### No-root PServer technique

The no-root approach used by this project — obtaining the stock firmware's
`PServerBinder` service via reflection and running privileged commands through
it — was pioneered by **ClusterTune**
(https://github.com/AurelioB/ClusterTune) and popularized by **PULSE**
(https://github.com/keiretrogaming/pulse), which is licensed under the GNU
General Public License v2.0.

The PServerBinder access code in
`android/data/src/main/java/com/odininputmirror/data/PServerExec.kt` is adapted
from PULSE's `RootExec.kt`. This project is licensed under the GPL v2.0 in part
because it incorporates that work.

Please keep this attribution intact in any fork or redistribution; the GPL
requires it.

### Xbox 360 controller support (Linux xpad)

`android/app/src/main/native/xinput_usb.c` and `x360.c` port the Xbox 360 part
of the Linux kernel's xpad driver (`drivers/input/joystick/xpad.c`, GPL-2.0 or
later) to user space: its device table, the meaning of the XInput interface
class, the input report layout, and the rumble packet. xpad's copyright notice
is kept at the top of those files. Copyright (c) 2002 Marko Friedemann and the
other xpad authors listed there.
