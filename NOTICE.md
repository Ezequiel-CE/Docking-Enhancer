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

### SDL3, libusb and libudev-zero

The daemon `input_mirror` statically links three third-party libraries, built from the versions pinned
in `third-party/sdl/VERSIONS` with the patches in `third-party/sdl/patches`. Their licence texts are in
`third-party/sdl/licenses`:

- **SDL3** (https://libsdl.org), Copyright (C) 1997-2025 Sam Lantinga, under the zlib licence:

  > This software is provided 'as-is', without any express or implied warranty. In no event will the
  > authors be held liable for any damages arising from the use of this software.
  >
  > Permission is granted to anyone to use this software for any purpose, including commercial
  > applications, and to alter it and redistribute it freely, subject to the following restrictions:
  >
  > 1. The origin of this software must not be misrepresented; you must not claim that you wrote the
  >    original software. If you use this software in a product, an acknowledgment in the product
  >    documentation would be appreciated but is not required.
  > 2. Altered source versions must be plainly marked as such, and must not be misrepresented as being
  >    the original software.
  > 3. This notice may not be removed or altered from any source distribution.

  The version built here is altered by `third-party/sdl/patches/sdl-3.4.0.patch`.

  SDL3 includes **HIDAPI** (Copyright (c) 2010, Alan Ott, Signal 11 Software), used here under its
  BSD-style licence: `third-party/sdl/licenses/hidapi-LICENSE-bsd.txt`.

- **libusb** (https://libusb.info, source: https://github.com/libusb/libusb), under the GNU Lesser
  General Public License v2.1. It is linked statically into a program distributed under the GPL v2.0
  with its complete source, which includes the scripts that rebuild it against a modified libusb. Its
  licence text is `third-party/sdl/licenses/libusb-COPYING.txt`.

- **libudev-zero** (https://github.com/illiliti/libudev-zero), Copyright (c) 2020-2021 illiliti, under the
  ISC licence: permission to use, copy, modify, and/or distribute it for any purpose with or without
  fee is granted, provided the copyright notice and this permission notice appear in all copies; the
  software is provided "as is" without warranty of any kind.

### Fonts

Both under the SIL Open Font License 1.1:

- **Barlow**, Copyright 2017 The Barlow Project Authors (https://github.com/jpt/barlow):
  `third-party/barlow/LICENSE.txt`.
- **PromptFont** by Shinmera (Yukari Hafner), available at https://shinmera.com/promptfont:
  `third-party/promptfont/LICENSE.txt`.
