package com.zapp.app.loader;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ElfLoader {
    private static final String TAG = "ElfLoader";

    private final Set<String> loadedPaths = new HashSet<>();
    private final Set<String> loadingPaths = new HashSet<>();
    private final Set<String> mappedPaths = new HashSet<>();
    private final Set<String> mappedNames = new HashSet<>();
    private final List<Map<String, File>> dirCache = new ArrayList<>();

    public ElfLoader(String libraryPaths) throws IOException {
        this(libraryPaths, new FileReader("/proc/self/maps"));
    }

    protected ElfLoader(String libraryPaths, java.io.Reader processMaps) throws IOException {
        try (BufferedReader maps = new BufferedReader(processMaps)) {
            for (String path : libraryPaths.split(File.pathSeparator)) {
                Map<String, File> cache = new LinkedHashMap<>();
                File dir = new File(path);
                File[] files = dir.listFiles(File::isFile);
                if (files == null) {
                    Log.e(TAG, "SEARCH_PATH_UNAVAILABLE: " + path);
                    throw new IOException("Cannot list directory: " + path);
                }
                for (File f : files) cache.put(f.getName(), f);
                dirCache.add(cache);
            }
            String line;
            while ((line = maps.readLine()) != null) {
                String[] fields = line.trim().split("\\s+", 6);
                if (fields.length == 6 && fields[5].endsWith(".so")) {
                    File library = new File(fields[5]);
                    mappedPaths.add(library.getCanonicalPath());
                    mappedNames.add(library.getName());
                }
            }
        }
    }

    
    private static final java.util.Set<String> UNITY_BOOTSTRAP_LIBS =
            new HashSet<>(java.util.Arrays.asList(
                    "libmain.so", "libunity.so", "libil2cpp.so"));

    public void loadLib(String name) throws IOException {
        File library = getLibrary(name);
        if (library == null) {
            Log.e(TAG, "LIB_NOT_IN_SEARCH_PATHS: " + name);
            throw new IOException("Library not found: " + name);
        }
        loadLib(library);
    }

    public void loadLib(File library) throws IOException {
        File resolved = library.getCanonicalFile();
        if (!resolved.isFile()) throw new IOException("Library not found: " + resolved);
        String path = resolved.getPath();
        if (loadedPaths.contains(path) || isMappedLibrary(resolved)) return;
        if (UNITY_BOOTSTRAP_LIBS.contains(resolved.getName())) {
            Log.i(TAG, "Unity loads " + resolved.getName() + " itself, skipping");
            loadedPaths.add(path);
            return;
        }
        if (!loadingPaths.add(path)) {
            throw new IOException("Circular library dependency: " + resolved.getName());
        }
        try {
            for (String needed : readDependencies(resolved)) {
                File dependency = getLibrary(needed);
                if (mappedNames.contains(needed) && (dependency == null || !isModLibrary(dependency))) {
                    continue;
                }
                if (dependency == null) {
                    Log.d(TAG, "DEPENDENCY_DEFERRED_TO_LINKER: " + needed + " from " + path);
                } else {
                    loadLib(dependency);
                }
            }
            Log.i(TAG, "Loading library " + path);
            loadNative(path, resolved.getName());
            loadedPaths.add(path);
        } finally {
            loadingPaths.remove(path);
        }
    }

    protected List<String> readDependencies(File library) throws IOException {
        return ElfDependencyReader.readNeededLibraries(library);
    }

    protected boolean isModLibrary(File library) throws IOException {
        return false;
    }

    protected boolean isMappedLibrary(File library) throws IOException {
        return mappedPaths.contains(library.getCanonicalPath());
    }

    public void loadNative(String absolutePath, String name) {
        System.load(absolutePath);
    }

    public File getLibrary(String libName) {
        for (Map<String, File> cache : dirCache) {
            if (cache.containsKey(libName)) return cache.get(libName);
        }
        return null;
    }

    
    static final class ElfDependencyReader {
        static List<String> readNeededLibraries(File file) throws IOException {
            List<String> needed = new ArrayList<>();
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                byte[] ident = new byte[16];
                raf.readFully(ident);
                if (ident[0] != 0x7F || ident[1] != 'E' || ident[2] != 'L' || ident[3] != 'F') {
                    throw new IOException("Not an ELF file: " + file);
                }
                if (ident[4] != 2) { // ELFCLASS64
                    throw new IOException("Only ELF64 supported (arm64): " + file);
                }
                raf.seek(0x20);
                long phoff = readU64LE(raf);
                raf.seek(0x36);
                int phentsize = readU16LE(raf);
                int phnum = readU16LE(raf);

                List<long[]> loadSegments = new ArrayList<>(); // {offset, vaddr, filesz}
                long dynamicOff = -1;
                long dynamicSize = -1;
                for (int i = 0; i < phnum; i++) {
                    long entry = phoff + (long) i * phentsize;
                    raf.seek(entry);
                    long pType = readU32LE(raf);
                    if (pType == 1) { // PT_LOAD
                        raf.seek(entry + 8);
                        long pOffset = readU64LE(raf);
                        long pVaddr = readU64LE(raf);
                        raf.seek(entry + 32);
                        long pFilesz = readU64LE(raf);
                        loadSegments.add(new long[]{pOffset, pVaddr, pFilesz});
                    } else if (pType == 2) { // PT_DYNAMIC
                        raf.seek(entry + 8);
                        dynamicOff = readU64LE(raf);
                        dynamicSize = readU64LE(raf);
                    }
                }
                if (dynamicOff < 0) return needed;

                long strtabVaddr = -1;
                List<Long> neededOffsets = new ArrayList<>();
                long entries = dynamicSize / 16;
                for (long i = 0; i < entries; i++) {
                    raf.seek(dynamicOff + i * 16);
                    long tag = readU64LE(raf);
                    long val = readU64LE(raf);
                    if (tag == 0) break;                  // DT_NULL
                    if (tag == 1) neededOffsets.add(val); // DT_NEEDED (offset ke strtab)
                    if (tag == 5) strtabVaddr = val;      // DT_STRTAB (virtual address)
                }
                if (strtabVaddr < 0) return needed;
                long strtabOff = vaddrToOffset(loadSegments, strtabVaddr);
                if (strtabOff < 0) return needed;
                for (long off : neededOffsets) {
                    raf.seek(strtabOff + off);
                    needed.add(readCString(raf));
                }
            }
            return needed;
        }

        private static long vaddrToOffset(List<long[]> segments, long vaddr) {
            for (long[] seg : segments) {
                if (vaddr >= seg[1] && vaddr < seg[1] + seg[2]) {
                    return seg[0] + (vaddr - seg[1]);
                }
            }
            return -1;
        }

        private static String readCString(RandomAccessFile raf) throws IOException {
            StringBuilder sb = new StringBuilder();
            int b;
            while ((b = raf.read()) > 0) sb.append((char) b);
            return sb.toString();
        }

        private static int readU16LE(RandomAccessFile raf) throws IOException {
            int lo = raf.read();
            int hi = raf.read();
            return lo | (hi << 8);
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
}
