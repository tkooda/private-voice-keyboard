package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class ModelNameTest {

    @Test
    public void baseDropsTheGgufExtension() {
        assertEquals("parakeet-tdt-0.6b-v3-Q4_K_M", ModelName.base("parakeet-tdt-0.6b-v3-Q4_K_M.gguf"));
        assertEquals("Model", ModelName.base("Model.GGUF"));
        assertEquals("model.bin", ModelName.base("model.bin"));
        assertEquals(".gguf", ModelName.base(".gguf"));
        assertEquals("", ModelName.base(null));
    }

    @Test
    public void ggufNameWinsOverTheFileName() {
        assertEquals("Parakeet TDT 0.6B v3",
                ModelName.of("Parakeet TDT 0.6B v3", "parakeet-tdt-0.6b-v3-Q4_K_M.gguf"));
        assertEquals("Two words", ModelName.of("  Two\n words\t", "x.gguf"));
    }

    @Test
    public void emptyGgufNameFallsBackToTheFileName() {
        assertEquals("x-Q8_0", ModelName.of("", "x-Q8_0.gguf"));
        assertEquals("x-Q8_0", ModelName.of(" \n ", "x-Q8_0.gguf"));
        assertEquals("x-Q8_0", ModelName.of((String) null, "x-Q8_0.gguf"));
        assertEquals("x", ModelName.of((GgufInfo) null, "x.gguf").name);
        assertEquals("", ModelName.of((GgufInfo) null, "x.gguf").quantization);
    }

    @Test
    public void distinctNamesStayAsTheyAre() {
        List<String> rows = ModelName.rowNames(Arrays.asList("a.gguf", "b.gguf"), Arrays.asList(
                new ModelName("Parakeet TDT 0.6B v3", "Q4_K_M"),
                new ModelName("Nemotron Streaming 3.5", "Q4_K_M")));
        assertEquals(Arrays.asList("Parakeet TDT 0.6B v3", "Nemotron Streaming 3.5"), rows);
    }

    @Test
    public void sharedNamesGetTheirQuantization() {
        List<String> rows = ModelName.rowNames(
                Arrays.asList("p-Q4_K_M.gguf", "p-Q8_0.gguf", "n.gguf"), Arrays.asList(
                        new ModelName("Parakeet TDT 0.6B v3", "Q4_K_M"),
                        new ModelName("Parakeet TDT 0.6B v3", "Q8_0"),
                        new ModelName("Nemotron Streaming 3.5", "Q4_K_M")));
        assertEquals(Arrays.asList("Parakeet TDT 0.6B v3 (Q4_K_M)",
                "Parakeet TDT 0.6B v3 (Q8_0)", "Nemotron Streaming 3.5"), rows);
    }

    @Test
    public void namesStillSharedShowTheFileName() {
        List<String> rows = ModelName.rowNames(
                Arrays.asList("p-Q4_K_M.gguf", "p-Q4_K_M (1).gguf", "q.gguf"), Arrays.asList(
                        new ModelName("Parakeet", "Q4_K_M"),
                        new ModelName("Parakeet", "Q4_K_M"),
                        new ModelName("Parakeet", "")));
        assertEquals(Arrays.asList("p-Q4_K_M", "p-Q4_K_M (1)", "Parakeet"), rows);
    }

    @Test
    public void formatParsesBack() {
        ModelName m = ModelName.parse(new ModelName("Parakeet TDT 0.6B v3", "Q4_K_M").format());
        assertEquals("Parakeet TDT 0.6B v3", m.name);
        assertEquals("Q4_K_M", m.quantization);
        assertEquals("", ModelName.parse("Name").quantization);
        assertNull(ModelName.parse(""));
        assertNull(ModelName.parse(null));
    }

    @Test
    public void keptNextToTheModel() throws Exception {
        File dir = Files.createTempDirectory("names").toFile();
        File model = new File(dir, "m-Q4_K_M.gguf");
        assertEquals(new File(dir, "m-Q4_K_M.gguf.name"), ModelName.file(model));
        assertNull(ModelName.read(model));
        new ModelName("M", "Q4_K_M").write(model);
        assertEquals("M", ModelName.read(model).name);
        assertEquals("Q4_K_M", ModelName.read(model).quantization);
        ModelName.file(model).delete();
        dir.delete();
    }

    @Test
    public void duplicateDownloadSuffixIsDropped() throws Exception {
        assertEquals("x-Q8_0", ModelName.of("", "x-Q8_0(2).gguf"));
        assertEquals("x-Q8_0", ModelName.of("", "x-Q8_0 (12).gguf"));
        assertEquals("x", ModelName.of((GgufInfo) null, "x (2).gguf").name);
        assertEquals("(2)", ModelName.of("", "(2).gguf"));
        assertEquals("G (2)", ModelName.of("G (2)", "x.gguf"));
        File dir = Files.createTempDirectory("names").toFile();
        File model = new File(dir, "m(2).gguf");
        new ModelName("m(2)", "Q4_K_M").write(model);
        assertEquals("m", ModelName.read(model).name);
        ModelName.file(model).delete();
        dir.delete();
    }
}
