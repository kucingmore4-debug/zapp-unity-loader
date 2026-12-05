package com.zapp.app.loader.elfmod;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class ElfModMetadata {
    public static class Dependency {
        public String name;
        public String author = "";
        public String description = "";
        public int majorVersion;
        public int minorVersion;
        public int patchVersion;
        // True when the .config entry carried a version (Canvas object
        // form); plain string entries accept any version.
        public boolean hasVersion;
    }

    public File modFile;
    public boolean modIsValid = false;
    public String invalidReason = "";

    public String name;
    public String displayName;
    public String author;
    public String description;
    public String githubReleasesUrl = "";

    public int majorVersion;
    public int minorVersion;
    public int patchVersion;

    public List<Dependency> dependencies = new ArrayList<>();

    public boolean displaysUI;
    public boolean selfManagedUI;

    public String getVersionString() {
        return majorVersion + "." + minorVersion + "." + patchVersion;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        ElfModMetadata m = (ElfModMetadata) o;
        return modIsValid == m.modIsValid && Objects.equals(name, m.name);
    }

    @Override
    public int hashCode() {
        return Objects.hash(modIsValid, name);
    }
}
