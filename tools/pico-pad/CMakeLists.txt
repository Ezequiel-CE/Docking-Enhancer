# Built by scripts/build-pico-pad.ps1, which passes PICO_SDK_PATH, PICO_TOOLCHAIN_PATH and picotool_DIR and the other
# paths, and generates wifi_config.h in WIFI_CONFIG_DIR.
cmake_minimum_required(VERSION 3.13...3.27)
set(PICO_BOARD pico2_w)
include($ENV{PICO_SDK_PATH}/pico_sdk_init.cmake)
project(pico_pad C CXX ASM)
set(CMAKE_C_STANDARD 11)
pico_sdk_init()

set(SOURCES main.c bootsel_button.c usb_driver.c pad_command.c pad_net.c pad_mode.c mode_data.c
    mode_xbox360.c mode_xboxone.c mode_sony.c mode_switch.c mode_generic.c mode_8bitdo.c
    mode_bluetooth.c bt_driver.c)
add_executable(pico-pad ${SOURCES})
set_source_files_properties(${SOURCES} PROPERTIES COMPILE_OPTIONS "-Wall;-Wextra;-Werror")
target_include_directories(pico-pad PRIVATE ${CMAKE_CURRENT_LIST_DIR} ${WIFI_CONFIG_DIR})
target_link_libraries(pico-pad PRIVATE pico_stdlib pico_unique_id tinyusb_device
    pico_cyw43_arch_lwip_poll pico_btstack_classic pico_btstack_cyw43)
# Pairings are written to flash, and nothing runs on the second core meanwhile.
target_compile_definitions(pico-pad PRIVATE PICO_FLASH_ASSUME_CORE1_SAFE=1)
pico_enable_stdio_usb(pico-pad 0)
pico_enable_stdio_uart(pico-pad 0)
pico_set_program_name(pico-pad "docking-enhancer test pad")
pico_add_extra_outputs(pico-pad)
