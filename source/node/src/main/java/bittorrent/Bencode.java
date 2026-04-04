package bittorrent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Bencode encoder/decoder for BitTorrent protocol (BEP-52).
 * Bencode is the encoding format used in .torrent files and DHT messages.
 */
public class Bencode {

    public static byte[] encode(Object obj) {
        if (obj == null) {
            throw new IllegalArgumentException("Cannot bencode null");
        }
        return switch (obj) {
            case String s -> encodeString(s);
            case byte[] b -> encodeBytes(b);
            case Number n -> encodeInteger(n.longValue());
            case List<?> l -> encodeList(l);
            case Map<?, ?> m -> encodeDictionary(m);
            default -> throw new IllegalArgumentException("Cannot bencode object of type: " + obj.getClass());
        };
    }

    public static byte[] encodeString(String s) {
        return encodeBytes(s.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] encodeBytes(byte[] data) {
        byte[] lenBytes = String.valueOf(data.length).getBytes(StandardCharsets.UTF_8);
        byte[] result = new byte[lenBytes.length + 1 + data.length];
        System.arraycopy(lenBytes, 0, result, 0, lenBytes.length);
        result[lenBytes.length] = ':';
        System.arraycopy(data, 0, result, lenBytes.length + 1, data.length);
        return result;
    }

    public static byte[] encodeInteger(long value) {
        return ("i" + value + "e").getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] encodeList(List<?> list) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('l');
        for (Object item : list) {
            out.writeBytes(encode(item));
        }
        out.write('e');
        return out.toByteArray();
    }

    public static byte[] encodeDictionary(Map<?, ?> dict) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('d');
        // Sort keys for deterministic encoding
        List<String> keys = new ArrayList<>();
        for (Object key : dict.keySet()) {
            keys.add(key.toString());
        }
        Collections.sort(keys);
        for (String key : keys) {
            out.writeBytes(encodeString(key));
            out.writeBytes(encode(dict.get(key)));
        }
        out.write('e');
        return out.toByteArray();
    }

    public static Object decode(byte[] data) throws IOException {
        return decode(new ByteArrayInputStream(data));
    }

    private static Object decode(InputStream in) throws IOException {
        int b = in.read();
        if (b == -1) return null;

        switch (b) {
            case 'i' -> {
                return decodeInteger(in);
            }
            case '0', '1', '2', '3', '4', '5', '6', '7', '8', '9' -> {
                // String: <length>:<contents>
                in.reset(); // Put back the digit
                return decodeBytes(in);
            }
            case 'l' -> {
                return decodeList(in);
            }
            case 'd' -> {
                return decodeDictionary(in);
            }
            case 'e' -> {
                return null; // End of list/dict
            }
            default -> throw new IOException("Invalid bencode at start: " + (char) b);
        }
    }

    private static long decodeInteger(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) != 'e' && b != -1) {
            sb.append((char) b);
        }
        return Long.parseLong(sb.toString());
    }

    private static byte[] decodeBytes(InputStream in) throws IOException {
        StringBuilder lenStr = new StringBuilder();
        int b;
        while ((b = in.read()) != ':' && b != -1) {
            lenStr.append((char) b);
        }
        int len = Integer.parseInt(lenStr.toString());
        byte[] data = new byte[len];
        int read = 0;
        while (read < len && (b = in.read()) != -1) {
            data[read++] = (byte) b;
        }
        return data;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> decodeList(InputStream in) throws IOException {
        List<Object> list = new ArrayList<>();
        int b;
        while ((b = in.read()) != 'e' && b != -1) {
            in.reset(); // Put back
            Object item = decode(in);
            if (item != null) list.add(item);
        }
        return list;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> decodeDictionary(InputStream in) throws IOException {
        Map<String, Object> dict = new LinkedHashMap<>();
        int b;
        while ((b = in.read()) != 'e' && b != -1) {
            in.reset(); // Put back
            byte[] keyBytes = decodeBytes(in);
            String key = new String(keyBytes, StandardCharsets.UTF_8);
            Object value = decode(in);
            dict.put(key, value);
        }
        return dict;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> decodeDict(byte[] data) throws IOException {
        try {
            Object result = decode(data);
            if (result instanceof Map<?, ?> m) {
                return (Map<String, Object>) m;
            }
            throw new IOException("Expected dictionary, got " + (result != null ? result.getClass() : "null"));
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to decode: " + e.getMessage(), e);
        }
    }

    public static byte[] encodeDict(Map<String, Object> dict) {
        return encodeDictionary(dict);
    }

    public static String decodeString(byte[] data) {
        return new String(data, StandardCharsets.UTF_8);
    }

    public static long decodeInteger(byte[] data) {
        return Long.parseLong(new String(data, StandardCharsets.UTF_8));
    }

    public static int decodeIntegerAsInt(byte[] data) {
        return (int) decodeInteger(data);
    }
}
