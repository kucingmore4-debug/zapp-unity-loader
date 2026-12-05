#include "Cipher.h"

#include <android/asset_manager.h>
#include <android/log.h>
#include <dlfcn.h>
#include <sys/mman.h>
#include <unistd.h>

#include <cstdio>
#include <cstring>
#include <map>
#include <mutex>

#include "Loader.h"
#include "shadowhook.h"

#define LOG_TAG "Cipher"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

bool patternMatches(const std::uint8_t* mem, const std::string& pattern,
                    const std::string& mask) {
    for (size_t i = 0; i < pattern.size(); i++) {
        if (i < mask.size() && mask[i] == '?') continue;
        if (mem[i] != static_cast<std::uint8_t>(pattern[i])) return false;
    }
    return true;
}

// Readable segments of a library from /proc/self/maps.
std::vector<std::pair<std::uintptr_t, std::uintptr_t>> libSegments(
        const char* libName) {
    std::vector<std::pair<std::uintptr_t, std::uintptr_t>> out;
    FILE* maps = fopen("/proc/self/maps", "r");
    if (!maps) return out;
    char line[1024];
    while (fgets(line, sizeof(line), maps)) {
        std::uintptr_t start = 0, end = 0;
        char perm[8] = {};
        char path[512] = {};
        if (sscanf(line, "%lx-%lx %7s %*s %*s %*s %511s",
                   &start, &end, perm, path) == 4) {
            const char* base = strrchr(path, '/');
            base = base ? base + 1 : path;
            if (strcmp(base, libName) == 0 && perm[0] == 'r') {
                out.emplace_back(start, end);
            }
        }
    }
    fclose(maps);
    return out;
}

int pageProtection(std::uintptr_t address) {
    FILE* maps = fopen("/proc/self/maps", "r");
    if (!maps) return PROT_READ | PROT_EXEC;
    char line[1024];
    int prot = PROT_READ | PROT_EXEC;
    while (fgets(line, sizeof(line), maps)) {
        std::uintptr_t start = 0, end = 0;
        char perm[8] = {};
        if (sscanf(line, "%lx-%lx %7s", &start, &end, perm) == 3 &&
            address >= start && address < end) {
            prot = 0;
            if (perm[0] == 'r') prot |= PROT_READ;
            if (perm[1] == 'w') prot |= PROT_WRITE;
            if (perm[2] == 'x') prot |= PROT_EXEC;
            break;
        }
    }
    fclose(maps);
    return prot;
}

bool writeBytes(std::uintptr_t address, const std::vector<std::uint8_t>& bytes) {
    long pageSize = sysconf(_SC_PAGESIZE);
    std::uintptr_t page = address & ~(static_cast<std::uintptr_t>(pageSize) - 1);
    size_t span = (address + bytes.size() - page + pageSize - 1) & ~(pageSize - 1);
    int oldProt = pageProtection(address);
    if (mprotect(reinterpret_cast<void*>(page), span,
                 PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        LOGE("patch: mprotect failed at %p", reinterpret_cast<void*>(address));
        return false;
    }
    memcpy(reinterpret_cast<void*>(address), bytes.data(), bytes.size());
    __builtin___clear_cache(reinterpret_cast<char*>(address),
                            reinterpret_cast<char*>(address + bytes.size()));
    mprotect(reinterpret_cast<void*>(page), span, oldProt);
    return true;
}

bool parseIda(const std::string& ida, std::string& pattern, std::string& mask) {
    pattern.clear();
    mask.clear();
    size_t i = 0;
    while (i < ida.size()) {
        while (i < ida.size() && ida[i] == ' ') i++;
        if (i >= ida.size()) break;
        size_t j = ida.find(' ', i);
        if (j == std::string::npos) j = ida.size();
        std::string tok = ida.substr(i, j - i);
        i = j;
        if (tok == "?" || tok == "??") {
            pattern.push_back('\0');
            mask.push_back('?');
        } else {
            char* end = nullptr;
            long v = strtol(tok.c_str(), &end, 16);
            if (end == tok.c_str() || *end != '\0' || v < 0 || v > 255) return false;
            pattern.push_back(static_cast<char>(v));
            mask.push_back('x');
        }
    }
    return !pattern.empty();
}

bool parseHex(const std::string& hex, std::vector<std::uint8_t>& out) {
    out.clear();
    size_t i = 0;
    while (i < hex.size()) {
        while (i < hex.size() && hex[i] == ' ') i++;
        if (i >= hex.size()) break;
        if (i + 2 > hex.size()) return false;
        char* end = nullptr;
        long v = strtol(hex.substr(i, 2).c_str(), &end, 16);
        if (end == nullptr || *end != '\0') return false;
        out.push_back(static_cast<std::uint8_t>(v));
        i += 2;
    }
    return !out.empty();
}

struct Install {
    std::vector<std::uint8_t> backup; // patch only
    void* hookStub = nullptr;          // hook only
};
std::mutex g_installMutex;
std::map<std::uintptr_t, Install> g_patches;
std::map<std::uintptr_t, Install> g_hooks;

} // namespace

namespace Cipher {

std::uintptr_t getLibBase() {
    return Loader::findLibBase(Loader::libName);
}

std::uintptr_t getLibBase(const char* libName) {
    return libName != nullptr ? Loader::findLibBase(libName) : 0;
}

std::uint32_t getGameVersionCode() {
    return Loader::gameVersionCode.load();
}

std::string getConfigPath() {
    return Loader::configsPath != nullptr ? Loader::configsPath : "";
}

std::string readAsset(const std::string& path) {
    if (Loader::gameAssetManager == nullptr) return "";
    AAsset* asset = AAssetManager_open(
            Loader::gameAssetManager, path.c_str(), AASSET_MODE_BUFFER);
    if (asset == nullptr) return "";
    off_t len = AAsset_getLength(asset);
    std::string out;
    if (len > 0) {
        out.resize(static_cast<size_t>(len));
        size_t got = 0;
        while (got < out.size()) {
            int n = AAsset_read(asset, &out[got], out.size() - got);
            if (n <= 0) break;
            got += static_cast<size_t>(n);
        }
        out.resize(got);
    }
    AAsset_close(asset);
    return out;
}

std::uintptr_t scan(std::uintptr_t start, std::uintptr_t end,
                    const std::string& pattern, const std::string& mask) {
    if (pattern.empty() || pattern.size() != mask.size() || start >= end) return 0;
    const std::uint8_t* p = reinterpret_cast<const std::uint8_t*>(start);
    const std::uint8_t* limit = reinterpret_cast<const std::uint8_t*>(end);
    for (; p + pattern.size() <= limit; p++) {
        if (patternMatches(p, pattern, mask)) {
            return reinterpret_cast<std::uintptr_t>(p);
        }
    }
    return 0;
}

std::uintptr_t scan(const char* libName,
                    const std::string& pattern, const std::string& mask) {
    if (libName == nullptr) return 0;
    for (auto& seg : libSegments(libName)) {
        std::uintptr_t hit = scan(seg.first, seg.second, pattern, mask);
        if (hit != 0) return hit;
    }
    return 0;
}

std::uintptr_t scan(const std::string& pattern, const std::string& mask) {
    return scan(Loader::libName, pattern, mask);
}

std::vector<std::uintptr_t> scanAll(const char* libName,
                                    const std::string& pattern,
                                    const std::string& mask) {
    std::vector<std::uintptr_t> hits;
    if (libName == nullptr || pattern.empty() || pattern.size() != mask.size()) {
        return hits;
    }
    for (auto& seg : libSegments(libName)) {
        std::uintptr_t cursor = seg.first;
        while (cursor < seg.second) {
            std::uintptr_t hit = scan(cursor, seg.second, pattern, mask);
            if (hit == 0) break;
            hits.push_back(hit);
            cursor = hit + 1;
        }
    }
    return hits;
}

std::vector<std::uintptr_t> scanAll(const std::string& pattern, const std::string& mask) {
    return scanAll(Loader::libName, pattern, mask);
}

std::uintptr_t scanIda(const char* libName, const std::string& idaPattern) {
    std::string pattern, mask;
    if (!parseIda(idaPattern, pattern, mask)) return 0;
    return scan(libName, pattern, mask);
}

std::uintptr_t scanIda(const std::string& idaPattern) {
    return scanIda(Loader::libName, idaPattern);
}

std::vector<std::uintptr_t> scanIdaAll(const std::string& idaPattern) {
    std::string pattern, mask;
    if (!parseIda(idaPattern, pattern, mask)) return {};
    return scanAll(pattern, mask);
}

std::uintptr_t resolveSymbol(const char* libName, const char* symbol) {
    if (libName == nullptr || symbol == nullptr) return 0;
    void* handle = dlopen(libName, RTLD_NOLOAD | RTLD_LOCAL);
    if (handle == nullptr) return 0;
    return reinterpret_cast<std::uintptr_t>(dlsym(handle, symbol));
}

std::uintptr_t addressAtOffset(std::uintptr_t offset) {
    std::uintptr_t base = getLibBase();
    return base != 0 ? base + offset : 0;
}

std::uintptr_t offsetOf(std::uintptr_t address) {
    std::uintptr_t base = getLibBase();
    return base != 0 && address >= base ? address - base : 0;
}

bool patch(std::uintptr_t address, const std::vector<std::uint8_t>& bytes) {
    if (address == 0 || bytes.empty()) return false;
    {
        std::lock_guard<std::mutex> lk(g_installMutex);
        if (g_patches.find(address) == g_patches.end()) {
            Install install;
            const std::uint8_t* src = reinterpret_cast<const std::uint8_t*>(address);
            install.backup.assign(src, src + bytes.size());
            g_patches[address] = install;
        }
    }
    if (!writeBytes(address, bytes)) {
        std::lock_guard<std::mutex> lk(g_installMutex);
        g_patches.erase(address);
        return false;
    }
    return true;
}

bool patch(std::uintptr_t address, const std::string& bytes) {
    return patch(address, std::vector<std::uint8_t>(bytes.begin(), bytes.end()));
}

bool patchHex(std::uintptr_t address, const std::string& hexBytes) {
    std::vector<std::uint8_t> bytes;
    if (!parseHex(hexBytes, bytes)) return false;
    return patch(address, bytes);
}

bool restorePatch(std::uintptr_t address) {
    std::vector<std::uint8_t> backup;
    {
        std::lock_guard<std::mutex> lk(g_installMutex);
        auto it = g_patches.find(address);
        if (it == g_patches.end()) return false;
        backup = it->second.backup;
        g_patches.erase(it);
    }
    return writeBytes(address, backup);
}

bool isPatched(std::uintptr_t address) {
    std::lock_guard<std::mutex> lk(g_installMutex);
    return g_patches.find(address) != g_patches.end();
}

bool hook(std::uintptr_t address, void* replacement, void** original) {
    if (address == 0 || replacement == nullptr) return false;
    void* stub = shadowhook_hook_func_addr(
            reinterpret_cast<void*>(address), replacement, original);
    if (stub == nullptr) {
        LOGE("hook: shadowhook failed at %p", reinterpret_cast<void*>(address));
        return false;
    }
    std::lock_guard<std::mutex> lk(g_installMutex);
    Install install;
    install.hookStub = stub;
    g_hooks[address] = install;
    return true;
}

bool unhook(std::uintptr_t address) {
    void* stub = nullptr;
    {
        std::lock_guard<std::mutex> lk(g_installMutex);
        auto it = g_hooks.find(address);
        if (it == g_hooks.end()) return false;
        stub = it->second.hookStub;
        g_hooks.erase(it);
    }
    return shadowhook_unhook(stub) == 0;
}

bool isHooked(std::uintptr_t address) {
    std::lock_guard<std::mutex> lk(g_installMutex);
    return g_hooks.find(address) != g_hooks.end();
}

} // namespace Cipher
