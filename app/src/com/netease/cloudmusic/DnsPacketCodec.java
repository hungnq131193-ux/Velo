package com.netease.cloudmusic;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

public final class DnsPacketCodec {

    private static final AtomicInteger IP_ID = new AtomicInteger(1);

    private DnsPacketCodec() {
    }

    public static final class ParsedDnsPacket {
        public final byte[] srcIp;
        public final byte[] dstIp;
        public final int srcPort;
        public final int dstPort;
        public final byte[] dnsPayload;

        public ParsedDnsPacket(byte[] srcIp, byte[] dstIp, int srcPort, int dstPort, byte[] dnsPayload) {
            this.srcIp = srcIp;
            this.dstIp = dstIp;
            this.srcPort = srcPort;
            this.dstPort = dstPort;
            this.dnsPayload = dnsPayload;
        }
    }

    public static ParsedDnsPacket parseQuery(byte[] pkt, int length) {
        if (pkt == null || length < 40) {
            return null;
        }
        int version = (pkt[0] >>> 4) & 0x0F;
        if (version != 4) {
            return null;
        }
        int ihl = (pkt[0] & 0x0F) * 4;
        if (ihl < 20 || ihl + 20 > length) {
            return null;
        }
        int protocol = pkt[9] & 0xFF;
        if (protocol != 17) {
            return null;
        }
        int srcPort = ((pkt[ihl] & 0xFF) << 8) | (pkt[ihl + 1] & 0xFF);
        int dstPort = ((pkt[ihl + 2] & 0xFF) << 8) | (pkt[ihl + 3] & 0xFF);
        if (dstPort != 53) {
            return null;
        }
        int udpLen = ((pkt[ihl + 4] & 0xFF) << 8) | (pkt[ihl + 5] & 0xFF);
        if (udpLen < 20 || ihl + udpLen > length) {
            return null;
        }
        byte[] srcIp = Arrays.copyOfRange(pkt, 12, 16);
        byte[] dstIp = Arrays.copyOfRange(pkt, 16, 20);
        byte[] dnsPayload = Arrays.copyOfRange(pkt, ihl + 8, ihl + udpLen);
        return new ParsedDnsPacket(srcIp, dstIp, srcPort, dstPort, dnsPayload);
    }

    public static String cacheKey(byte[] dnsQuery) {
        if (dnsQuery == null || dnsQuery.length < 17) {
            return null;
        }
        if ((dnsQuery[2] & 0xF8) != 0 || dnsQuery[4] != 0 || dnsQuery[5] != 1) {
            return null;
        }
        StringBuilder sb = new StringBuilder(64);
        int pos = 12;
        while (pos < dnsQuery.length) {
            int labelLen = dnsQuery[pos++] & 0xFF;
            if (labelLen == 0) {
                break;
            }
            if ((labelLen & 0xC0) != 0 || pos + labelLen > dnsQuery.length) {
                return null;
            }
            for (int i = 0; i < labelLen; i++) {
                char c = (char) (dnsQuery[pos++] & 0xFF);
                if (c >= 'A' && c <= 'Z') {
                    c = (char) (c + 32);
                }
                sb.append(c);
            }
            sb.append('.');
        }
        if (pos + 4 > dnsQuery.length) {
            return null;
        }
        int qtype = ((dnsQuery[pos] & 0xFF) << 8) | (dnsQuery[pos + 1] & 0xFF);
        int qclass = ((dnsQuery[pos + 2] & 0xFF) << 8) | (dnsQuery[pos + 3] & 0xFF);
        sb.append('#').append(qtype).append('#').append(qclass);
        return sb.toString();
    }

    public static byte[] withTransactionId(byte[] dnsResponse, byte txHi, byte txLo) {
        byte[] copy = Arrays.copyOf(dnsResponse, dnsResponse.length);
        if (copy.length >= 2) {
            copy[0] = txHi;
            copy[1] = txLo;
        }
        return copy;
    }

    public static byte[] buildReply(ParsedDnsPacket req, byte[] dnsResponse) {
        int udpLen = 8 + dnsResponse.length;
        int totalLen = 20 + udpLen;
        byte[] out = new byte[totalLen];

        out[0] = 0x45;
        out[1] = 0x00;
        out[2] = (byte) ((totalLen >>> 8) & 0xFF);
        out[3] = (byte) (totalLen & 0xFF);
        int ipId = IP_ID.getAndIncrement() & 0xFFFF;
        out[4] = (byte) ((ipId >>> 8) & 0xFF);
        out[5] = (byte) (ipId & 0xFF);
        out[6] = 0x40;
        out[7] = 0x00;
        out[8] = 64;
        out[9] = 17;
        System.arraycopy(req.dstIp, 0, out, 12, 4);
        System.arraycopy(req.srcIp, 0, out, 16, 4);

        int ipChecksum = computeIpHeaderChecksum(out, 0, 20);
        out[10] = (byte) ((ipChecksum >>> 8) & 0xFF);
        out[11] = (byte) (ipChecksum & 0xFF);

        out[20] = (byte) ((req.dstPort >>> 8) & 0xFF);
        out[21] = (byte) (req.dstPort & 0xFF);
        out[22] = (byte) ((req.srcPort >>> 8) & 0xFF);
        out[23] = (byte) (req.srcPort & 0xFF);
        out[24] = (byte) ((udpLen >>> 8) & 0xFF);
        out[25] = (byte) (udpLen & 0xFF);

        System.arraycopy(dnsResponse, 0, out, 28, dnsResponse.length);

        int udpChecksum = computeUdpChecksum(out, 12, 16, 20, udpLen);
        out[26] = (byte) ((udpChecksum >>> 8) & 0xFF);
        out[27] = (byte) (udpChecksum & 0xFF);
        return out;
    }

    private static int computeIpHeaderChecksum(byte[] buf, int off, int len) {
        long sum = 0;
        for (int i = 0; i < len; i += 2) {
            int word = ((buf[off + i] & 0xFF) << 8) | (buf[off + i + 1] & 0xFF);
            sum += word;
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >>> 16);
        }
        return (int) (~sum & 0xFFFF);
    }

    private static int computeUdpChecksum(byte[] pkt, int srcIpOff, int dstIpOff, int udpOff, int udpLen) {
        long sum = 0;
        sum += ((pkt[srcIpOff] & 0xFF) << 8) | (pkt[srcIpOff + 1] & 0xFF);
        sum += ((pkt[srcIpOff + 2] & 0xFF) << 8) | (pkt[srcIpOff + 3] & 0xFF);
        sum += ((pkt[dstIpOff] & 0xFF) << 8) | (pkt[dstIpOff + 1] & 0xFF);
        sum += ((pkt[dstIpOff + 2] & 0xFF) << 8) | (pkt[dstIpOff + 3] & 0xFF);
        sum += 17;
        sum += udpLen;

        for (int i = 0; i < udpLen; i += 2) {
            int hi = pkt[udpOff + i] & 0xFF;
            int lo = (i + 1 < udpLen) ? (pkt[udpOff + i + 1] & 0xFF) : 0;
            sum += (hi << 8) | lo;
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >>> 16);
        }
        int csum = (int) (~sum & 0xFFFF);
        return csum == 0 ? 0xFFFF : csum;
    }

    public static byte[] buildARecordQuery(String domain) {
        if (domain == null || domain.isEmpty()) {
            return null;
        }
        String[] labels = domain.trim().split("\\.");
        int qnameLen = 1;
        for (String lb : labels) {
            if (lb.isEmpty() || lb.length() > 63) {
                return null;
            }
            qnameLen += 1 + lb.length();
        }
        byte[] out = new byte[12 + qnameLen + 4];
        int tx = IP_ID.getAndIncrement() & 0xFFFF;
        out[0] = (byte) ((tx >>> 8) & 0xFF);
        out[1] = (byte) (tx & 0xFF);
        out[2] = 0x01;
        out[5] = 0x01;
        int p = 12;
        for (String lb : labels) {
            out[p++] = (byte) lb.length();
            for (int i = 0; i < lb.length(); i++) {
                out[p++] = (byte) (lb.charAt(i) & 0x7F);
            }
        }
        out[p++] = 0x00;
        out[p++] = 0x00;
        out[p++] = 0x01;
        out[p++] = 0x00;
        out[p] = 0x01;
        return out;
    }

    public static String extractFirstIpv4Answer(byte[] resp) {
        if (resp == null || resp.length < 28) {
            return null;
        }
        if ((resp[3] & 0x0F) != 0) {
            return null;
        }
        int qd = ((resp[4] & 0xFF) << 8) | (resp[5] & 0xFF);
        int an = ((resp[6] & 0xFF) << 8) | (resp[7] & 0xFF);
        if (an <= 0) {
            return null;
        }
        int p = 12;
        for (int q = 0; q < qd; q++) {
            p = skipDnsName(resp, p);
            if (p < 0 || p + 4 > resp.length) {
                return null;
            }
            p += 4;
        }
        for (int a = 0; a < an; a++) {
            p = skipDnsName(resp, p);
            if (p < 0 || p + 10 > resp.length) {
                return null;
            }
            int type = ((resp[p] & 0xFF) << 8) | (resp[p + 1] & 0xFF);
            int rdLen = ((resp[p + 8] & 0xFF) << 8) | (resp[p + 9] & 0xFF);
            p += 10;
            if (p + rdLen > resp.length) {
                return null;
            }
            if (type == 1 && rdLen == 4) {
                return (resp[p] & 0xFF) + "." + (resp[p + 1] & 0xFF) + "."
                        + (resp[p + 2] & 0xFF) + "." + (resp[p + 3] & 0xFF);
            }
            p += rdLen;
        }
        return null;
    }

    private static int skipDnsName(byte[] buf, int pos) {
        while (pos < buf.length) {
            int len = buf[pos] & 0xFF;
            if (len == 0) {
                return pos + 1;
            }
            if ((len & 0xC0) == 0xC0) {
                return (pos + 2 <= buf.length) ? (pos + 2) : -1;
            }
            if ((len & 0xC0) != 0) {
                return -1;
            }
            pos += 1 + len;
        }
        return -1;
    }
}
