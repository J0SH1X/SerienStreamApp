package com.serienstream.app;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.dnsoverhttps.DnsOverHttps;

/**
 * ISPs hijack the DNS answers for the sites we scrape (e.g. the German CUII block), so those
 * names are resolved over HTTPS. Every other name, and everything if no resolver is reachable,
 * goes to the system's DNS.
 */
final class Doh implements Dns {
    static final Dns DNS = new Doh(Holder::resolvers, Dns.SYSTEM);

    private static final String[] DOMAINS = {"serienstream.to", "filmpalast.to"};
    private static final long TTL_NS = TimeUnit.MINUTES.toNanos(5);

    interface Resolvers { List<Dns> get(); }

    /** Built on the first lookup, which is on a network thread. */
    private static final class Holder {
        static final List<Dns> LIST = build();

        static List<Dns> resolvers() { return LIST; }

        private static List<Dns> build() {
            OkHttpClient c = new OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS).build();
            List<Dns> l = new ArrayList<>();
            l.add(make(c, "https://cloudflare-dns.com/dns-query", "1.1.1.1", "1.0.0.1"));
            l.add(make(c, "https://dns.google/dns-query", "8.8.8.8", "8.8.4.4"));
            l.add(make(c, "https://dns.quad9.net/dns-query", "9.9.9.9", "149.112.112.112"));
            return l;
        }

        private static Dns make(OkHttpClient c, String url, String... ips) {
            // bootstrap addresses, so finding the resolver does not depend on the ISP's DNS either
            InetAddress[] addrs = new InetAddress[ips.length];
            try {
                for (int i = 0; i < ips.length; i++) addrs[i] = InetAddress.getByName(ips[i]);
            } catch (UnknownHostException e) {
                throw new AssertionError(e); // IP literals are not looked up
            }
            return new DnsOverHttps.Builder().client(c).url(HttpUrl.get(url))
                    .bootstrapDnsHosts(Arrays.asList(addrs)).build();
        }
    }

    private static final class Entry {
        final List<InetAddress> addrs;
        final long at = System.nanoTime();
        Entry(List<InetAddress> addrs) { this.addrs = addrs; }
    }

    private final Resolvers resolvers;
    private final Dns system;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    Doh(Resolvers resolvers, Dns system) {
        this.resolvers = resolvers;
        this.system = system;
    }

    static boolean applies(String host) {
        String h = host.toLowerCase(java.util.Locale.ROOT);
        for (String d : DOMAINS) if (h.equals(d) || h.endsWith("." + d)) return true;
        return false;
    }

    @Override
    public List<InetAddress> lookup(String host) throws UnknownHostException {
        if (!applies(host)) return system.lookup(host);
        Entry e = cache.get(host);
        if (e != null && System.nanoTime() - e.at < TTL_NS) return e.addrs;
        for (Dns r : resolvers.get()) {
            try {
                List<InetAddress> addrs = r.lookup(host);
                if (addrs.isEmpty()) continue;
                cache.put(host, new Entry(addrs));
                return addrs;
            } catch (UnknownHostException ignored) {
                // try the next resolver
            }
        }
        return e != null ? e.addrs : system.lookup(host);
    }
}
