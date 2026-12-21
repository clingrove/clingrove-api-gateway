package com.clingrove.gateway.routing;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * One CIDR block ({@code 10.0.0.0/8}, {@code ::1/128}) or a single address (CLG-125). Only IP
 * literals are parsed, never host names, so matching never does a DNS lookup.
 */
final class CidrMatcher {

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]+(%[0-9a-zA-Z._-]+)?");

    private final byte[] network;
    private final int prefixBits;
    private final String text;

    private CidrMatcher(byte[] network, int prefixBits, String text) {
        this.network = network;
        this.prefixBits = prefixBits;
        this.text = text;
    }

    /** Parses {@code address[/bits]}; throws IllegalArgumentException naming the value. */
    static CidrMatcher parse(String cidr) {
        String value = cidr == null ? "" : cidr.trim();
        int slash = value.indexOf('/');
        String address = slash < 0 ? value : value.substring(0, slash);
        InetAddress inet = parseLiteral(address)
                .orElseThrow(() -> new IllegalArgumentException("'" + cidr + "' is not an IP address or CIDR"));
        int maxBits = inet.getAddress().length * 8;
        int bits;
        try {
            bits = slash < 0 ? maxBits : Integer.parseInt(value.substring(slash + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'" + cidr + "' has an invalid prefix length");
        }
        if (bits < 0 || bits > maxBits) {
            throw new IllegalArgumentException("'" + cidr + "' has a prefix length outside 0.." + maxBits);
        }
        return new CidrMatcher(inet.getAddress(), bits, value);
    }

    /** An IP literal as an address; empty for a host name or anything else. */
    static Optional<InetAddress> parseLiteral(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String v = value.trim();
        if (v.startsWith("[") && v.endsWith("]")) {
            v = v.substring(1, v.length() - 1);
        }
        if (IPV4.matcher(v).matches()) {
            return ipv4(v);
        }
        if (v.indexOf(':') < 0 || !IPV6.matcher(v).matches()) {
            return Optional.empty();
        }
        try {
            // Contains ':', so the JDK parses it as an IPv6 literal or fails; it never does a DNS lookup.
            return Optional.of(InetAddress.getByName(v));
        } catch (UnknownHostException e) {
            return Optional.empty();
        }
    }

    /**
     * Dotted quad built from its bytes (CLG-256): an octet over 255 or with a leading zero is
     * rejected here, so it never reaches InetAddress.getByName, which would treat it as a host
     * name and look it up in DNS.
     */
    private static Optional<InetAddress> ipv4(String v) {
        String[] parts = v.split("\\.");
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            int octet = Integer.parseInt(part);
            if (octet > 255 || (part.length() > 1 && part.charAt(0) == '0')) {
                return Optional.empty();
            }
            bytes[i] = (byte) octet;
        }
        try {
            return Optional.of(InetAddress.getByAddress(bytes));
        } catch (UnknownHostException e) {
            return Optional.empty();
        }
    }

    boolean matches(InetAddress address) {
        byte[] candidate = address.getAddress();
        if (candidate.length != network.length) {
            return false;
        }
        int fullBytes = prefixBits / 8;
        for (int i = 0; i < fullBytes; i++) {
            if (candidate[i] != network[i]) {
                return false;
            }
        }
        int rest = prefixBits % 8;
        if (rest == 0) {
            return true;
        }
        int mask = 0xFF << (8 - rest);
        return (candidate[fullBytes] & mask) == (network[fullBytes] & mask);
    }

    @Override
    public String toString() {
        return text;
    }
}
