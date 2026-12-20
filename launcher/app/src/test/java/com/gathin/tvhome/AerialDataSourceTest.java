package com.gathin.tvhome;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AerialDataSourceTest {

    @Test
    public void parseTotalSize_readsContentRangeTotal() {
        assertEquals(245679439L, AerialDataSource.parseTotalSize("bytes 0-65535/245679439", 65536L));
        assertEquals(1024L, AerialDataSource.parseTotalSize("bytes 512-1023/1024", 512L));
    }

    @Test
    public void parseTotalSize_fallsBackToContentLength() {
        assertEquals(65536L, AerialDataSource.parseTotalSize("bytes 0-65535/*", 65536L));
        assertEquals(12345L, AerialDataSource.parseTotalSize(null, 12345L));
        assertEquals(999L, AerialDataSource.parseTotalSize("invalid", 999L));
    }

    @Test
    public void orderCandidates_skipsBlacklistedAndFallsBackToCachedGoodIpv4() {
        long now = 100_000L;
        Map<String, Long> bad = new HashMap<>();
        bad.put("185.196.12.16", now + 60_000L);
        bad.put("17.253.39.132", now - 1L); // expired cooldown, should be allowed again

        List<String> system = Arrays.asList("185.196.12.16", "2001:7f8:49:280::1");
        List<String> cached = Arrays.asList("17.253.39.132", "17.253.39.134", "185.196.12.16");

        List<String> ordered = AerialDataSource.orderCandidates(system, cached, bad, now);
        assertEquals(Arrays.asList("17.253.39.132", "17.253.39.134", "2001:7f8:49:280::1"), ordered);
    }

    @Test
    public void orderCandidates_prefersVerifiedGoodIpv4BeforeUntestedSystemAndDeduplicates() {
        List<String> system = Arrays.asList("2001:db8::1", "17.253.39.141", "17.253.39.144");
        List<String> cached = Arrays.asList("17.253.39.144", "81.27.251.16");

        List<String> ordered = AerialDataSource.orderCandidates(system, cached, Collections.emptyMap(), 0L);
        assertEquals(Arrays.asList("17.253.39.144", "81.27.251.16", "17.253.39.141", "2001:db8::1"), ordered);
    }

    @Test
    public void isIpv4Literal_distinguishesV4AndV6() {
        assertTrue(AerialDataSource.isIpv4Literal("17.253.39.141"));
        assertTrue(AerialDataSource.isIpv4Literal("185.196.12.16"));
        assertFalse(AerialDataSource.isIpv4Literal("2001:7f8:49:280::1"));
        assertFalse(AerialDataSource.isIpv4Literal("sylvan.apple.com"));
        assertFalse(AerialDataSource.isIpv4Literal(""));
    }

    @Test
    public void dnsQueryAndParse_handlesCnameAndMultipleARecords() {
        int txId = 0x42A7;
        byte[] query = AerialDataSource.buildDnsQuery("sylvan.apple.com", txId);
        assertTrue(query.length > 12);
        assertEquals(0x42, query[0] & 0xFF);
        assertEquals(0xA7, query[1] & 0xFF);

        // Synthetic DNS response: 1 question ("sylvan.apple.com"), 3 answers:
        //   1) CNAME pointer -> "sylvan.g.aaplimg.com"
        //   2) A 17.253.39.141
        //   3) A 17.253.39.144
        ByteArrayOutputStream resp = new ByteArrayOutputStream();
        // Header: txId, flags=0x8180 (response, NOERROR), qd=1, an=3, ns=0, ar=0
        writeBytes(resp, 0x42, 0xA7, 0x81, 0x80, 0x00, 0x01, 0x00, 0x03, 0x00, 0x00, 0x00, 0x00);
        // Question: copy from query[12..]
        resp.write(query, 12, query.length - 12);
        // Answer 1: CNAME (name ptr 0xC00C, type=5, class=1, ttl=60, rdlen=2, rdata=0xC00C)
        writeBytes(resp, 0xC0, 0x0C, 0x00, 0x05, 0x00, 0x01, 0x00, 0x00, 0x00, 0x3C, 0x00, 0x02, 0xC0, 0x0C);
        // Answer 2: A 17.253.39.141
        writeBytes(resp, 0xC0, 0x0C, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x0A, 0x00, 0x04, 17, 253, 39, 141);
        // Answer 3: A 17.253.39.144
        writeBytes(resp, 0xC0, 0x0C, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x0A, 0x00, 0x04, 17, 253, 39, 144);

        byte[] packet = resp.toByteArray();
        assertEquals(Arrays.asList("17.253.39.141", "17.253.39.144"),
                AerialDataSource.parseDnsARecords(packet, packet.length, txId));
        // Wrong txId returns empty
        assertTrue(AerialDataSource.parseDnsARecords(packet, packet.length, txId + 1).isEmpty());
        // Truncated packet returns empty cleanly
        assertTrue(AerialDataSource.parseDnsARecords(packet, 10, txId).isEmpty());
    }

    private static void writeBytes(ByteArrayOutputStream out, int... bytes) {
        for (int b : bytes) out.write(b & 0xFF);
    }
}
