package com.serienstream.app;

import static org.junit.Assert.*;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import okhttp3.Dns;

import org.junit.Test;

public class DohTest {
    private static List<InetAddress> ip(String s) {
        try { return Collections.singletonList(InetAddress.getByName(s)); }
        catch (UnknownHostException e) { throw new AssertionError(e); }
    }

    private final Dns system = h -> ip("10.0.0.1");
    private final Dns good = h -> ip("10.0.0.2");
    private final Dns down = h -> { throw new UnknownHostException(h); };

    private List<InetAddress> resolve(String host, Dns... resolvers) throws Exception {
        return new Doh(() -> Arrays.asList(resolvers), system).lookup(host);
    }

    @Test public void siteUsesDoh() throws Exception {
        assertEquals(ip("10.0.0.2"), resolve("serienstream.to", good));
        assertEquals(ip("10.0.0.2"), resolve("www.filmpalast.to", good));
    }

    @Test public void otherHostsUseSystem() throws Exception {
        assertEquals(ip("10.0.0.1"), resolve("example.com", good));
        assertEquals(ip("10.0.0.1"), resolve("notserienstream.to", good));
    }

    @Test public void triesNextResolver() throws Exception {
        assertEquals(ip("10.0.0.2"), resolve("serienstream.to", down, good));
    }

    @Test public void systemWhenAllResolversFail() throws Exception {
        assertEquals(ip("10.0.0.1"), resolve("serienstream.to", down, down));
    }

    @Test public void answersAreCached() throws Exception {
        int[] calls = {0};
        Dns counting = h -> { calls[0]++; return ip("10.0.0.2"); };
        Doh d = new Doh(() -> Collections.singletonList(counting), system);
        d.lookup("serienstream.to");
        d.lookup("serienstream.to");
        assertEquals(1, calls[0]);
    }
}
