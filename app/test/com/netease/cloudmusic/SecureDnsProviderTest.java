package com.netease.cloudmusic;

public class SecureDnsProviderTest {

    public static void main(String[] args) {
        String[] labels = SecureDnsConfig.DROPDOWN_LABELS;
        assert labels.length == 7;
        assert "Tùy chỉnh".equals(labels[0]);
        assert "OpenDNS".equals(labels[1]);
        assert "Google (Public DNS)".equals(labels[2]);
        assert "Cloudflare (1.1.1.1)".equals(labels[3]);
        assert "CleanBrowsing (Family Filter)".equals(labels[4]);
        assert "AdGuard DNS (Chặn quảng cáo)".equals(labels[5]);
        assert "Quad9 (Bảo mật)".equals(labels[6]);

        SecureDnsConfig.Endpoint cf = SecureDnsConfig.presetEndpoint(SecureDnsConfig.PROVIDER_CLOUDFLARE);
        assert "cloudflare-dns.com".equals(cf.host) && "1.1.1.1".equals(cf.bootstrapIps[0]);

        SecureDnsConfig.Endpoint ag = SecureDnsConfig.presetEndpoint(SecureDnsConfig.PROVIDER_ADGUARD);
        assert "dns.adguard-dns.com".equals(ag.host) && "94.140.14.14".equals(ag.bootstrapIps[0]);

        SecureDnsConfig.Endpoint q9 = SecureDnsConfig.presetEndpoint(SecureDnsConfig.PROVIDER_QUAD9);
        assert "dns.quad9.net".equals(q9.host) && "9.9.9.9".equals(q9.bootstrapIps[0]);

        // Automatic mode on a standard home router (192.168.1.1) must fall back to Cloudflare DoH, never null!
        SecureDnsConfig.Endpoint autoRouter = SecureDnsConfig.opportunisticOrDefaultForDnsIp("192.168.1.1");
        assert autoRouter != null && "cloudflare-dns.com".equals(autoRouter.host);
        SecureDnsConfig.Endpoint autoGoogle = SecureDnsConfig.opportunisticOrDefaultForDnsIp("8.8.4.4");
        assert autoGoogle != null && "dns.google".equals(autoGoogle.host);

        SecureDnsConfig.Endpoint nextDns = SecureDnsConfig.parseCustomUrl("https://dns.nextdns.io/a1b2c3{?dns}");
        assert nextDns != null && "dns.nextdns.io".equals(nextDns.host) && "/a1b2c3".equals(nextDns.path);

        assert SecureDnsConfig.parseCustomUrl("http://cloudflare-dns.com/dns-query") == null;
        assert SecureDnsConfig.parseCustomUrl("1.1.1.1") == null;

        byte[] aQuery = DnsPacketCodec.buildARecordQuery("dns.nextdns.io");
        assert aQuery != null && aQuery.length > 20;
        byte[] resp = new byte[aQuery.length + 16];
        System.arraycopy(aQuery, 0, resp, 0, aQuery.length);
        resp[2] = (byte) 0x81;
        resp[3] = (byte) 0x80;
        resp[7] = 0x01;
        int off = aQuery.length;
        resp[off++] = (byte) 0xC0;
        resp[off++] = 0x0C;
        resp[off++] = 0x00;
        resp[off++] = 0x01;
        resp[off++] = 0x00;
        resp[off++] = 0x01;
        resp[off++] = 0x00;
        resp[off++] = 0x00;
        resp[off++] = 0x00;
        resp[off++] = 0x3C;
        resp[off++] = 0x00;
        resp[off++] = 0x04;
        resp[off++] = 45;
        resp[off++] = 90;
        resp[off++] = 28;
        resp[off] = (byte) 199;
        assert "45.90.28.199".equals(DnsPacketCodec.extractFirstIpv4Answer(resp));

        System.out.println("ALL_SECURE_DNS_PROVIDER_TESTS_PASSED");
    }
}
