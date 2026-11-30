package com.serienstream.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class SeriesListTest {
    private static SerienStreamApi.SeriesItem s(String title, String slug) {
        return new SerienStreamApi.SeriesItem(title, slug, title.toLowerCase());
    }

    @Test
    public void acceptsEverySlugTheSiteMakes() {
        for (String slug : new String[]{"the-flash", "marvels_luke_cage", "macgyver_2016",
                "ghost-in-the-shell-sac_2045", "25%20Years%20of%20You", "mr.-robot"}) {
            assertTrue(slug, SerienStreamApi.isValidSlug(slug));
        }
    }

    @Test
    public void rejectsPathsAndJunk() {
        for (String slug : new String[]{null, "", "..", "a/../b", "a/b", "a b", "a?x=1", "a#b"}) {
            assertFalse(String.valueOf(slug), SerienStreamApi.isValidSlug(slug));
        }
    }

    @Test
    public void sameSeriesComparesContentAndOrder() {
        List<SerienStreamApi.SeriesItem> a = Arrays.asList(s("Arrow", "arrow"), s("Bones", "bones"));
        assertTrue(SerienStreamApi.sameSeries(a, Arrays.asList(s("Arrow", "arrow"), s("Bones", "bones"))));
        assertFalse(SerienStreamApi.sameSeries(a, Arrays.asList(s("Arrow", "arrow"))));
        assertFalse(SerienStreamApi.sameSeries(a, Arrays.asList(s("Arrow", "arrow"), s("Bones!", "bones"))));
        assertFalse(SerienStreamApi.sameSeries(a, Arrays.asList(s("Bones", "bones"), s("Arrow", "arrow"))));
    }
}
