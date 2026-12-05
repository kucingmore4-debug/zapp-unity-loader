package com.zapp.app.loader.elfmod;

public class ElfFileReference implements Comparable<ElfFileReference> {
    public final ElfModMetadata modMeta;

    public ElfFileReference(ElfModMetadata meta) {
        this.modMeta = meta;
    }

    @Override
    public int compareTo(ElfFileReference other) {
        int a = modMeta.dependencies.size();
        int b = other.modMeta.dependencies.size();
        if (a != b) return Integer.compare(a, b);
        return modMeta.name.compareTo(other.modMeta.name);
    }
}
