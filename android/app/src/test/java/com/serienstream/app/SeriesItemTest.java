package com.serienstream.app;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SeriesItemTest {
    @Test
    public void groupsByFirstLetterIgnoringAccents() {
        assertEquals('A', new SerienStreamApi.SeriesItem("Ärzte", "aerzte", "").group);
        assertEquals('T', new SerienStreamApi.SeriesItem("The Flash", "the-flash", "").group);
    }

    @Test
    public void nonLettersGoToHashGroup() {
        assertEquals('#', new SerienStreamApi.SeriesItem("07-Ghost", "07-ghost", "").group);
        assertEquals('#', new SerienStreamApi.SeriesItem("#blackAF", "blackaf", "").group);
    }
}
