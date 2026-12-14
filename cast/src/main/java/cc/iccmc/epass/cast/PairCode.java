package cc.iccmc.epass.cast;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

public final class PairCode {
    public static final String PREFIX = "https://epnext.iccmc.cc/pair#";
    public final String mode, id, ticket, ssid, psk;
    public final URI origin;

    private PairCode(Map<String, String> fields, URI origin) {
        mode = fields.get("mode");
        id = fields.get("id");
        ticket = fields.get("ticket");
        ssid = fields.get("ssid");
        psk = fields.get("psk");
        this.origin = origin;
    }

    public static PairCode parse(String link) {
        require(link != null && link.length() <= 8192 && link.startsWith(PREFIX));
        Map<String, String> fields = new HashMap<>();
        for (String field : link.substring(PREFIX.length()).split("&", -1)) {
            int eq = field.indexOf('=');
            require(eq > 0);
            String name = field.substring(0, eq);
            require(name.matches("[a-zA-Z0-9._~-]+"));
            require(fields.put(name, decode(field.substring(eq + 1))) == null);
        }
        require("1".equals(fields.get("v")));
        String mode = fields.get("mode");
        require("ap".equals(mode) || "sta".equals(mode) || "ble".equals(mode));
        String ticket = fields.getOrDefault("ticket", "");
        require(ticket.matches("[A-Za-z0-9_-]{22}"));
        byte[] raw = Base64.getUrlDecoder().decode(ticket);
        require(raw.length == 16 && Base64.getUrlEncoder().withoutPadding().encodeToString(raw).equals(ticket));
        if ("ble".equals(mode)) {
            String bleId = fields.getOrDefault("id", "").toLowerCase();
            require(bleId.matches("[0-9a-f]{12}"));
            require(!fields.containsKey("url") && !fields.containsKey("psk") && !fields.containsKey("ssid"));
            fields.put("id", bleId);
            return new PairCode(fields, null);
        }
        require(fields.getOrDefault("id", "").matches("[A-Za-z0-9_-]{1,64}"));
        if (mode.equals("ap") || fields.containsKey("ssid")) {
            int bytes = fields.getOrDefault("ssid", "").getBytes(StandardCharsets.UTF_8).length;
            require(bytes >= 1 && bytes <= 32);
        }
        if (mode.equals("ap")) require(fields.getOrDefault("psk", "").matches("[ -~]{8,63}"));
        else require(!fields.containsKey("psk"));
        return new PairCode(fields, privateOrigin(fields.getOrDefault("url", "")));
    }

    static URI privateOrigin(String url) {
        require(url.matches("https?://(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?::[0-9]{1,5})?/?"));
        URI origin = URI.create(url);
        require(origin.getHost() != null && origin.getPort() != 0 && origin.getPort() <= 65535);
        String[] octets = origin.getHost().split("\\.");
        for (String octet : octets) {
            require(Integer.parseInt(octet) <= 255 && (octet.length() == 1 || octet.charAt(0) != '0'));
        }
        int second = Integer.parseInt(octets[1]);
        require(octets[0].equals("10") || (octets[0].equals("172") && second >= 16 && second <= 31)
                || (octets[0].equals("192") && second == 168));
        return origin;
    }

    private static String decode(String value) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%') {
                require(i + 2 < value.length());
                String hex = value.substring(i + 1, i + 3);
                require(hex.matches("[a-fA-F0-9]{2}"));
                bytes.write(Integer.parseInt(hex, 16));
                i += 2;
            } else {
                require(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                        || "-._~".indexOf(c) >= 0);
                bytes.write(c);
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException();
        }
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException();
    }
}
