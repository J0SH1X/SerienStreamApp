package com.serienstream.app;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.List;

public class SeriesParseTest {
    private static final String PAGE = "<ul>\n"
            + "  <li class=\"series-item\"\n      data-search=\"marvel&#039;s luke cage luke cage\">\n"
            + "      <a href=\"/serie/marvels_luke_cage\">Marvel&#039;s Luke Cage</a>\n  </li>\n"
            + "  <li class=\"series-item\" data-search=\"tom &amp; jerry\"><a href=\"/serie/tom-jerry\" title=\"x\">Tom &amp; <b>Jerry</b></a></li>\n"
            + "  <li class=\"other\"><a href=\"/serie/not-a-series\">Nope</a></li>\n"
            + "  <li class=\"series-item\"><a href=\"/serie/25%20Years%20of%20You\">25 Years\n of You</a></li>\n"
            + "</ul>";

    @Test
    public void parsesItemsEntitiesAndWhitespace() {
        List<SerienStreamApi.SeriesItem> l = SerienStreamApi.parseSeriesList(PAGE);
        assertEquals(3, l.size());
        assertEquals("marvels_luke_cage", l.get(0).slug);
        assertEquals("Marvel's Luke Cage", l.get(0).title);
        assertEquals("marvel's luke cage luke cage", l.get(0).search);
        assertEquals("Tom & Jerry", l.get(1).title);
        assertEquals("tom & jerry", l.get(1).search);
        assertEquals("25%20Years%20of%20You", l.get(2).slug);
        assertEquals("25 Years of You", l.get(2).title);
    }

    @Test
    public void fallsBackToJsoupWhenMarkupChanges() {
        String page = "<li data-x class='series-item'><a href='/serie/arrow'>Arrow</a></li>";
        List<SerienStreamApi.SeriesItem> l = SerienStreamApi.parseSeriesList(page);
        assertEquals(1, l.size());
        assertEquals("arrow", l.get(0).slug);
    }

    @Test
    public void unescapesLikeJsoup() {
        for (String in : new String[]{"plain", "Tom &amp; Jerry", "Marvel&#039;s", "&quot;x&quot;", "&#x41;&#66;",
                "caf&eacute;", "a & b", "&amp", "&#;", "&lt;b&gt;"}) {
            assertEquals(in, org.jsoup.parser.Parser.unescapeEntities(in, false), SerienStreamApi.unescape(in, false));
            assertEquals(in, org.jsoup.parser.Parser.unescapeEntities(in, true), SerienStreamApi.unescape(in, true));
        }
    }
}
