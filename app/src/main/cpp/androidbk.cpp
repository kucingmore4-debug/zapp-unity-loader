#include "androidbk.h"

#include <android/asset_manager_jni.h>
#include <android/input.h>
#include <android/keycodes.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>

#include <atomic>
#include <cfloat>
#include <cstring>
#include <ctime>
#include <mutex>
#include <unistd.h>
#include <vector>

#include "Loader.h"
#include "imgui.h"
#include "imgui_internal.h"
#include "backends/imgui_impl_opengl3.h"
#include "scroll.h"

#define LOG_TAG "UnityLoader"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

EGLDisplay g_display = EGL_NO_DISPLAY;
EGLSurface g_surface = EGL_NO_SURFACE;
EGLContext g_context = EGL_NO_CONTEXT;
EGLConfig g_config = nullptr;
EGLint g_format = 0;
ANativeWindow* g_window = nullptr;
std::atomic<bool> g_run{false};
double g_time = 0;
JavaVM* g_vm = nullptr;
jclass g_imguiClass = nullptr;
jmethodID g_getClipboard = nullptr;
jmethodID g_setClipboard = nullptr;

ImGuiKey keyCodeToImGuiKey(int32_t code) {
    switch (code) {
        case AKEYCODE_TAB: return ImGuiKey_Tab;
        case AKEYCODE_DPAD_LEFT: return ImGuiKey_LeftArrow;
        case AKEYCODE_DPAD_RIGHT: return ImGuiKey_RightArrow;
        case AKEYCODE_DPAD_UP: return ImGuiKey_UpArrow;
        case AKEYCODE_DPAD_DOWN: return ImGuiKey_DownArrow;
        case AKEYCODE_PAGE_UP: return ImGuiKey_PageUp;
        case AKEYCODE_PAGE_DOWN: return ImGuiKey_PageDown;
        case AKEYCODE_MOVE_HOME: return ImGuiKey_Home;
        case AKEYCODE_MOVE_END: return ImGuiKey_End;
        case AKEYCODE_INSERT: return ImGuiKey_Insert;
        case AKEYCODE_FORWARD_DEL: return ImGuiKey_Delete;
        case AKEYCODE_DEL: return ImGuiKey_Backspace;
        case AKEYCODE_SPACE: return ImGuiKey_Space;
        case AKEYCODE_ENTER: return ImGuiKey_Enter;
        case AKEYCODE_ESCAPE: return ImGuiKey_Escape;
        case AKEYCODE_APOSTROPHE: return ImGuiKey_Apostrophe;
        case AKEYCODE_COMMA: return ImGuiKey_Comma;
        case AKEYCODE_MINUS: return ImGuiKey_Minus;
        case AKEYCODE_PERIOD: return ImGuiKey_Period;
        case AKEYCODE_SLASH: return ImGuiKey_Slash;
        case AKEYCODE_SEMICOLON: return ImGuiKey_Semicolon;
        case AKEYCODE_EQUALS: return ImGuiKey_Equal;
        case AKEYCODE_LEFT_BRACKET: return ImGuiKey_LeftBracket;
        case AKEYCODE_BACKSLASH: return ImGuiKey_Backslash;
        case AKEYCODE_RIGHT_BRACKET: return ImGuiKey_RightBracket;
        case AKEYCODE_GRAVE: return ImGuiKey_GraveAccent;
        case AKEYCODE_CAPS_LOCK: return ImGuiKey_CapsLock;
        case AKEYCODE_SCROLL_LOCK: return ImGuiKey_ScrollLock;
        case AKEYCODE_NUM_LOCK: return ImGuiKey_NumLock;
        case AKEYCODE_SYSRQ: return ImGuiKey_PrintScreen;
        case AKEYCODE_BREAK: return ImGuiKey_Pause;
        case AKEYCODE_NUMPAD_0: return ImGuiKey_Keypad0;
        case AKEYCODE_NUMPAD_1: return ImGuiKey_Keypad1;
        case AKEYCODE_NUMPAD_2: return ImGuiKey_Keypad2;
        case AKEYCODE_NUMPAD_3: return ImGuiKey_Keypad3;
        case AKEYCODE_NUMPAD_4: return ImGuiKey_Keypad4;
        case AKEYCODE_NUMPAD_5: return ImGuiKey_Keypad5;
        case AKEYCODE_NUMPAD_6: return ImGuiKey_Keypad6;
        case AKEYCODE_NUMPAD_7: return ImGuiKey_Keypad7;
        case AKEYCODE_NUMPAD_8: return ImGuiKey_Keypad8;
        case AKEYCODE_NUMPAD_9: return ImGuiKey_Keypad9;
        case AKEYCODE_NUMPAD_DOT: return ImGuiKey_KeypadDecimal;
        case AKEYCODE_NUMPAD_DIVIDE: return ImGuiKey_KeypadDivide;
        case AKEYCODE_NUMPAD_MULTIPLY: return ImGuiKey_KeypadMultiply;
        case AKEYCODE_NUMPAD_SUBTRACT: return ImGuiKey_KeypadSubtract;
        case AKEYCODE_NUMPAD_ADD: return ImGuiKey_KeypadAdd;
        case AKEYCODE_NUMPAD_ENTER: return ImGuiKey_KeypadEnter;
        case AKEYCODE_NUMPAD_EQUALS: return ImGuiKey_KeypadEqual;
        case AKEYCODE_CTRL_LEFT: return ImGuiKey_LeftCtrl;
        case AKEYCODE_SHIFT_LEFT: return ImGuiKey_LeftShift;
        case AKEYCODE_ALT_LEFT: return ImGuiKey_LeftAlt;
        case AKEYCODE_META_LEFT: return ImGuiKey_LeftSuper;
        case AKEYCODE_CTRL_RIGHT: return ImGuiKey_RightCtrl;
        case AKEYCODE_SHIFT_RIGHT: return ImGuiKey_RightShift;
        case AKEYCODE_ALT_RIGHT: return ImGuiKey_RightAlt;
        case AKEYCODE_META_RIGHT: return ImGuiKey_RightSuper;
        case AKEYCODE_MENU: return ImGuiKey_Menu;
        case AKEYCODE_0: return ImGuiKey_0;
        case AKEYCODE_1: return ImGuiKey_1;
        case AKEYCODE_2: return ImGuiKey_2;
        case AKEYCODE_3: return ImGuiKey_3;
        case AKEYCODE_4: return ImGuiKey_4;
        case AKEYCODE_5: return ImGuiKey_5;
        case AKEYCODE_6: return ImGuiKey_6;
        case AKEYCODE_7: return ImGuiKey_7;
        case AKEYCODE_8: return ImGuiKey_8;
        case AKEYCODE_9: return ImGuiKey_9;
        case AKEYCODE_A: return ImGuiKey_A;
        case AKEYCODE_B: return ImGuiKey_B;
        case AKEYCODE_C: return ImGuiKey_C;
        case AKEYCODE_D: return ImGuiKey_D;
        case AKEYCODE_E: return ImGuiKey_E;
        case AKEYCODE_F: return ImGuiKey_F;
        case AKEYCODE_G: return ImGuiKey_G;
        case AKEYCODE_H: return ImGuiKey_H;
        case AKEYCODE_I: return ImGuiKey_I;
        case AKEYCODE_J: return ImGuiKey_J;
        case AKEYCODE_K: return ImGuiKey_K;
        case AKEYCODE_L: return ImGuiKey_L;
        case AKEYCODE_M: return ImGuiKey_M;
        case AKEYCODE_N: return ImGuiKey_N;
        case AKEYCODE_O: return ImGuiKey_O;
        case AKEYCODE_P: return ImGuiKey_P;
        case AKEYCODE_Q: return ImGuiKey_Q;
        case AKEYCODE_R: return ImGuiKey_R;
        case AKEYCODE_S: return ImGuiKey_S;
        case AKEYCODE_T: return ImGuiKey_T;
        case AKEYCODE_U: return ImGuiKey_U;
        case AKEYCODE_V: return ImGuiKey_V;
        case AKEYCODE_W: return ImGuiKey_W;
        case AKEYCODE_X: return ImGuiKey_X;
        case AKEYCODE_Y: return ImGuiKey_Y;
        case AKEYCODE_Z: return ImGuiKey_Z;
        case AKEYCODE_F1: return ImGuiKey_F1;
        case AKEYCODE_F2: return ImGuiKey_F2;
        case AKEYCODE_F3: return ImGuiKey_F3;
        case AKEYCODE_F4: return ImGuiKey_F4;
        case AKEYCODE_F5: return ImGuiKey_F5;
        case AKEYCODE_F6: return ImGuiKey_F6;
        case AKEYCODE_F7: return ImGuiKey_F7;
        case AKEYCODE_F8: return ImGuiKey_F8;
        case AKEYCODE_F9: return ImGuiKey_F9;
        case AKEYCODE_F10: return ImGuiKey_F10;
        case AKEYCODE_F11: return ImGuiKey_F11;
        case AKEYCODE_F12: return ImGuiKey_F12;
        default: return ImGuiKey_None;
    }
}

void initContext() {
    g_display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (g_display == EGL_NO_DISPLAY || !eglInitialize(g_display, nullptr, nullptr)) {
        LOGE("eglInitialize failed: 0x%x", eglGetError());
        return;
    }
    eglSwapInterval(g_display, 1);
    const EGLint attrs[] = {EGL_BLUE_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_RED_SIZE, 8,
                            EGL_ALPHA_SIZE, 8, EGL_DEPTH_SIZE, 24,
                            EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_NONE};
    EGLint n = 0;
    if (!eglChooseConfig(g_display, attrs, &g_config, 1, &n) || n == 0) {
        LOGE("eglChooseConfig failed: 0x%x", eglGetError());
        return;
    }
    eglGetConfigAttrib(g_display, g_config, EGL_NATIVE_VISUAL_ID, &g_format);
    const EGLint ctxAttrs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    g_context = eglCreateContext(g_display, g_config, EGL_NO_CONTEXT, ctxAttrs);
    if (g_context == EGL_NO_CONTEXT) LOGE("eglCreateContext failed: 0x%x", eglGetError());
}

void initSurface(JNIEnv* env, jobject surface) {
    if (g_window != nullptr) ANativeWindow_release(g_window);
    g_window = ANativeWindow_fromSurface(env, surface);
    if (g_window == nullptr) {
        LOGE("ANativeWindow_fromSurface returned null");
        return;
    }
    ANativeWindow_setBuffersGeometry(g_window, 0, 0, g_format);
    if (g_surface != EGL_NO_SURFACE) eglDestroySurface(g_display, g_surface);
    g_surface = eglCreateWindowSurface(g_display, g_config, g_window, nullptr);
    eglMakeCurrent(g_display, g_surface, g_surface, g_context);
}

unsigned short readU16(const unsigned char* p) {
    return (unsigned short)((p[0] << 8) | p[1]);
}

unsigned int readU32(const unsigned char* p) {
    return ((unsigned int)p[0] << 24) | ((unsigned int)p[1] << 16) |
           ((unsigned int)p[2] << 8) | p[3];
}

// True if stb_truetype can use this font without hitting its STBTT_assert(0)
// in stbtt_FindGlyphIndex: sfnt must be TrueType outlines with the tables
// stbtt_InitFont needs, and every cmap subtable must use format 0, 4, 6, 12
// or 13 (format 2 and anything else abort the atlas build in debug builds).
bool validTtfForStb(const void* data, size_t len) {
    if (data == nullptr || len < 12) return false;
    const unsigned char* d = static_cast<const unsigned char*>(data);
    unsigned int sfnt = readU32(d);
    if (sfnt != 0x00010000u && sfnt != 0x74727565u) return false; // 1.0, 'true'
    unsigned int numTables = readU16(d + 4);
    if (numTables == 0 || 12 + numTables * 16 > len) return false;
    bool haveCmap = false, haveHead = false, haveHhea = false, haveMaxp = false,
         haveHmtx = false;
    const unsigned char* cmap = nullptr;
    size_t cmapLen = 0;
    for (unsigned int i = 0; i < numTables; i++) {
        const unsigned char* rec = d + 12 + i * 16;
        unsigned int off = readU32(rec + 8);
        unsigned int tlen = readU32(rec + 12);
        if (off > len || tlen > len - off) return false;
        if (memcmp(rec, "cmap", 4) == 0) { haveCmap = true; cmap = d + off; cmapLen = tlen; }
        else if (memcmp(rec, "head", 4) == 0) haveHead = true;
        else if (memcmp(rec, "hhea", 4) == 0) haveHhea = true;
        else if (memcmp(rec, "maxp", 4) == 0) haveMaxp = true;
        else if (memcmp(rec, "hmtx", 4) == 0) haveHmtx = true;
    }
    if (!haveCmap || !haveHead || !haveHhea || !haveMaxp || !haveHmtx) return false;
    if (cmapLen < 4) return false;
    unsigned int nSub = readU16(cmap + 2);
    if (4 + nSub * 8 > cmapLen) return false;
    for (unsigned int i = 0; i < nSub; i++) {
        unsigned int off = readU32(cmap + 4 + i * 8 + 4);
        if (off + 2 > cmapLen) return false;
        unsigned int fmt = readU16(cmap + off);
        if (fmt != 0 && fmt != 4 && fmt != 6 && fmt != 12 && fmt != 13) return false;
    }
    return true;
}

unsigned char* readWholeFile(const char* path, size_t* outLen) {
    FILE* f = fopen(path, "rb");
    if (f == nullptr) return nullptr;
    fseek(f, 0, SEEK_END);
    long len = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (len <= 0) { fclose(f); return nullptr; }
    unsigned char* buf = static_cast<unsigned char*>(malloc((size_t)len));
    if (buf == nullptr) { fclose(f); return nullptr; }
    size_t got = fread(buf, 1, (size_t)len, f);
    fclose(f);
    if (got != (size_t)len) { free(buf); return nullptr; }
    *outLen = (size_t)len;
    return buf;
}

// Every font is read into memory and validated before ImGui sees it. A font
// that is missing, short-read, or has an unsupported cmap is skipped; if
// none loads, the atlas falls back to ImGui's built-in default font. Never
// hand ImGui a buffer that is freed before Build(): AddFontFromMemoryTTF
// defaults to FontDataOwnedByAtlas=true, so a freed buffer is use-after-free
// inside Build(). Either let the atlas own the buffer (do not free) or pass
// FontDataOwnedByAtlas=false (the atlas copies it, then freeing is safe).
void loadFonts(ImGuiIO& io, float fontSize, AAssetManager* mgr, bool enableDroidSans) {
    ImFontGlyphRangesBuilder builder;
    builder.AddRanges(io.Fonts->GetGlyphRangesDefault());
    builder.AddRanges(io.Fonts->GetGlyphRangesCyrillic());
    ImVector<ImWchar> ranges;
    builder.BuildRanges(&ranges);
    int loaded = 0;

    size_t robotoLen = 0;
    unsigned char* roboto = readWholeFile("/system/fonts/Roboto-Regular.ttf", &robotoLen);
    if (roboto != nullptr && validTtfForStb(roboto, robotoLen)) {
        // Atlas takes ownership of this buffer; do not free it.
        if (io.Fonts->AddFontFromMemoryTTF(roboto, (int)robotoLen, fontSize, nullptr,
                                           ranges.Data) != nullptr) {
            loaded++;
            LOGI("Roboto loaded (%zu bytes)", robotoLen);
        } else {
            LOGE("Roboto rejected by ImGui");
        }
    } else {
        LOGE("Roboto skipped: missing, short read, or unsupported cmap");
        free(roboto);
    }

    // MergeMode asserts when no font was added yet, so only try it with a
    // base font in place.
    if (loaded > 0) {
        const char* georgian[] = {"/system/fonts/NotoSansGeorgian-VF.ttf",
                                  "/system/fonts/NotoSansGeorgian-Regular.ttf",
                                  "/system/fonts/NotoSansGeorgian[wdth,wght].ttf",
                                  "/system/fonts/NotoSans-Regular.ttf"};
        for (const char* path : georgian) {
            size_t len = 0;
            unsigned char* buf = readWholeFile(path, &len);
            if (buf == nullptr || !validTtfForStb(buf, len)) {
                free(buf);
                continue;
            }
            ImFontConfig merge;
            merge.MergeMode = true;
            static const ImWchar georgianRanges[] = {0x10A0, 0x10FF, 0};
            if (io.Fonts->AddFontFromMemoryTTF(buf, (int)len, fontSize, &merge,
                                               georgianRanges) != nullptr) {
                loaded++;
                LOGI("Georgian merge font loaded: %s", path);
            } else {
                LOGE("Georgian merge font rejected by ImGui: %s", path);
            }
            // Atlas owns the buffer now; do not free it.
            break;
        }
    }

    if (enableDroidSans && mgr != nullptr) {
        AAsset* asset = AAssetManager_open(mgr, "DroidSansFallback.ttf", AASSET_MODE_BUFFER);
        if (asset != nullptr) {
            off_t len = AAsset_getLength(asset);
            unsigned char* buf = len > 0 ? static_cast<unsigned char*>(malloc((size_t)len)) : nullptr;
            size_t got = 0;
            if (buf != nullptr) {
                // AAsset_read may return short counts: loop until full.
                while (got < (size_t)len) {
                    int n = AAsset_read(asset, buf + got, (size_t)len - got);
                    if (n <= 0) break;
                    got += (size_t)n;
                }
            }
            AAsset_close(asset);
            if (buf != nullptr && got == (size_t)len && validTtfForStb(buf, got)) {
                ImFontConfig cjk;
                cjk.MergeMode = loaded > 0;
                cjk.FontDataOwnedByAtlas = false; // atlas copies it; free below is safe
                if (io.Fonts->AddFontFromMemoryTTF(buf, (int)got, fontSize, &cjk,
                        io.Fonts->GetGlyphRangesChineseSimplifiedCommon()) != nullptr) {
                    loaded++;
                    LOGI("DroidSansFallback loaded (%zu bytes)", got);
                } else {
                    LOGE("DroidSansFallback rejected by ImGui");
                }
            } else {
                LOGE("DroidSansFallback skipped: short read (%zu of %lld) or unsupported cmap",
                     got, (long long)len);
            }
            free(buf);
        } else {
            LOGE("DroidSansFallback asset not found");
        }
    }

    if (loaded == 0) {
        io.Fonts->AddFontDefault();
        LOGI("No system font usable, using ImGui default font");
    }
    io.Fonts->Build();
    LOGI("Font atlas built with %d custom font(s)", loaded);
}

const char* getClipboard(void*) {
    if (g_vm == nullptr || g_imguiClass == nullptr || g_getClipboard == nullptr) return "";
    JNIEnv* env = nullptr;
    bool attached = g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK;
    if (attached && g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return "";
    jstring s = static_cast<jstring>(env->CallStaticObjectMethod(g_imguiClass, g_getClipboard));
    static thread_local std::string out;
    if (s != nullptr) {
        const char* c = env->GetStringUTFChars(s, nullptr);
        out = c != nullptr ? c : "";
        if (c != nullptr) env->ReleaseStringUTFChars(s, c);
    } else {
        out.clear();
    }
    if (attached) g_vm->DetachCurrentThread();
    return out.c_str();
}

void setClipboard(void*, const char* text) {
    if (g_vm == nullptr || g_imguiClass == nullptr || g_setClipboard == nullptr) return;
    JNIEnv* env = nullptr;
    bool attached = g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK;
    if (attached && g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
    jstring s = env->NewStringUTF(text != nullptr ? text : "");
    env->CallStaticVoidMethod(g_imguiClass, g_setClipboard, s);
    if (attached) g_vm->DetachCurrentThread();
}

} // namespace

namespace LoaderInput {

struct Event {
    enum Kind { MousePos, MouseButton, MouseWheel, Key, Char };
    Kind kind;
    float x = 0, y = 0;
    int code = 0;
    bool down = false;
    unsigned codepoint = 0;
};

std::mutex queueMutex;
std::vector<Event> queue;
float lastX = -FLT_MAX;
float lastY = -FLT_MAX;

struct Snapshot {
    std::vector<ImVec4> rects;
    bool wantCaptureMouse = false;
    bool wantTextInput = false;
    bool mouseDown = false;
    bool mouseDownOwned = false;
};
std::mutex snapMutex;
Snapshot snapshot;
std::atomic<bool> clearTextFocus{false};

void push(Event e) {
    std::lock_guard<std::mutex> lk(queueMutex);
    if (e.kind == Event::MousePos) {
        lastX = e.x;
        lastY = e.y;
    }
    queue.push_back(e);
}

void drain() {
    std::vector<Event> events;
    {
        std::lock_guard<std::mutex> lk(queueMutex);
        events.swap(queue);
    }
    ImGuiIO& io = ImGui::GetIO();
    for (const Event& e : events) {
        switch (e.kind) {
            case Event::MousePos: io.AddMousePosEvent(e.x, e.y); break;
            case Event::MouseButton: io.AddMouseButtonEvent(e.code, e.down); break;
            case Event::MouseWheel: io.AddMouseWheelEvent(-e.x, e.y); break;
            case Event::Key: io.AddKeyEvent(keyCodeToImGuiKey(e.code), e.down); break;
            case Event::Char: io.AddInputCharacter(e.codepoint); break;
        }
    }
}

void applyPendingFocusClear() {
    if (!clearTextFocus.exchange(false)) return;
    ImGuiContext* ctx = ImGui::GetCurrentContext();
    if (ctx != nullptr && ctx->InputTextState.ID == ctx->ActiveId) ImGui::ClearActiveID();
}

void publishSnapshot() {
    ImGuiIO& io = ImGui::GetIO();
    Snapshot snap;
    snap.wantCaptureMouse = io.WantCaptureMouse;
    snap.wantTextInput = io.WantTextInput ||
        ImGui::GetCurrentContext()->WantTextInputNextFrame == 1;
    snap.mouseDown = io.MouseDown[0];
    snap.mouseDownOwned = io.MouseDownOwned[0];
    for (int i = 0; i < ImGui::GetCurrentContext()->Windows.Size; i++) {
        ImGuiWindow* w = ImGui::GetCurrentContext()->Windows[i];
        if (!w->Active || w->Hidden || (w->Flags & ImGuiWindowFlags_NoMouseInputs)) continue;
        ImRect r = w->OuterRectClipped;
        r.Expand(ImVec2(ImGui::GetStyle().TouchExtraPadding.x, ImGui::GetStyle().TouchExtraPadding.y));
        snap.rects.push_back(ImVec4(r.Min.x, r.Min.y, r.Max.x, r.Max.y));
    }
    std::lock_guard<std::mutex> lk(snapMutex);
    snapshot = snap;
}

bool wantsMouse() {
    Snapshot snap;
    float x, y;
    {
        std::lock_guard<std::mutex> lk(snapMutex);
        snap = snapshot;
    }
    {
        std::lock_guard<std::mutex> lk(queueMutex);
        x = lastX;
        y = lastY;
    }
    if (snap.wantCaptureMouse) return true;
    if (snap.mouseDown && !snap.mouseDownOwned) return false;
    for (const ImVec4& r : snap.rects) {
        if (x >= r.x && x <= r.z && y >= r.y && y <= r.w) return true;
    }
    return false;
}

bool wantsKeyboard() {
    std::lock_guard<std::mutex> lk(snapMutex);
    return snapshot.wantTextInput;
}

void reset() {
    {
        std::lock_guard<std::mutex> lk(queueMutex);
        queue.clear();
        lastX = -FLT_MAX;
        lastY = -FLT_MAX;
    }
    {
        std::lock_guard<std::mutex> lk(snapMutex);
        snapshot = Snapshot();
    }
    clearTextFocus.store(true);
    ImGui::GetIO().ClearEventsQueue();
    ImGui::GetIO().ClearInputKeys();
}

} // namespace LoaderInput

void newFrame() {
    ImGuiIO& io = ImGui::GetIO();
    int w = ANativeWindow_getWidth(g_window);
    int h = ANativeWindow_getHeight(g_window);
    io.DisplaySize = ImVec2((float)w, (float)h);
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    double now = ts.tv_sec + ts.tv_nsec / 1e9;
    io.DeltaTime = g_time > 0 ? (float)(now - g_time) : (float)(1.0 / 60.0);
    g_time = now;
}

void renderloop() {
    while (g_run.load()) {
        if (Loader::frameRateLimited) usleep(41000);
        ImGui_ImplOpenGL3_NewFrame();
        newFrame();
        LoaderInput::drain();
        ImGui::NewFrame();
        LoaderInput::applyPendingFocusClear();
        ImGui::GetStyle() = Loader::baseStyle;
        Loader::LoaderMenu();
        ImGui::Render();
        LoaderInput::publishSnapshot();
        ImGuiIO& io = ImGui::GetIO();
        glViewport(0, 0, (int)io.DisplaySize.x, (int)io.DisplaySize.y);
        glClearColor(0, 0, 0, 0);
        glClear(GL_COLOR_BUFFER_BIT);
        ImGui_ImplOpenGL3_RenderDrawData(ImGui::GetDrawData());
        eglSwapBuffers(g_display, g_surface);
    }
    LoaderInput::reset();
    eglMakeCurrent(g_display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    if (g_surface != EGL_NO_SURFACE) {
        eglDestroySurface(g_display, g_surface);
        g_surface = EGL_NO_SURFACE;
    }
}

void androidbk_init(JNIEnv* env, jobject surface, float fontSize, float scale,
                    jobject assetManager, bool enableDroidSans) {
    env->GetJavaVM(&g_vm);
    jclass cls = env->FindClass("com/zapp/app/loader/ImGUI");
    g_imguiClass = static_cast<jclass>(env->NewGlobalRef(cls));
    g_getClipboard = env->GetStaticMethodID(g_imguiClass, "getClipboard", "()Ljava/lang/String;");
    g_setClipboard = env->GetStaticMethodID(g_imguiClass, "setClipboard", "(Ljava/lang/String;)V");
    initContext();
    initSurface(env, surface);
    IMGUI_CHECKVERSION();
    ImGui::CreateContext();
    registerDragScroll(ImGui::GetCurrentContext());
    ImGuiIO& io = ImGui::GetIO();
    io.IniFilename = nullptr;
    io.BackendPlatformName = "imgui4loader";
    io.DisplayFramebufferScale = ImVec2(1, 1);
    io.GetClipboardTextFn = getClipboard;
    io.SetClipboardTextFn = setClipboard;
    AAssetManager* mgr = assetManager != nullptr ? AAssetManager_fromJava(env, assetManager) : nullptr;
    loadFonts(io, fontSize, mgr, enableDroidSans);
    ImGui::StyleColorsDark();
    ImGui_ImplOpenGL3_Init("#version 300 es");
    ImGui::GetStyle().ScaleAllSizes(scale);
    Loader::baseStyle = ImGui::GetStyle();
    g_run.store(true);
    renderloop();
}

void androidbk_resurface(JNIEnv* env, jobject surface) {
    g_run.store(true);
    initSurface(env, surface);
    eglMakeCurrent(g_display, g_surface, g_surface, g_context);
    renderloop();
}

void androidbk_shutdown() {
    g_run.store(false);
}

void androidbk_submitPosition(float x, float y) {
    LoaderInput::Event e;
    e.kind = LoaderInput::Event::MousePos;
    e.x = x;
    e.y = y;
    LoaderInput::push(e);
}

void androidbk_submitButton(int button, bool pressed) {
    LoaderInput::Event e;
    e.kind = LoaderInput::Event::MouseButton;
    e.code = button;
    e.down = pressed;
    LoaderInput::push(e);
    if (!pressed) {
        // Invalidate ImGui mouse pos but keep lastX/lastY for wantsMouse()
        // hit-testing of this same ACTION_UP.
        LoaderInput::Event pos;
        pos.kind = LoaderInput::Event::MousePos;
        pos.x = -FLT_MAX;
        pos.y = -FLT_MAX;
        std::lock_guard<std::mutex> lk(LoaderInput::queueMutex);
        LoaderInput::queue.push_back(pos);
    }
}

void androidbk_submitScroll(float x, float y) {
    LoaderInput::Event e;
    e.kind = LoaderInput::Event::MouseWheel;
    e.x = x;
    e.y = y;
    LoaderInput::push(e);
}

void androidbk_submitUnicode(unsigned int codepoint) {
    LoaderInput::Event e;
    e.kind = LoaderInput::Event::Char;
    e.codepoint = codepoint;
    LoaderInput::push(e);
}

void androidbk_submitKey(int keyCode, bool down) {
    LoaderInput::Event e;
    e.kind = LoaderInput::Event::Key;
    e.code = keyCode;
    e.down = down;
    LoaderInput::push(e);
}

void androidbk_clearTextFocus() {
    LoaderInput::clearTextFocus.store(true);
}

bool androidbk_wantsKeyboard() {
    return LoaderInput::wantsKeyboard();
}

bool androidbk_wantsMouse() {
    return LoaderInput::wantsMouse();
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_ImGUI_init(JNIEnv* env, jclass, jobject surface,
                                         jfloat fontSize, jfloat scale,
                                         jobject assets, jboolean enableDroidSans) {
    androidbk_init(env, surface, fontSize, scale, assets, enableDroidSans);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_ImGUI_resurface(JNIEnv* env, jclass, jobject surface) {
    androidbk_resurface(env, surface);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_ImGUI_shutdown(JNIEnv*, jclass) {
    androidbk_shutdown();
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_ImGUI_submitPositionEvent(JNIEnv*, jclass, jfloat x, jfloat y) {
    androidbk_submitPosition(x, y);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_ImGUI_submitButtonEvent(JNIEnv*, jclass, jint btn, jboolean pressed) {
    androidbk_submitButton(btn, pressed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_ImGUI_submitScrollEvent(JNIEnv*, jclass, jfloat x, jfloat y) {
    androidbk_submitScroll(x, y);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_ImGUI_submitUnicodeEvent(JNIEnv*, jclass, jchar codepoint) {
    androidbk_submitUnicode(codepoint);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_ImGUI_submitKeyEvent(JNIEnv*, jclass, jint key, jboolean down) {
    androidbk_submitKey(key, down);
}

extern "C" JNIEXPORT void JNICALL
Java_com_zapp_app_loader_ImGUI_clearTextFocus(JNIEnv*, jclass) {
    androidbk_clearTextFocus();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_zapp_app_loader_ImGUI_wantsKeyboard(JNIEnv*, jclass) {
    return androidbk_wantsKeyboard();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_zapp_app_loader_ImGUI_wantsMouse(JNIEnv*, jclass) {
    return androidbk_wantsMouse();
}
