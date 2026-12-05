#include <android/log.h>
#include <dlfcn.h>
#include <pthread.h>
#include <thread>
#include <chrono>

#include <cstdio>
#include <cstring>
#include <string>

#include "Cipher.h"
#include "InitializationGate.h"
#include "Loader.h"
#include "androidbk.h"
#include "imgui.h"
#include "imgui_internal.h"
#include "shadowhook.h"

#define LOG_TAG "UnityLoader"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace Loader {
const char* libName = "libil2cpp.so";
std::uintptr_t libBase = 0;
std::vector<UserLib> userLibs;
AAssetManager* gameAssetManager = nullptr;
std::atomic<std::uint32_t> gameVersionCode{0};
const char* configsPath = nullptr;
const char* gameApkPath = nullptr;
JavaVM* javaVM = nullptr;
JNIEnv* jniEnv = nullptr;
bool hideLoaderMenu = false;
bool initLateTimedOut = false;
bool frameRateLimited = false;
ImGuiStyle baseStyle;
} // namespace Loader

static Loader::InitializationGate g_modInitialization;

namespace {

std::uintptr_t findBaseFromMaps(const char* elfName) {
    FILE* maps = fopen("/proc/self/maps", "r");
    if (!maps) return 0;
    char line[1024];
    std::uintptr_t base = 0;
    while (fgets(line, sizeof(line), maps)) {
        std::uintptr_t start = 0, end = 0;
        char path[512] = {};
        if (sscanf(line, "%lx-%lx %*s %*s %*s %*s %511s", &start, &end, path) == 3) {
            const char* name = strrchr(path, '/');
            name = name ? name + 1 : path;
            if (strcmp(name, elfName) == 0) {
                base = start;
                break;
            }
        }
    }
    fclose(maps);
    return base;
}

void crash(JNIEnv* env, const char* reason) {
    jclass exception = env->FindClass("java/lang/Exception");
    if (exception != nullptr) env->ThrowNew(exception, reason);
}

// Mods reference ImGui/Cipher symbols from this library. It was loaded
// local via System.loadLibrary, so promote it to the global scope or
// dlopen(mod) cannot resolve those symbols.
void promoteSelfToGlobal() {
    static bool done = false;
    if (done) return;
    done = true;
    Dl_info info{};
    if (dladdr(reinterpret_cast<void*>(&promoteSelfToGlobal), &info) == 0 ||
        info.dli_fname == nullptr) {
        LOGE("dladdr failed, mod symbols may not resolve");
        return;
    }
    if (dlopen(info.dli_fname, RTLD_NOW | RTLD_GLOBAL | RTLD_NOLOAD) == nullptr) {
        LOGE("RTLD_GLOBAL promotion failed: %s", dlerror());
    } else {
        LOGI("loader symbols promoted to global scope: %s", info.dli_fname);
    }
}

// True once Unity has called il2cpp_init: il2cpp_domain_get returns non-null.
bool il2cppReady() {
    void* handle = dlopen(Loader::libName, RTLD_NOLOAD | RTLD_LOCAL);
    if (handle == nullptr) return false;
    using DomainGet = void* (*)();
    auto domainGet = reinterpret_cast<DomainGet>(dlsym(handle, "il2cpp_domain_get"));
    if (domainGet == nullptr) return false;
    return domainGet() != nullptr;
}

struct ModStyleScope {
    Loader::UserLib& lib;
    int colorStack, varStack;
    short disabledStack;

    explicit ModStyleScope(Loader::UserLib& l) : lib(l) {
        if (!lib.StyleSeeded) {
            lib.Style = Loader::baseStyle;
            lib.StyleSeeded = true;
        }
        const ImGuiContext& g = *ImGui::GetCurrentContext();
        colorStack = g.ColorStack.Size;
        varStack = g.StyleVarStack.Size;
        disabledStack = g.DisabledStackSize;
        ImGui::GetStyle() = lib.Style;
    }

    ~ModStyleScope() {
        const ImGuiContext& g = *ImGui::GetCurrentContext();
        if (g.ColorStack.Size == colorStack && g.StyleVarStack.Size == varStack &&
            g.DisabledStackSize == disabledStack) {
            lib.Style = ImGui::GetStyle();
        }
        ImGui::GetStyle() = Loader::baseStyle;
    }

    ModStyleScope(const ModStyleScope&) = delete;
    ModStyleScope& operator=(const ModStyleScope&) = delete;
};

} // namespace

namespace Loader {

void pushUserLib(UserLib& lib) {
    userLibs.push_back(lib);
}

bool isLibLoaded(const char* elfName) {
    return findLibBase(elfName) != 0;
}

std::uintptr_t findLibBase(const char* elfName) {
    if (strcmp(elfName, libName) == 0 && libBase != 0) return libBase;
    std::uintptr_t base = findBaseFromMaps(elfName);
    if (strcmp(elfName, libName) == 0 && base != 0) libBase = base;
    return base;
}

void DrawMods() {
    for (auto& lib : userLibs) {
        if (!lib.DisplaysUI || !lib.UIEnabled || lib.Draw == nullptr) continue;
        ModStyleScope styleScope(lib);
        if (lib.UISelfManaged) {
            ImGui::PushID(lib.Name.c_str());
        } else {
            ImGui::Begin(lib.Name.c_str());
        }
        lib.Draw(&lib.UIEnabled);
        if (lib.UISelfManaged) {
            ImGui::PopID();
        } else {
            ImGui::End();
        }
    }
}

void LoaderMenu() {
    if (!g_modInitialization.isReady()) return;
    if (hideLoaderMenu) {
        DrawMods();
        return;
    }
    ImGui::Begin("Unity Loader");
    bool anyUiMod = false;
    for (auto& lib : userLibs) if (lib.DisplaysUI) anyUiMod = true;
    if (anyUiMod && ImGui::BeginTable(
            "Mods##loader_mods_table", 2,
            ImGuiTableFlags_Borders | ImGuiTableFlags_RowBg)) {
        ImGui::TableSetupColumn("Mod", ImGuiTableColumnFlags_WidthStretch);
        ImGui::TableSetupColumn("Info", ImGuiTableColumnFlags_WidthFixed);
        ImGui::TableHeadersRow();
        for (auto& lib : userLibs) {
            if (!lib.DisplaysUI) continue;
            ImGui::TableNextRow();
            ImGui::TableSetColumnIndex(0);
            ImGui::Checkbox(lib.Name.c_str(), &lib.UIEnabled);
            ImGui::TableSetColumnIndex(1);
            ImGui::TextDisabled("(?)");
            if (ImGui::IsItemHovered()) {
                ImGui::BeginTooltip();
                ImGui::Text("%s v%s", lib.Name.c_str(), lib.Version.c_str());
                if (!lib.Author.empty()) ImGui::Text("Author: %s", lib.Author.c_str());
                if (!lib.Description.empty()) ImGui::TextWrapped("%s", lib.Description.c_str());
                ImGui::EndTooltip();
            }
        }
        ImGui::EndTable();
    }
    if (initLateTimedOut) {
        ImGui::TextColored(ImVec4(1.0f, 0.4f, 0.4f, 1.0f),
                "InitLate skipped: il2cpp not ready after 120s");
    }
    DrawMods();
    ImGui::Text("Application average %.3f ms/frame (%.1f FPS)",
                1000.0f / ImGui::GetIO().Framerate, ImGui::GetIO().Framerate);
    ImGui::Checkbox("Limit FPS", &frameRateLimited);
    ImGui::End();
}

} // namespace Loader

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* ) {
    Loader::javaVM = vm;
    vm->GetEnv(reinterpret_cast<void**>(&Loader::jniEnv), JNI_VERSION_1_6);
    return JNI_VERSION_1_6;
}

__attribute__((constructor))
static void loaderCtor() {
    LOGI("Unity Loader starting");
    shadowhook_init(SHADOWHOOK_MODE_MULTI, false);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_LoaderHostActivity_settle(
        JNIEnv* env, jclass ,
        jint gameVersionCode, jstring configDir,
        jobject gameAssets, jstring gameApkPath, jboolean hideMenu) {
    if (!g_modInitialization.begin()) {
        jclass error = env->FindClass("java/lang/IllegalStateException");
        if (error != nullptr) {
            env->ThrowNew(error, "Native game initialization already started");
        }
        return;
    }
    Loader::gameVersionCode = static_cast<std::uint32_t>(gameVersionCode);
    Loader::hideLoaderMenu = hideMenu;
    Loader::configsPath = env->GetStringUTFChars(configDir, nullptr);
    Loader::gameApkPath = env->GetStringUTFChars(gameApkPath, nullptr);
    Loader::gameAssetManager = AAssetManager_fromJava(env, gameAssets);
    Loader::libBase = Loader::findLibBase(Loader::libName);
    LOGI("libil2cpp base: %p", reinterpret_cast<void*>(Loader::libBase));
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_LibrarySelectorListener_onModLibrary(
        JNIEnv* env, jclass ,
        jstring path, jboolean displaysUI,
        jstring displayName, jstring author, jstring description,
        jstring version, jboolean selfManagedUI) {
    if (!g_modInitialization.isLoading()) {
        crash(env, "Mod registration outside initialization");
        return;
    }
    promoteSelfToGlobal();
    const char* cpath = env->GetStringUTFChars(path, nullptr);
    void* handle = dlopen(cpath, RTLD_LOCAL);
    if (handle == nullptr) {
        std::string msg = std::string("Mod ") + cpath + " failed to load: " + dlerror();
        env->ReleaseStringUTFChars(path, cpath);
        crash(env, msg.c_str());
        return;
    }
    env->ReleaseStringUTFChars(path, cpath);

    using StartFn = void* (*)();
    auto start = reinterpret_cast<StartFn>(dlsym(handle, "Start"));
    if (start == nullptr) {
        std::string msg = std::string("Mod has no Start(): ") + dlerror();
        crash(env, msg.c_str());
        return;
    }
    auto initLate = reinterpret_cast<void (*)()>(dlsym(handle, "InitLate"));
    if (initLate == nullptr) LOGI("Mod has no InitLate() (optional)");

    Loader::UserLib lib;
    lib.DisplaysUI = displaysUI;
    lib.UISelfManaged = selfManagedUI;
    lib.Name = env->GetStringUTFChars(displayName, nullptr);
    lib.Author = env->GetStringUTFChars(author, nullptr);
    lib.Description = env->GetStringUTFChars(description, nullptr);
    lib.Version = env->GetStringUTFChars(version, nullptr);
    lib.Start = start;
    lib.InitLate = initLate;

    using DrawFn = void (*)(bool*);
    lib.Draw = reinterpret_cast<DrawFn>(lib.Start());
    // Register every mod so non-UI mods still get InitLate; DrawMods and
    // the menu table filter on DisplaysUI.
    if (Loader::hideLoaderMenu && lib.DisplaysUI) lib.UIEnabled = true;
    Loader::pushUserLib(lib);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_LoaderHostActivity_completeModInitialization(
        JNIEnv* env, jclass ) {
    if (Loader::libBase == 0) {
        Loader::libBase = Loader::findLibBase(Loader::libName);
    }
    if (!g_modInitialization.publish()) {
        crash(env, "Invalid native initialization state");
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_LoaderHostActivity_lateInitUserLibs(
        JNIEnv* env, jclass ) {
    if (!g_modInitialization.isReady()) return;
    static std::atomic<bool> started{false};
    if (started.exchange(true)) return;
    std::thread([]() {
        bool mono = false;
        for (int i = 0; i < 600 && !il2cppReady(); i++) {
            // Mono Unity games never load libil2cpp. Once libunity is up
            // and il2cpp still absent after 15 s, InitLate can proceed.
            if (i >= 75 && Loader::findLibBase("libunity.so") != 0
                    && dlopen(Loader::libName, RTLD_NOLOAD | RTLD_LOCAL) == nullptr) {
                mono = true;
                break;
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(200));
        }
        if (mono) LOGI("libil2cpp absent, treating game as Mono Unity");
        if (!mono && !il2cppReady()) {
            LOGE("il2cpp not ready after 120s, InitLate skipped");
            Loader::initLateTimedOut = true;
            return;
        }
        Loader::libBase = Loader::findLibBase(Loader::libName);
        LOGI("libil2cpp base: %p", reinterpret_cast<void*>(Loader::libBase));
        for (auto& lib : Loader::userLibs) {
            if (lib.InitLate != nullptr && !lib.InitLateDone) {
                lib.InitLateDone = true;
                lib.InitLate();
                LOGI("InitLate() called for %s", lib.Name.c_str());
            }
        }
    }).detach();
}
