package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class ModelStoreTest {

    @Test
    public void modelLeftKeepsTheTypedLanguageOfTheEngine() {
        // The former Translate to English switch wrote "1".
        assertEquals("en", ModelStore.translateToKeep("a.gguf", "b.gguf", "1", false, true));
        assertEquals("de", ModelStore.translateToKeep("a.gguf", "b.gguf", "de", false, true));
        // Also when the selection is cleared.
        assertEquals("en", ModelStore.translateToKeep("a.gguf", null, "1", false, true));
        assertEquals("en", ModelStore.translateToKeep("a.gguf", "", "1", false, true));
    }

    @Test
    public void nothingToKeep() {
        // Its own typed language stays.
        assertNull(ModelStore.translateToKeep("a.gguf", "b.gguf", "1", true, true));
        // The engine has none.
        assertNull(ModelStore.translateToKeep("a.gguf", "b.gguf", "", false, true));
        // No model was selected, or the same one is selected again.
        assertNull(ModelStore.translateToKeep("", "b.gguf", "1", false, false));
        assertNull(ModelStore.translateToKeep("a.gguf", "a.gguf", "1", false, true));
        // A deleted model gets no file.
        assertNull(ModelStore.translateToKeep("a.gguf", null, "1", false, false));
    }
}
