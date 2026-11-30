package com.serienstream.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class SearchTest {
    private static final List<SerienStreamApi.SeriesItem> ALL = Arrays.asList(
            new SerienStreamApi.SeriesItem("Akame ga Kill!", "akame-ga-kill", "akame ga kill"),
            new SerienStreamApi.SeriesItem("High School D×D", "highschool-dxd", "high school d×d"),
            new SerienStreamApi.SeriesItem("High School Musical: Das Musical: Die Serie", "hsm", "high school musical"),
            new SerienStreamApi.SeriesItem("Marvel's Luke Cage", "marvels_luke_cage", "marvel's luke cage"),
            new SerienStreamApi.SeriesItem("Pokémon", "pokemon", "pokémon"),
            new SerienStreamApi.SeriesItem("Shingeki no Kyojin", "attack-on-titan", "attack on titan shingeki no kyojin"),
            new SerienStreamApi.SeriesItem("The Office", "the-office", "the office"),
            new SerienStreamApi.SeriesItem("Weißensee", "weissensee", "weißensee"));

    private static List<String> slugs(String q) {
        List<String> out = new ArrayList<>();
        for (SerienStreamApi.SeriesItem s : Search.filter(ALL, q)) out.add(s.slug);
        return out;
    }

    @Test public void ignoresSpacesAndPunctuation() {
        assertEquals("highschool-dxd", slugs("highschool dxd").get(0));
        assertEquals("highschool-dxd", slugs("High-School DxD").get(0));
        assertEquals("marvels_luke_cage", slugs("marvels lukecage").get(0));
    }

    @Test public void forgivesTypos() {
        assertTrue(slugs("highscool").contains("highschool-dxd")); // the one from the G4
        assertEquals("highschool-dxd", slugs("highscool dxd").get(0));
        assertTrue(slugs("akme ga kil").contains("akame-ga-kill"));
        assertEquals("highschool-dxd", slugs("highschool dxd").get(0));
    }

    @Test public void ignoresAccentsAndEszett() {
        assertEquals("pokemon", slugs("pokemon").get(0));
        assertEquals("weissensee", slugs("weissensee").get(0));
    }

    @Test public void findsAlternativeTitles() {
        assertEquals("attack-on-titan", slugs("attack on titan").get(0));
    }

    @Test public void exactBeforeTyposAndPrefixFirst() {
        assertEquals(Arrays.asList("highschool-dxd", "hsm"), slugs("high school"));
        assertEquals("the-office", slugs("office").get(0));
    }

    @Test public void shortQueriesMustMatchExactly() {
        assertEquals(Arrays.asList(), slugs("xqz"));
        assertEquals(Arrays.asList(), slugs("  "));
    }

    @Test public void typoCountIsSubstringEditDistance() {
        assertEquals(0, Search.typos("cage", "marvelslukecage", 3));
        assertEquals(1, Search.typos("highscool", "highschooldxd", 3));
        assertEquals(1, Search.typos("akmegakil", "akamegakill", 3)); // substring "akamegakil"
        assertEquals(2, Search.typos("akmegakxl", "akamegakill", 3));
        assertTrue(Search.typos("zzzzzz", "highschooldxd", 1) > 1);
    }
}
