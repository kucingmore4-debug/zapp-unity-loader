#pragma once

#include <EGL/egl.h>
#include <jni.h>

void androidbk_init(JNIEnv* env, jobject surface, float fontSize, float scale,
                    jobject assetManager, bool enableDroidSans);
void androidbk_resurface(JNIEnv* env, jobject surface);
void androidbk_shutdown();
void androidbk_submitPosition(float x, float y);
void androidbk_submitButton(int button, bool pressed);
void androidbk_submitScroll(float x, float y);
void androidbk_submitUnicode(unsigned int codepoint);
void androidbk_submitKey(int keyCode, bool down);
void androidbk_clearTextFocus();
bool androidbk_wantsKeyboard();
bool androidbk_wantsMouse();
