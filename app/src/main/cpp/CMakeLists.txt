cmake_minimum_required(VERSION 3.18.1)

project("loader")

add_library(
    loader
    SHARED
    main.cpp
    Cipher.cpp
    androidbk.cpp
    scroll.cpp
    imgui/imgui.cpp
    imgui/imgui_draw.cpp
    imgui/imgui_tables.cpp
    imgui/imgui_widgets.cpp
    imgui/backends/imgui_impl_opengl3.cpp
)

target_include_directories(
    loader PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/imgui
)

target_compile_options(loader PUBLIC $<$<COMPILE_LANGUAGE:CXX>:-std=c++17 -Wall>)
target_compile_options(loader PUBLIC -fexceptions)

find_package(shadowhook REQUIRED CONFIG)

target_link_libraries(
    loader
    log
    GLESv3
    EGL
    android
    z
    shadowhook::shadowhook
)
