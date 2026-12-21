package ru.minelab.launcher.minecraft;

public enum LoaderType {
    VANILLA("Vanilla", true, false),
    FABRIC("Fabric", true, true),
    FORGE("Forge", true, true),
    FORGE_OPTIFINE("Forge + OptiFine", true, true);

    private final String title;
    private final boolean implemented;
    private final boolean supportsMods;

    LoaderType(String title, boolean implemented, boolean supportsMods) {
        this.title = title;
        this.implemented = implemented;
        this.supportsMods = supportsMods;
    }

    public boolean isImplemented() {
        return implemented;
    }

    public boolean supportsMods() {
        return supportsMods;
    }

    @Override
    public String toString() {
        return title;
    }
}
