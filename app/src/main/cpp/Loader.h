#pragma once

#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

#include <jni.h>
#include <android/asset_manager_jni.h>

#include "imgui.h"

namespace Loader {

struct UserLib {
    bool UIEnabled = false;
    bool UISelfManaged = false;
    bool DisplaysUI = false;
    std::string Name;
    std::string Author;
    std::string Description;
    std::string Version;
    void (*InitLate)() = nullptr;
    void (*Draw)(bool*) = nullptr;
    void* (*Start)() = nullptr;
    ImGuiStyle Style;
    bool StyleSeeded = false;
    bool InitLateDone = false;
};

extern const char* libName;
extern std::uintptr_t libBase;

extern std::vector<UserLib> userLibs;
void pushUserLib(UserLib& lib);

extern AAssetManager* gameAssetManager;
extern std::atomic<std::uint32_t> gameVersionCode;
extern const char* configsPath;
extern const char* gameApkPath;
extern JavaVM* javaVM;
extern JNIEnv* jniEnv;
extern bool hideLoaderMenu;
extern bool initLateTimedOut;
extern bool frameRateLimited;
extern ImGuiStyle baseStyle;

bool isLibLoaded(const char* elfName);
std::uintptr_t findLibBase(const char* elfName);

void LoaderMenu();
void DrawMods();

} // namespace Loader
