# Build SDL for the handheld as a plain Linux target on the NDK's clang, so SDL picks its Linux
# backends (hidraw, libusb, udev) instead of the Android ones, which need Java. The patch's
# SDL_ANDROID_AS_LINUX keeps SDL_PLATFORM_LINUX defined on bionic. scripts/build-sdl-deps.ps1 sets
# SDL_NDK_TOOLCHAIN (the NDK's llvm/prebuilt/windows-x86_64) and SDL_DEPS_INCLUDE (libudev.h).
set(CMAKE_SYSTEM_NAME Linux)
set(CMAKE_SYSTEM_PROCESSOR aarch64)
file(TO_CMAKE_PATH "$ENV{SDL_NDK_TOOLCHAIN}" TC)
file(TO_CMAKE_PATH "$ENV{SDL_DEPS_INCLUDE}" DEPS_INCLUDE)
set(CMAKE_C_COMPILER "${TC}/bin/clang.exe")
set(CMAKE_CXX_COMPILER "${TC}/bin/clang++.exe")
set(CMAKE_AR "${TC}/bin/llvm-ar.exe" CACHE FILEPATH "")
set(CMAKE_RANLIB "${TC}/bin/llvm-ranlib.exe" CACHE FILEPATH "")
set(CMAKE_C_COMPILER_TARGET aarch64-linux-android23)
set(CMAKE_CXX_COMPILER_TARGET aarch64-linux-android23)
set(CMAKE_SYSROOT "${TC}/sysroot")
# Quoted: the repo path may contain spaces.
# Per-function sections, so the daemon's --gc-sections drops what the mirror never calls.
set(CMAKE_C_FLAGS_INIT "-DSDL_ANDROID_AS_LINUX -ffunction-sections -fdata-sections \"-I${DEPS_INCLUDE}\"")
set(CMAKE_C_STANDARD_LIBRARIES "-llog")
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)
