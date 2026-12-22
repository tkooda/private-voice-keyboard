package com.ionecho.privatevoicekeyboard;

/**
 * Importing a model file, and the text of every size the app shows.
 */
final class ModelImport {

    /** 1 MB in the sizes the app shows. */
    static final long MB = 1 << 20;
    private static final long GB = 1 << 30;
    /** Free space an import keeps beyond the model file itself. */
    static final long FREE_SPACE_MARGIN = 64 * MB;
    /** The suffix of a model file while it is copied and tested. */
    static final String PART = ".part";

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

    /** The free space needed to import a file of {@code size} bytes. */
    static long spaceNeeded(long size) {
        return size + FREE_SPACE_MARGIN;
    }

    /** The percent of a copy, at most 100; -1 when the size is not known. */
    static int copyPercent(long copied, long size) {
        return size > 0 ? (int) Math.min(100, copied * 100 / size) : -1;
    }

    /**
     * Whether a copy that reached the end of its stream is whole: not empty,
     * and not shorter than the size the provider reported.
     */
    static boolean copyComplete(long copied, long size) {
        return copied > 0 && copied >= size;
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
