package com.netease.cloudmusic;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class DnsPacketCodecTest {

    private static byte[] sampleDnsQuery(int txId, String hostLabel) {
        byte[] label = hostLabel.getBytes(StandardCharsets.US_ASCII);
        byte[] com = "com".getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[12 + 1 + label.length + 1 + com.length + 1 + 4];
        out[0] = (byte) ((txId >>> 8) & 0xFF);
        out[1] = (byte) (txId & 0xFF);
        out[2] = 0x01;
        out[5] = 0x01;
        int p = 12;
        out[p++] = (byte) label.length;
        System.arraycopy(label, 0, out, p, label.length);
        p += label.length;
        out[p++] = (byte) com.length;
        System.arraycopy(com, 0, out, p, com.length);
        p += com.length;
        out[p++] = 0x00;
        out[p++] = 0x00;
        out[p++] = 0x01;
        out[p++] = 0x00;
        out[p] = 0x01;
        return out;
    }

    private static byte[] wrapIpv4Udp(byte[] srcIp, byte[] dstIp, int srcPort, int dstPort, byte[] payload) {
        int udpLen = 8 + payload.length;
        int totalLen = 20 + udpLen;
        byte[] pkt = new byte[totalLen];
        pkt[0] = 0x45;
        pkt[2] = (byte) ((totalLen >>> 8) & 0xFF);
        pkt[3] = (byte) (totalLen & 0xFF);
        pkt[8] = 64;
        pkt[9] = 17;
        System.arraycopy(srcIp, 0, pkt, 12, 4);
        System.arraycopy(dstIp, 0, pkt, 16, 4);
        pkt[20] = (byte) ((srcPort >>> 8) & 0xFF);
        pkt[21] = (byte) (srcPort & 0xFF);
        pkt[22] = (byte) ((dstPort >>> 8) & 0xFF);
        pkt[23] = (byte) (dstPort & 0xFF);
        pkt[24] = (byte) ((udpLen >>> 8) & 0xFF);
        pkt[25] = (byte) (udpLen & 0xFF);
        System.arraycopy(payload, 0, pkt, 28, payload.length);
        return pkt;
    }

    private static int onesComplementSum(byte[] buf, int off, int len) {
        long sum = 0;
        for (int i = 0; i < len; i += 2) {
            int hi = buf[off + i] & 0xFF;
            int lo = (i + 1 < len) ? (buf[off + i + 1] & 0xFF) : 0;
            sum += (hi << 8) | lo;
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >>> 16);
        }
        return (int) (~sum & 0xFFFF);
    }

    public static void main(String[] args) throws Exception {
        byte[] q1 = sampleDnsQuery(0x1234, "Example");
        byte[] q2 = sampleDnsQuery(0x9ABC, "example");
        byte[] rawPkt = wrapIpv4Udp(
                new byte[]{10, (byte) 215, (byte) 173, 1},
                new byte[]{10, (byte) 215, (byte) 173, 2},
                54321, 53, q1);

        DnsPacketCodec.ParsedDnsPacket parsed = DnsPacketCodec.parseQuery(rawPkt, rawPkt.length);
        assert parsed != null && parsed.srcPort == 54321 && parsed.dstPort == 53;
        assert Arrays.equals(parsed.dnsPayload, q1);

        byte[] nonDns = wrapIpv4Udp(
                new byte[]{10, (byte) 215, (byte) 173, 1},
                new byte[]{10, (byte) 215, (byte) 173, 2},
                54321, 443, q1);
        assert DnsPacketCodec.parseQuery(nonDns, nonDns.length) == null;

        String k1 = DnsPacketCodec.cacheKey(q1);
        String k2 = DnsPacketCodec.cacheKey(q2);
        assert k1 != null && k1.equals(k2);

        byte[] fakeResp = Arrays.copyOf(q1, q1.length);
        fakeResp[2] = (byte) 0x81;
        fakeResp[3] = (byte) 0x80;
        byte[] reply = DnsPacketCodec.buildReply(parsed, fakeResp);
        assert onesComplementSum(reply, 0, 20) == 0;

        String hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/dns-message\r\nContent-Length: " + fakeResp.length + "\r\n\r\n";
        byte[] hdrBytes = hdr.getBytes(StandardCharsets.US_ASCII);
        byte[] httpRaw = new byte[hdrBytes.length + fakeResp.length];
        System.arraycopy(hdrBytes, 0, httpRaw, 0, hdrBytes.length);
        System.arraycopy(fakeResp, 0, httpRaw, hdrBytes.length, fakeResp.length);
        assert Arrays.equals(DoHClient.readHttpResponse(new ByteArrayInputStream(httpRaw)), fakeResp);

        // Keep-alive Content-Length: 0 must return immediately without reading past headers
        java.io.InputStream keepAliveZeroStream = new java.io.InputStream() {
            private final byte[] head = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
            private int pos = 0;
            @Override
            public int read() throws java.io.IOException {
                if (pos < head.length) {
                    return head[pos++] & 0xFF;
                }
                throw new java.io.IOException("Blocked on keep-alive socket after Content-Length: 0!");
            }
        };
        byte[] emptyBody = DoHClient.readHttpResponse(keepAliveZeroStream);
        assert emptyBody != null && emptyBody.length == 0;

        System.out.println("ALL_DNS_TESTS_PASSED");
    }
}
