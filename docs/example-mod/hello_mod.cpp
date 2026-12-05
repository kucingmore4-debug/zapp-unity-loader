#include <android/log.h>

#include <cstdint>
#include <string>

#include "Cipher.h"
#include "Loader.h"
#include "imgui.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "HelloMod", __VA_ARGS__)

// Contract (same as Canvas):
// - Start() returns the Draw function; keep it fast, no scan/hook here.
// - Draw(bool*) runs every frame while the mod is checked in the menu.
//   selfManagedUI=false in .config, so the loader already wraps this in
//   ImGui::Begin/End: do not call Begin/End here.
// - InitLate() runs once after il2cpp is ready: scan/hook/patch here.
static bool g_checkbox = false;
static float g_slider = 0.5f;
static int g_clicks = 0;
static std::uintptr_t g_scanHit = 0;

static void Draw(bool* open) {
    (void)open;
    ImGui::Text("Hello! This mod was loaded by the ZApp Loader.");
    ImGui::Checkbox("Example checkbox", &g_checkbox);
    ImGui::SliderFloat("Example slider", &g_slider, 0.0f, 1.0f);
    if (ImGui::Button("Example button")) g_clicks++;
    ImGui::Text("Clicks: %d", g_clicks);
    ImGui::Text("Game versionCode: %u", Cipher::getGameVersionCode());
    ImGui::Text("libil2cpp base: 0x%lx",
                static_cast<unsigned long>(Cipher::getLibBase()));
    ImGui::Text("Scan hit: 0x%lx", static_cast<unsigned long>(g_scanHit));
}

extern "C" void* Start() {
    return reinterpret_cast<void*>(&Draw);
}

extern "C" void InitLate() {
    LOGI("InitLate: gameVersionCode=%u configPath=%s",
         Cipher::getGameVersionCode(), Cipher::getConfigPath().c_str());
    // Safe demo scan only: find the "il2cpp" string, patch nothing.
    g_scanHit = Cipher::scan(std::string("il2cpp"), "xxxxxx");
    LOGI("InitLate: scan(\"il2cpp\") -> 0x%lx",
         static_cast<unsigned long>(g_scanHit));
}
