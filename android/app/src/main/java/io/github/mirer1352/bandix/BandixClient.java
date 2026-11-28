package io.github.mirer1352.bandix;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class BandixClient {
    static final String SCHEDULE = "/api/traffic/limits/schedule";
    static final String QUOTAS = "/api/traffic/quotas";
    static final String[] QUOTA_PERIODS = {"minute", "hourly", "daily", "weekly", "monthly", "total"};
    private final URI endpoint;

    BandixClient(String address) {
        String input = address.trim();
        URI uri = URI.create(input.contains("://") ? input : "http://" + input);
        if ((!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || (!uri.getPath().isEmpty() && !"/".equals(uri.getPath()))
                || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new IllegalArgumentException("请输入 Bandix 服务地址，例如 http://192.168.1.1:8686");
        }
        String host = uri.getHost();
        int port = uri.getPort() < 0 && "http".equalsIgnoreCase(uri.getScheme()) ? 8686 : uri.getPort();
        endpoint = URI.create(uri.getScheme() + "://" + host + (port < 0 ? "" : ":" + port));
    }

    String address() {
        return endpoint.toString();
    }

    Object get(String path) throws Exception {
        return request("GET", path, null);
    }

    JSONArray devices() throws Exception {
        return data("/api/traffic/devices").getJSONArray("d");
    }

    record SpeedSamples(JSONArray rows, long retentionSeconds) {}

    SpeedSamples deviceSpeedSamples(String mac) throws Exception {
        if (!validMac(mac)) throw new IllegalArgumentException("设备 MAC 地址格式无效");
        JSONObject result = data("/api/traffic/metrics?mac=" + mac);
        if (!mac.equalsIgnoreCase(result.optString("mac", mac))) {
            throw new IOException("Bandix 返回了其他设备的速率采样");
        }
        return new SpeedSamples(result.getJSONArray("metrics"), result.optLong("retention_seconds"));
    }

    JSONObject data(String path) throws Exception {
        Object data = get(path);
        if (data instanceof JSONObject) return (JSONObject) data;
        throw new JSONException("Bandix 返回的数据格式无效");
    }

    JSONObject ranking(String network, long start, long end) throws Exception {
        return data("/api/traffic/usage/ranking?start_ms=" + start + "&end_ms=" + end
                + "&network_type=" + network);
    }

    JSONArray history(String network, String mac, long start, long end, String aggregation) throws Exception {
        if (!"all".equals(mac) && !validMac(mac)) {
            throw new IllegalArgumentException("设备 MAC 地址格式无效");
        }
        // Bandix expects literal colons in its MAC query parameter.
        return data("/api/traffic/usage/increments?start_ms=" + start + "&end_ms=" + end
                + "&aggregation=" + aggregation + "&mac=" + mac
                + "&network_type=" + network).getJSONArray("inc");
    }

    static boolean validMac(String mac) {
        return mac.matches("(?i)[0-9a-f]{2}(?::[0-9a-f]{2}){5}");
    }

    record GlobalPolicy(boolean enabled, long down, long up, List<String> macs) {}

    GlobalPolicy globalLimits() throws Exception {
        JSONObject data = data("/api/traffic/rate_limit/whitelist");
        JSONArray macs = data.getJSONArray("macs");
        ArrayList<String> entries = new ArrayList<>();
        for (int i = 0; i < macs.length(); i++) entries.add(macs.getString(i).toLowerCase(Locale.ROOT));
        return new GlobalPolicy(data.getBoolean("enabled"), data.getLong("default_wan_rx_rate_limit"),
                data.getLong("default_wan_tx_rate_limit"), entries);
    }

    Object setGlobalEnabled(boolean enabled) throws Exception {
        return request("POST", "/api/traffic/rate_limit/whitelist/enabled",
                new JSONObject().put("enabled", enabled));
    }

    Object saveGlobalRates(long download, long upload) throws Exception {
        return request("POST", "/api/traffic/rate_limit/default", new JSONObject()
                .put("wan_rx_rate_limit", download).put("wan_tx_rate_limit", upload));
    }

    Object setExempt(String mac, boolean exempt) throws Exception {
        return request(exempt ? "POST" : "DELETE", "/api/traffic/rate_limit/whitelist",
                new JSONObject().put("mac", mac));
    }

    Object addLimit(String mac, String start, String end, JSONArray days, long down, long up) throws Exception {
        JSONObject slot = new JSONObject().put("start", start).put("end", end).put("days", days);
        return request("POST", SCHEDULE, new JSONObject().put("mac", mac).put("time_slot", slot)
                .put("wan_rx_rate_limit", down).put("wan_tx_rate_limit", up));
    }

    Object deleteLimit(String id) throws Exception {
        return request("DELETE", SCHEDULE, new JSONObject().put("id", id));
    }

    Object saveQuota(String mac, boolean directional, long[] combined, long[] upload, long[] download) throws Exception {
        if (directional && !data(QUOTAS).optBoolean("supports_quota_modes")) {
            throw new IllegalStateException("当前服务端仅支持合计配额");
        }
        return request("PUT", QUOTAS, quotaLimits(combined).put("mac", mac)
                .put("mode", directional ? "directional" : "combined")
                .put("upload", quotaLimits(upload)).put("download", quotaLimits(download)));
    }

    Object deleteQuota(String mac) throws Exception {
        return request("DELETE", QUOTAS, new JSONObject().put("mac", mac));
    }

    private static JSONObject quotaLimits(long[] values) throws JSONException {
        JSONObject limits = new JSONObject();
        for (int i = 0; i < QUOTA_PERIODS.length; i++) {
            limits.put(QUOTA_PERIODS[i] + "_bytes", values == null ? 0 : values[i]);
        }
        return limits;
    }

    Object request(String method, String path, JSONObject body) throws Exception {
        if (body != null && "http".equalsIgnoreCase(endpoint.getScheme())) {
            return sendLanRequest(method, path, body);
        }
        HttpURLConnection connection = (HttpURLConnection) endpoint.resolve(path).toURL()
                .openConnection(Proxy.NO_PROXY);
        try {
            connection.setRequestMethod(method);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(4000);
            connection.setRequestProperty("Accept", "application/json");
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setFixedLengthStreamingMode(bytes.length);
                try (var output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            boolean ok = status >= 200 && status < 300;
            try (InputStream input = ok ? connection.getInputStream() : connection.getErrorStream()) {
                if (input == null) throw new IOException("HTTP " + status);
                return decode(status, read(input), body == null);
            }
        } finally {
            connection.disconnect();
        }
    }

    private Object sendLanRequest(String method, String path, JSONObject body) throws Exception {
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        String header = method + " " + path + " HTTP/1.1\r\nHost: " + endpoint.getRawAuthority()
                + "\r\nAccept: application/json\r\nContent-Type: application/json\r\nContent-Length: "
                + payload.length + "\r\nConnection: close\r\n\r\n";
        ByteArrayOutputStream request = new ByteArrayOutputStream();
        request.write(header.getBytes(StandardCharsets.US_ASCII));
        request.write(payload);
        try (Socket socket = new Socket(Proxy.NO_PROXY)) {
            socket.connect(new InetSocketAddress(endpoint.getHost(), endpoint.getPort()), 2500);
            socket.setSoTimeout(4000);
            // Bandix parses its first socket read. Send the headers and JSON together.
            request.writeTo(socket.getOutputStream());
            String response = read(socket.getInputStream());
            int separator = response.indexOf("\r\n\r\n");
            if (separator < 0) throw new IOException("Bandix 返回了无效的 HTTP 响应");
            String[] status = response.substring(0, separator).split(" ", 3);
            if (status.length < 2) throw new IOException("Bandix 返回了无效的 HTTP 状态");
            return decode(Integer.parseInt(status[1]), response.substring(separator + 4), false);
        }
    }

    private static String read(InputStream input) throws IOException {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) payload.write(buffer, 0, count);
        return new String(payload.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Object decode(int status, String response, boolean requireData) throws Exception {
        JSONObject envelope;
        try {
            envelope = new JSONObject(response);
        } catch (org.json.JSONException error) {
            throw new IOException("HTTP " + status + " · 服务未返回有效的 Bandix JSON", error);
        }
        if (status < 200 || status >= 300 || !"success".equals(envelope.optString("status"))) {
            throw new IOException(envelope.optString("message", "HTTP " + status));
        }
        if (requireData && envelope.isNull("data")) throw new IOException("Bandix 接口缺少 data");
        return envelope.opt("data");
    }
}
