// r47 online: netbridge_android.h over JNI (NetBridge.java). The class is found through the game activity's class
// loader once (a thread SDL attached has only the system loader, which does not know the app's classes); every call
// then runs on whatever game thread asks (SDL_AndroidGetJNIEnv attaches it).
#include "netbridge_android.h"
#include <SDL.h>
#include <SDL_system.h>
#include <jni.h>
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <vector>

namespace netbridge {
namespace {

std::mutex g_mutex;
jclass g_class = nullptr;
jmethodID g_open, g_setTimeout, g_read, g_write, g_close, g_lastError, g_deviceId, g_deviceTicket;
bool g_tried = false;

JNIEnv* Env() { return static_cast<JNIEnv*>(SDL_AndroidGetJNIEnv()); }

bool Clear(JNIEnv* env)
{
    if (!env->ExceptionCheck()) return false;
    env->ExceptionDescribe();
    env->ExceptionClear();
    return true;
}

JNIEnv* Ready()
{
    JNIEnv* env = Env();
    if (!env) return nullptr;
    std::lock_guard l(g_mutex);
    if (g_class) return env;
    if (g_tried) return nullptr;
    g_tried = true;
    jobject activity = static_cast<jobject>(SDL_AndroidGetActivity());
    if (!activity) { std::fprintf(stderr, "[online] no activity for the network bridge\n"); return nullptr; }
    jclass activityClass = env->GetObjectClass(activity);
    jmethodID getLoader = env->GetMethodID(activityClass, "getClassLoader", "()Ljava/lang/ClassLoader;");
    jobject loader = getLoader ? env->CallObjectMethod(activity, getLoader) : nullptr;
    Clear(env);
    jclass loaderClass = loader ? env->GetObjectClass(loader) : nullptr;
    jmethodID loadClass = loaderClass ? env->GetMethodID(loaderClass, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;") : nullptr;
    jstring name = env->NewStringUTF("com.saavan.ttt2.NetBridge");
    jobject cls = loadClass ? env->CallObjectMethod(loader, loadClass, name) : nullptr;
    Clear(env);
    env->DeleteLocalRef(name);
    if (loaderClass) env->DeleteLocalRef(loaderClass);
    if (loader) env->DeleteLocalRef(loader);
    env->DeleteLocalRef(activityClass);
    env->DeleteLocalRef(activity);
    if (!cls) { std::fprintf(stderr, "[online] NetBridge class not found\n"); return nullptr; }
    jclass c = static_cast<jclass>(cls);
    g_open = env->GetStaticMethodID(c, "open", "(Ljava/lang/String;II)I");
    g_setTimeout = env->GetStaticMethodID(c, "setTimeout", "(II)Z");
    g_read = env->GetStaticMethodID(c, "read", "(I[B)I");
    g_write = env->GetStaticMethodID(c, "write", "(I[B)Z");
    g_close = env->GetStaticMethodID(c, "close", "(I)V");
    g_lastError = env->GetStaticMethodID(c, "lastError", "()Ljava/lang/String;");
    g_deviceId = env->GetStaticMethodID(c, "deviceId", "()Ljava/lang/String;");
    g_deviceTicket = env->GetStaticMethodID(c, "deviceTicket", "(Ljava/lang/String;)Ljava/lang/String;");
    if (Clear(env) || !g_open || !g_setTimeout || !g_read || !g_write || !g_close || !g_lastError || !g_deviceId || !g_deviceTicket)
    {
        std::fprintf(stderr, "[online] NetBridge methods not found\n");
        env->DeleteLocalRef(cls);
        return nullptr;
    }
    g_class = static_cast<jclass>(env->NewGlobalRef(cls));
    env->DeleteLocalRef(cls);
    return env;
}

std::string Str(JNIEnv* env, jstring s)
{
    if (!s) return {};
    const char* p = env->GetStringUTFChars(s, nullptr);
    std::string out = p ? p : "";
    if (p) env->ReleaseStringUTFChars(s, p);
    env->DeleteLocalRef(s);
    return out;
}

std::string LastError(JNIEnv* env)
{
    std::string e = Str(env, static_cast<jstring>(env->CallStaticObjectMethod(g_class, g_lastError)));
    Clear(env);
    return e;
}

} // namespace

int Open(const std::string& host, uint16_t port, int timeoutMs, std::string& error)
{
    JNIEnv* env = Ready();
    if (!env) { error = "the network bridge is not available"; return 0; }
    jstring h = env->NewStringUTF(host.c_str());
    const jint handle = env->CallStaticIntMethod(g_class, g_open, h, jint(port), jint(timeoutMs));
    env->DeleteLocalRef(h);
    if (Clear(env)) { error = "the network bridge failed"; return 0; }
    if (handle <= 0) error = LastError(env);
    return handle > 0 ? int(handle) : 0;
}

bool SetTimeout(int handle, int ms)
{
    JNIEnv* env = Ready();
    if (!env) return false;
    const jboolean ok = env->CallStaticBooleanMethod(g_class, g_setTimeout, jint(handle), jint(ms));
    return !Clear(env) && ok;
}

int Read(int handle, void* data, size_t size)
{
    JNIEnv* env = Ready();
    if (!env || !size) return -1;
    const jsize n = jsize(std::min<size_t>(size, 64 * 1024));
    jbyteArray buf = env->NewByteArray(n);
    if (!buf) { Clear(env); return -1; }
    const jint got = env->CallStaticIntMethod(g_class, g_read, jint(handle), buf);
    int result = -1;
    if (!Clear(env))
    {
        result = int(got);
        if (got > 0) env->GetByteArrayRegion(buf, 0, std::min<jint>(got, n), static_cast<jbyte*>(data));
    }
    env->DeleteLocalRef(buf);
    return result;
}

bool Write(int handle, const void* data, size_t size)
{
    JNIEnv* env = Ready();
    if (!env) return false;
    jbyteArray buf = env->NewByteArray(jsize(size));
    if (!buf) { Clear(env); return false; }
    if (size) env->SetByteArrayRegion(buf, 0, jsize(size), static_cast<const jbyte*>(data));
    const jboolean ok = env->CallStaticBooleanMethod(g_class, g_write, jint(handle), buf);
    env->DeleteLocalRef(buf);
    return !Clear(env) && ok;
}

void Close(int handle)
{
    JNIEnv* env = Ready();
    if (!env || handle <= 0) return;
    env->CallStaticVoidMethod(g_class, g_close, jint(handle));
    Clear(env);
}

uint64_t DeviceId()
{
    JNIEnv* env = Ready();
    if (!env) return 0;
    const std::string hex = Str(env, static_cast<jstring>(env->CallStaticObjectMethod(g_class, g_deviceId)));
    if (Clear(env) || hex.size() != 16)
    {
        std::fprintf(stderr, "[online] no player key on this phone: %s\n", LastError(env).c_str());
        return 0;
    }
    return std::strtoull(hex.c_str(), nullptr, 16);
}

std::string DeviceTicket(const std::string& identity)
{
    JNIEnv* env = Ready();
    if (!env) return {};
    jstring id = env->NewStringUTF(identity.c_str());
    std::string t = Str(env, static_cast<jstring>(env->CallStaticObjectMethod(g_class, g_deviceTicket, id)));
    env->DeleteLocalRef(id);
    if (Clear(env)) return {};
    if (t.empty()) std::fprintf(stderr, "[online] no signed login: %s\n", LastError(env).c_str());
    return t;
}

} // namespace netbridge
