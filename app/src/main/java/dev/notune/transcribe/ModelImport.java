package dev.notune.transcribe;

/**
 * Importing a model file, and the text of every size the app shows.
 */
final class ModelImport {

    /** 1 MB in the sizes the app shows. */
    static final long MB = 1 << 20;
    private static final long GB = 1 << 30;

    private ModelImport() {}

    /**
     * The file name to store a picked document under: the last path segment
     * of its display name. Null ("not a model file") when that is not a
     * .gguf name, has an empty stem, or holds a backslash, ".." or a control
     * character.
     */
    static String fileName(String displayName) {
        if (displayName == null) return null;
        String name = displayName.substring(displayName.lastIndexOf('/') + 1);
        if (!ModelStore.isGguf(name) || name.length() == ".gguf".length()
                || name.indexOf('\\') >= 0 || name.contains("..")) {
            return null;
        }
        for (int i = 0; i < name.length(); i++) {
            if (Character.isISOControl(name.charAt(i))) return null;
        }
        return name;
    }

    /**
     * The text of a size in bytes, in binary units: whole MB below 1 GB
     * ("473 MB"), else GB with one decimal unless whole ("1.2 GB", "2 GB").
     * The row sizes, the delete dialog, the import errors and the Memory line
     * of a model test all use it.
     */
    static String sizeText(long bytes) {
        long mb = Math.round((double) bytes / MB);
        if (mb < 1024) return String.format("%d MB", mb);
        long tenths = Math.round(bytes * 10.0 / GB);
        return (tenths % 10 == 0 ? String.format("%d", tenths / 10)
                : String.format("%.1f", tenths / 10.0)) + " GB";
    }
}
