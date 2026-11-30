package com.serienstream.app;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Forgiving series search: spaces, punctuation, accents and case don't matter ("highschool dxd",
 * "high-school", "Highschool" all find "High School DxD"), and a typo or two still matches
 * ("highscool"). Best matches first: title starts with the query, title contains it, an
 * alternative title (data-search) contains it, then near misses by number of typos.
 */
final class Search {
    private Search() {}

    /** Lowercase letters and digits only, accents stripped: "Marvel's Luke-Cage" -> "marvelslukecage". */
    static String compact(String s) {
        if (s == null || s.isEmpty()) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD);
        StringBuilder out = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (Character.isLetterOrDigit(c)) out.append(Character.toLowerCase(c));
            else if (c == 'ß') out.append("ss");
            else if (c == '×') out.append('x'); // "High School D×D"
        }
        return out.toString();
    }

    /** How many typos (insert, delete, replace) a query of this length may have. */
    static int allowedTypos(int length) {
        return length < 5 ? 0 : length < 9 ? 1 : length < 13 ? 2 : 3;
    }

    /**
     * Fewest edits that turn the query into some substring of the text (Myers' bit-parallel
     * algorithm, query of up to 64 chars). Returns more than max as soon as it can't get better.
     */
    static int typos(String query, String text, int max) {
        int m = query.length();
        if (m == 0) return 0;
        if (m > 64) return text.contains(query) ? 0 : max + 1;
        // match masks for the query's characters; ASCII by table, anything else by scan
        long[] ascii = new long[128];
        for (int i = 0; i < m; i++) {
            char c = query.charAt(i);
            if (c < 128) ascii[c] |= 1L << i;
        }
        long last = 1L << (m - 1);
        long pv = m == 64 ? -1L : (1L << m) - 1, mv = 0;
        int score = m, best = m;
        for (int j = 0; j < text.length(); j++) {
            char c = text.charAt(j);
            long eq;
            if (c < 128) eq = ascii[c];
            else {
                eq = 0;
                for (int i = 0; i < m; i++) if (query.charAt(i) == c) eq |= 1L << i;
            }
            long xv = eq | mv;
            long xh = (((eq & pv) + pv) ^ pv) | eq;
            long ph = mv | ~(xh | pv);
            long mh = pv & xh;
            if ((ph & last) != 0) score++;
            else if ((mh & last) != 0) score--;
            ph <<= 1; // searching: a match may start anywhere in the text, so no carry in
            mh <<= 1;
            pv = mh | ~(xv | ph);
            mv = ph & xv;
            if (score < best) {
                best = score;
                if (best == 0) return 0;
            }
        }
        return best;
    }

    /** Lower is better, -1 for no match. */
    static int score(SerienStreamApi.SeriesItem s, String q) {
        String title = s.compactTitle(), alt = s.compactSearch();
        if (title.startsWith(q)) return 0;
        if (title.contains(q)) return 1;
        if (alt.contains(q)) return 2;
        int max = allowedTypos(q.length());
        if (max == 0) return -1;
        int t = typos(q, title, max);
        if (t <= max) {
            // a near miss at the start of the title ("one pice" -> One Piece) beats one in the middle
            boolean atStart = typos(q, title.substring(0, Math.min(title.length(), q.length() + max)), max) == t;
            return 10 + 3 * t + (atStart ? 0 : 1);
        }
        int a = typos(q, alt, max);
        return a <= max ? 12 + 3 * a : -1;
    }

    /** The matching series, best first; equally good ones keep their (alphabetical) order. */
    static List<SerienStreamApi.SeriesItem> filter(List<SerienStreamApi.SeriesItem> all, String query) {
        String q = compact(query);
        List<SerienStreamApi.SeriesItem> out = new ArrayList<>();
        if (q.isEmpty()) return out;
        List<long[]> hits = new ArrayList<>(); // {score, index}
        for (int i = 0; i < all.size(); i++) {
            int sc = score(all.get(i), q);
            if (sc >= 0) hits.add(new long[]{sc, i});
        }
        Collections.sort(hits, (a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
        for (long[] h : hits) out.add(all.get((int) h[1]));
        return out;
    }
}
