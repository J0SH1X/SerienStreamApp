package com.serienstream.app;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;

import org.junit.Test;

public class DownloadsTest {
    @Test public void folderStructureAndName() {
        assertEquals("SerienStream/Breaking-Bad/Season-01/Breaking-BadS01E02-Die-Katze-ist-im-Sack.mp4",
                Downloads.relativePath("Breaking Bad", 1, 2, "Die Katze ist im Sack", "mp4"));
        assertEquals("SerienStream/Dark/Specials/DarkS00E01.ts", Downloads.relativePath("Dark", 0, 1, "", "ts"));
    }

    @Test public void namesCannotLeaveTheirFolder() {
        String p = Downloads.relativePath("../../etc", 1, 1, "a/b\\c: d?", "mp4");
        assertEquals(4, p.split("/").length);
        assertFalse(p.contains("/.."));
        assertFalse(p.matches(".*[\\\\:?].*"));
        assertTrue(Downloads.relativePath("..", 1, 1, "", "mp4").startsWith("SerienStream/Unknown/"));
    }

    @Test public void noSpaces() {
        assertEquals("Law-Order-SVU", Downloads.clean("  Law\u00A0Order  -  SVU ", 80));
        assertFalse(Downloads.relativePath("The Flash", 3, 16, "Alles : oder   Nichts", "mp4").contains(" "));
    }

    @Test public void longNamesFitTheFilesystem() {
        String name = Downloads.clean(new String(new char[300]).replace('\0', 'ü'), 100);
        assertTrue(name.getBytes(StandardCharsets.UTF_8).length <= 100);
    }

    @Test public void extension() {
        assertEquals("mkv", Downloads.extensionOf("https://cdn/x.MKV?t=1"));
        assertEquals("mp4", Downloads.extensionOf("https://cdn/get?id=1"));
    }
}
