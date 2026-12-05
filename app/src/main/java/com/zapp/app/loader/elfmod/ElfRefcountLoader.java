package com.zapp.app.loader.elfmod;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.zapp.app.loader.ElfLoader;
import com.zapp.app.loader.LibrarySelectorListener;

public class ElfRefcountLoader extends ElfLoader {
    private static final String TAG = "ElfRefcountLoader";

    private final List<ElfFileReference> elfFileReferences = new ArrayList<>();
    private final Map<String, ElfModMetadata> metadataByName = new HashMap<>();
    private final Map<String, File> filesByName = new HashMap<>();
    private final File modsFolder;
    private final java.util.Set<String> disabledNames = new java.util.HashSet<>();
    private final List<String> loadFailures = new ArrayList<>();

    // Per-mod failures from load(): one bad mod no longer blocks the rest.
    public List<String> getLoadFailures() {
        return loadFailures;
    }

    public ElfRefcountLoader(String defaultPaths, File modsFolder) throws IOException {
        this(preparePaths(defaultPaths, modsFolder), modsFolder, new FileReader("/proc/self/maps"));
    }

    ElfRefcountLoader(String preparedPaths, File modsFolder, Reader processMaps) throws IOException {
        super(preparedPaths, processMaps);
        this.modsFolder = modsFolder.getCanonicalFile();
    }

    static String preparePaths(String defaultPaths, File modsFolder) throws IOException {
        if (!modsFolder.isDirectory() && !modsFolder.mkdirs()) {
            throw new IOException("Cannot create mod directory: " + modsFolder);
        }
        return defaultPaths + File.pathSeparator + modsFolder.getAbsolutePath();
    }

    public void setDisabled(java.util.Set<String> names) {
        disabledNames.clear();
        if (names != null) disabledNames.addAll(names);
    }

    public void load() throws Exception {
        File[] modFiles = modsFolder.listFiles(
                f -> f.isFile() && f.getName().endsWith(".so"));
        if (modFiles == null) throw new IOException("Cannot list mods folder: " + modsFolder);
        java.util.Arrays.sort(modFiles, java.util.Comparator.comparing(File::getName));
        for (File f : modFiles) {
            if (new File(f.getPath() + "_invalid.txt").exists()) {
                Log.i(TAG, "Skipping disabled mod: " + f.getName());
                continue;
            }
            if (disabledNames.contains(f.getName())) {
                Log.i(TAG, "Skipping disabled mod: " + f.getName());
                continue;
            }
            try {
                addElf(f);
            } catch (Throwable e) {
                loadFailures.add(f.getName() + ": " + e.getMessage());
                Log.e(TAG, "Mod metadata failed: " + f.getName(), e);
            }
        }
        scanDeps();
        for (ElfFileReference ref : elfFileReferences) {
            try {
                loadLib(filesByName.get(ref.modMeta.name));
            } catch (Throwable e) {
                loadFailures.add(ref.modMeta.name + ": " + e.getMessage());
                Log.e(TAG, "Mod load failed: " + ref.modMeta.name, e);
            }
        }
    }

    // Drops mods whose dependencies are missing/incompatible (recorded in
    // loadFailures), then topo-sorts the rest so dependencies load first.
    private void scanDeps() {
        boolean dropped = true;
        while (dropped) {
            dropped = false;
            for (ElfFileReference ref : new ArrayList<>(elfFileReferences)) {
                String problem = dependencyProblem(ref);
                if (problem != null) {
                    loadFailures.add(ref.modMeta.name + ": " + problem);
                    Log.e(TAG, "Mod dropped: " + ref.modMeta.name + ": " + problem);
                    elfFileReferences.remove(ref);
                    metadataByName.remove(ref.modMeta.name);
                    filesByName.remove(ref.modMeta.name);
                    dropped = true;
                }
            }
        }
        List<ElfFileReference> sorted = new ArrayList<>();
        List<ElfFileReference> remaining = new ArrayList<>(elfFileReferences);
        while (!remaining.isEmpty()) {
            boolean progress = false;
            for (int i = 0; i < remaining.size(); i++) {
                ElfFileReference ref = remaining.get(i);
                if (dependenciesSatisfied(ref, sorted)) {
                    sorted.add(ref);
                    remaining.remove(i);
                    progress = true;
                    break;
                }
            }
            if (!progress) {
                for (ElfFileReference ref : remaining) {
                    loadFailures.add(ref.modMeta.name
                            + ": circular mod dependency");
                    metadataByName.remove(ref.modMeta.name);
                    filesByName.remove(ref.modMeta.name);
                }
                break;
            }
        }
        elfFileReferences.clear();
        elfFileReferences.addAll(sorted);
    }

    private String dependencyProblem(ElfFileReference ref) {
        for (ElfModMetadata.Dependency dep : ref.modMeta.dependencies) {
            ElfModMetadata target = metadataByName.get(dep.name);
            if (target == null) {
                return "dependency " + dep.name + " is missing or disabled";
            }
            // Canvas rule: major must match, minor must be >= requested.
            if (dep.hasVersion && (target.majorVersion != dep.majorVersion
                    || target.minorVersion < dep.minorVersion)) {
                return "dependency " + dep.name + " version "
                        + target.getVersionString() + " does not satisfy "
                        + dep.majorVersion + "." + dep.minorVersion + ".x";
            }
        }
        return null;
    }

    private boolean dependenciesSatisfied(ElfFileReference ref, List<ElfFileReference> sorted) {
        for (ElfModMetadata.Dependency dep : ref.modMeta.dependencies) {
            boolean found = false;
            for (ElfFileReference s : sorted) {
                if (s.modMeta.name.equals(dep.name)) { found = true; break; }
            }
            if (!found) return false;
        }
        return true;
    }

    @Override
    public File getLibrary(String name) {
        File mod = filesByName.get(name);
        return mod != null ? mod : super.getLibrary(name);
    }

    @Override
    protected boolean isModLibrary(File library) throws IOException {
        return modsFolder.equals(library.getCanonicalFile().getParentFile());
    }

    @Override
    protected boolean isMappedLibrary(File library) throws IOException {
        return !isModLibrary(library) && super.isMappedLibrary(library);
    }

    @Override
    public void loadNative(String absolutePath, String name) {
        if (modsFolder.equals(new File(absolutePath).getParentFile())) {
            ElfModMetadata metadata = metadataByName.get(name);
            if (metadata == null) {
                for (ElfModMetadata m : metadataByName.values()) {
                    if (m.modFile != null && name.equals(m.modFile.getName())) {
                        metadata = m;
                        break;
                    }
                }
            }
            if (metadata == null) {
                throw new IllegalStateException("No saved metadata for mod library " + name);
            }
            LibrarySelectorListener.onModLibrary(
                    absolutePath,
                    metadata.displaysUI,
                    Optional.ofNullable(metadata.displayName).orElse(metadata.name),
                    Optional.ofNullable(metadata.author).orElse(""),
                    Optional.ofNullable(metadata.description).orElse(""),
                    metadata.getVersionString(),
                    metadata.selfManagedUI);
        } else {
            super.loadNative(absolutePath, name);
        }
    }

    public void addElf(File file) throws Exception {
        ElfModMetadata metadata = loadMetadata(file);
        if (metadataByName.containsKey(metadata.name)) {
            throw new IOException("duplicate mod name " + metadata.name
                    + " (" + file.getName() + ")");
        }
        elfFileReferences.add(new ElfFileReference(metadata));
        metadataByName.put(metadata.name, metadata);
        // Keyed by metadata name and file name: DT_NEEDED uses the file
        // name, .config dependencies use the metadata name.
        filesByName.put(metadata.name, file);
        filesByName.put(file.getName(), file);
    }

    public List<ElfModMetadata> getAllMetadata() {
        List<ElfModMetadata> out = new ArrayList<>();
        for (ElfFileReference ref : elfFileReferences) out.add(ref.modMeta);
        return out;
    }

    
    public static ElfModMetadata loadMetadata(File file) throws Exception {
        ElfModMetadata meta = new ElfModMetadata();
        meta.modFile = file;
        meta.name = file.getName();
        meta.displayName = file.getName();
        meta.displaysUI = true;

        byte[] config = readSectionBytes(file, ".config");
        if (config == null) {
            meta.modIsValid = true;
            return meta;
        }
        JSONObject json = new JSONObject(new String(config, StandardCharsets.UTF_8));
        meta.name = json.optString("name", file.getName());
        meta.displayName = json.optString("displayName", meta.name);
        meta.author = json.optString("author", "");
        meta.description = json.optString("description", "");
        meta.majorVersion = json.optInt("majorVersion", 1);
        meta.minorVersion = json.optInt("minorVersion", 0);
        meta.patchVersion = json.optInt("patchVersion", 0);
        // Canvas default: no UI unless .config says displaysUI.
        meta.displaysUI = json.optBoolean("displaysUI", false);
        meta.selfManagedUI = json.optBoolean("selfManagedUI", false);
        meta.githubReleasesUrl = json.optString("githubReleasesUrl", "");
        JSONArray deps = json.optJSONArray("dependencies");
        if (deps != null) {
            for (int i = 0; i < deps.length(); i++) {
                ElfModMetadata.Dependency dep = new ElfModMetadata.Dependency();
                Object entry = deps.get(i);
                if (entry instanceof JSONObject) {
                    JSONObject o = (JSONObject) entry;
                    dep.name = o.getString("name");
                    dep.author = o.optString("author", "");
                    dep.description = o.optString("description", "");
                    dep.majorVersion = o.optInt("majorVersion", 0);
                    dep.minorVersion = o.optInt("minorVersion", 0);
                    dep.patchVersion = o.optInt("patchVersion", 0);
                    dep.hasVersion = o.has("majorVersion");
                } else {
                    dep.name = deps.getString(i);
                }
                meta.dependencies.add(dep);
            }
        }
        meta.modIsValid = true;
        return meta;
    }

    
    private static byte[] readSectionBytes(File file, String wantedName) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] ident = new byte[16];
            raf.readFully(ident);
            if (ident[0] != 0x7F || ident[1] != 'E' || ident[2] != 'L' || ident[3] != 'F' || ident[4] != 2) {
                return null; // Bukan ELF64.
            }
            raf.seek(0x28);
            long shoff = readU64LE(raf);
            raf.seek(0x3A);
            int shentsize = readU16LE(raf);
            int shnum = readU16LE(raf);
            int shstrndx = readU16LE(raf);
            if (shoff == 0 || shnum == 0) return null;

            long shstrOff = sectionOffset(raf, shoff, shentsize, shstrndx);
            long shstrSize = sectionSize(raf, shoff, shentsize, shstrndx);
            if (shstrOff < 0) return null;

            for (int i = 0; i < shnum; i++) {
                long shNameOff = sectionNameOffset(raf, shoff, shentsize, i);
                String name = readStringAt(raf, shstrOff, shstrSize, shNameOff);
                if (wantedName.equals(name)) {
                    long off = sectionOffset(raf, shoff, shentsize, i);
                    long size = sectionSize(raf, shoff, shentsize, i);
                    if (off < 0 || size <= 0 || size > 1_000_000) return null;
                    byte[] data = new byte[(int) size];
                    raf.seek(off);
                    raf.readFully(data);
                    return data;
                }
            }
        }
        return null;
    }

    private static long sectionNameOffset(RandomAccessFile raf, long shoff, int shentsize, int i) throws IOException {
        raf.seek(shoff + (long) i * shentsize);
        return readU32LE(raf);
    }

    private static long sectionOffset(RandomAccessFile raf, long shoff, int shentsize, int i) throws IOException {
        raf.seek(shoff + (long) i * shentsize + 24);
        return readU64LE(raf);
    }

    private static long sectionSize(RandomAccessFile raf, long shoff, int shentsize, int i) throws IOException {
        raf.seek(shoff + (long) i * shentsize + 32);
        return readU64LE(raf);
    }

    private static String readStringAt(RandomAccessFile raf, long base, long size, long off) throws IOException {
        if (off < 0 || off >= size) return "";
        raf.seek(base + off);
        StringBuilder sb = new StringBuilder();
        int b;
        while (sb.length() < size - off && (b = raf.read()) > 0) sb.append((char) b);
        return sb.toString();
    }

    private static int readU16LE(RandomAccessFile raf) throws IOException {
        return raf.read() | (raf.read() << 8);
    }

    private static long readU32LE(RandomAccessFile raf) throws IOException {
        long v = 0;
        for (int i = 0; i < 4; i++) v |= ((long) raf.read()) << (8 * i);
        return v;
    }

    private static long readU64LE(RandomAccessFile raf) throws IOException {
        long v = 0;
        for (int i = 0; i < 8; i++) v |= ((long) raf.read()) << (8 * i);
        return v;
    }
}
