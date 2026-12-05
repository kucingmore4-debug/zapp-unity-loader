cmake_minimum_required(VERSION 3.18.1)
project("hellomod")

add_library(hellomod SHARED hello_mod.cpp)

target_include_directories(hellomod PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/../../app/src/main/cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/../../app/src/main/cpp/imgui)

target_compile_options(hellomod PRIVATE -std=c++17 -O2 -fPIC)

# ImGui/Cipher symbols come from the loader at dlopen time, not linked here.
# The NDK toolchain adds --no-undefined; drop it for this target.
string(REGEX REPLACE "-Wl,--no-undefined( |$)" " " CMAKE_SHARED_LINKER_FLAGS
    "${CMAKE_SHARED_LINKER_FLAGS}")
target_link_options(hellomod PRIVATE -Wl,--unresolved-symbols=ignore-all)

# Stub with the loader's soname: gives the mod DT_NEEDED libloader.so so
# the linker binds its ImGui references to the already-loaded loader.
file(WRITE ${CMAKE_CURRENT_BINARY_DIR}/loader_stub.cpp "")
add_library(loader_stub SHARED ${CMAKE_CURRENT_BINARY_DIR}/loader_stub.cpp)
set_target_properties(loader_stub PROPERTIES OUTPUT_NAME loader)
target_link_libraries(hellomod PRIVATE "-Wl,--no-as-needed" loader_stub log)

add_custom_command(TARGET hellomod POST_BUILD
    COMMAND ${CMAKE_OBJCOPY} --add-section .config=${CMAKE_CURRENT_SOURCE_DIR}/config.json
            $<TARGET_FILE:hellomod>
    COMMENT "Embedding .config metadata into libhellomod.so")
