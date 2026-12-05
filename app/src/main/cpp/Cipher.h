#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

// Mod-facing API, exported from libloader.so. Mods resolve these (and
// ImGui) via DT_NEEDED libloader.so or the loader's RTLD_GLOBAL scope.
namespace Cipher {

std::uintptr_t getLibBase();
std::uintptr_t getLibBase(const char* libName);
std::uint32_t getGameVersionCode();
std::string getConfigPath();
std::string readAsset(const std::string& path);

// Mask: 'x' (or any char except '?') = byte must match, '?' = wildcard.
// Canvas masks ("xxx???") and IDA patterns both work.
std::uintptr_t scan(const std::string& pattern, const std::string& mask);
std::uintptr_t scan(const char* libName,
                    const std::string& pattern, const std::string& mask);
std::uintptr_t scan(std::uintptr_t start, std::uintptr_t end,
                    const std::string& pattern, const std::string& mask);
std::vector<std::uintptr_t> scanAll(const std::string& pattern, const std::string& mask);
std::vector<std::uintptr_t> scanAll(const char* libName,
                                    const std::string& pattern, const std::string& mask);

// IDA pattern: "48 8B ?? 10" (hex bytes, ?? wildcard).
std::uintptr_t scanIda(const std::string& idaPattern);
std::uintptr_t scanIda(const char* libName, const std::string& idaPattern);
std::vector<std::uintptr_t> scanIdaAll(const std::string& idaPattern);

// Address helpers.
std::uintptr_t resolveSymbol(const char* libName, const char* symbol);
std::uintptr_t addressAtOffset(std::uintptr_t offset);
std::uintptr_t offsetOf(std::uintptr_t address);

// Patch backs up original bytes; restorePatch writes them back.
// patch(string) writes raw bytes; patchHex parses "FF 00 1F" hex.
bool patch(std::uintptr_t address, const std::vector<std::uint8_t>& bytes);
bool patch(std::uintptr_t address, const std::string& bytes);
bool patchHex(std::uintptr_t address, const std::string& hexBytes);
bool restorePatch(std::uintptr_t address);
bool isPatched(std::uintptr_t address);

bool hook(std::uintptr_t address, void* replacement, void** original);
bool unhook(std::uintptr_t address);
bool isHooked(std::uintptr_t address);

} // namespace Cipher
