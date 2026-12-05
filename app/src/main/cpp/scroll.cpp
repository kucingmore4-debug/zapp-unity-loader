#include "scroll.h"

#include "imgui_internal.h"

namespace {

void doScroll(ImGuiContext* ctx_, ImGuiContextHook*) {
    ImGuiContext& ctx = *ctx_;
    ImGuiWindow* window = ctx.HoveredWindow;
    if (window == nullptr || window->ScrollMax.y == 0 || ctx.HoveredId != 0) return;
    ImGuiWindow* backup = ctx.CurrentWindow;
    ctx.CurrentWindow = window;
    bool hovered = false, held = false;
    ImGui::ButtonBehavior(window->InnerClipRect, window->GetID("###loader_scroll"),
                          &hovered, &held, ImGuiButtonFlags_MouseButtonLeft);
    if (hovered && !held && ImGui::GetIO().MouseDown[0]) {
        ImGui::SetScrollY(window, window->Scroll.y - ImGui::GetIO().MouseDelta.y);
    }
    ctx.CurrentWindow = backup;
}

} // namespace

void registerDragScroll(ImGuiContext* ctx) {
    ImGuiContextHook hook;
    hook.Type = ImGuiContextHookType_EndFramePre;
    hook.Callback = doScroll;
    ImGui::AddContextHook(ctx, &hook);
}
