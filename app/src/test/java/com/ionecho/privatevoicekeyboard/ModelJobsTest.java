package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ModelJobsTest {

    @Test
    public void secondDeleteOfOriginalIgnored() {
        ModelJobs.Original doc = new ModelJobs.Original("m.gguf", null, 1, true);
        assertTrue(doc.startDelete());
        // A second confirm while the first delete runs, or after it deleted the file.
        assertFalse(doc.startDelete());
        // A failed delete clears the mark: the next confirm tries again.
        doc.deleting = false;
        assertTrue(doc.startDelete());
    }

    @Test
    public void originalLineRoundTrips() {
        String uri = "content://com.android.providers.downloads.documents/document/msf%3A42";
        String line = ModelJobs.Original.line("m.gguf", 123, true, uri);
        assertArrayEquals(new String[] {"m.gguf", "123", "1", uri},
                ModelJobs.Original.fields(line));
        assertArrayEquals(new String[] {"m.gguf", "5", "0", uri},
                ModelJobs.Original.fields(ModelJobs.Original.line("m.gguf", 5, false, uri)));
    }

    @Test
    public void badOriginalLinesIgnored() {
        assertNull(ModelJobs.Original.fields(""));
        assertNull(ModelJobs.Original.fields("m.gguf\t1\t1"));
        assertNull(ModelJobs.Original.fields("m.gguf\tx\t1\tcontent://a"));
        assertNull(ModelJobs.Original.fields("m.gguf\t1\t2\tcontent://a"));
        assertNull(ModelJobs.Original.fields("\t1\t1\tcontent://a"));
        assertNull(ModelJobs.Original.fields("m.gguf\t1\t1\t"));
    }
}
