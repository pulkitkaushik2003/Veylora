package com.example.veylora.Service;

import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Thin wrapper over the Exotel REST API (SMS, call-to-flow and status lookups). Nothing here touches the database. */
@Component
public class ExotelClient {

    /** Everything needed to talk to one Exotel account. */
    public record Creds(String sid, String apiKey, String apiToken, String subdomain,
                        String callerId, String smsFrom, String dltEntityId, String defaultAppId) {
        public String smsSender() { return smsFrom != null && !smsFrom.isBlank() ? smsFrom : callerId; }
    }

    /** Status of a sent SMS or placed call, as reported by Exotel. */
    public record Status(String status, String detail, Integer durationSeconds) {}

    /** Wrong account sid / key / token. The campaign must stop instead of burning every recipient's retries. */
    public static class AuthException extends RuntimeException {
        public AuthException(String message) { super(message); }
    }

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final HttpClient http;
    private final String baseOriginOverride;

    @Autowired
    public ExotelClient() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(), null);
    }

    ExotelClient(HttpClient http, String baseOriginOverride) {
        this.http = http;
        this.baseOriginOverride = baseOriginOverride;
    }

    // ------------------------------------------------------------------ calls

    /** Checks the credentials. Throws AuthException when Exotel rejects them. */
    public void verify(Creds c) {
        call(c, HttpRequest.newBuilder(uri(c, "/Calls.json?PageSize=1")).GET(), true);
    }

    /** Sends one SMS and returns Exotel's SMS sid. */
    public String sendSms(Creds c, String to, String body, String dltTemplateId, String customField) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("From", c.smsSender());
        form.put("To", to);
        form.put("Body", body);
        form.put("SmsType", "transactional");
        if (notBlank(c.dltEntityId())) form.put("DltEntityId", c.dltEntityId());
        if (notBlank(dltTemplateId)) form.put("DltTemplateId", dltTemplateId);
        if (notBlank(customField)) form.put("CustomField", customField);
        JsonNode root = call(c, post(uri(c, "/Sms/send.json"), form));
        String sid = text(root.path("SMSMessage").path("Sid"));
        if (sid == null) throw new IllegalStateException("Exotel accepted the SMS but sent no id back");
        return sid;
    }

    /** Calls the customer and, when they pick up, runs the Exotel app (flow). Returns the call sid. */
    public String connectCall(Creds c, String to, String appId, String customField) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("From", to);
        form.put("CallerId", c.callerId());
        String myHost = c.subdomain() != null && c.subdomain().toLowerCase(Locale.ROOT).contains(".in.")
                ? "my.in.exotel.com" : "my.exotel.com";
        form.put("Url", "http://" + myHost + "/" + enc(c.sid()) + "/exoml/start_voice/" + enc(appId));
        form.put("CallType", "trans");
        if (notBlank(customField)) form.put("CustomField", customField);
        JsonNode root = call(c, post(uri(c, "/Calls/connect.json"), form));
        String sid = text(root.path("Call").path("Sid"));
        if (sid == null) throw new IllegalStateException("Exotel accepted the call but sent no id back");
        return sid;
    }

    public Status smsStatus(Creds c, String sid) {
        JsonNode m = call(c, HttpRequest.newBuilder(uri(c, "/SMS/Messages/" + enc(sid) + ".json")).GET()).path("SMSMessage");
        return new Status(lower(text(m.path("Status"))), text(m.path("DetailedStatus")), null);
    }

    public Status callStatus(Creds c, String sid) {
        JsonNode m = call(c, HttpRequest.newBuilder(uri(c, "/Calls/" + enc(sid) + ".json")).GET()).path("Call");
        String conversation = text(m.path("ConversationDuration"));
        Integer seconds = toInt(conversation != null ? conversation : text(m.path("Duration")));
        return new Status(lower(text(m.path("Status"))), null, seconds);
    }

    // ---------------------------------------------------------------- plumbing

    private JsonNode call(Creds c, HttpRequest.Builder builder) {
        return call(c, builder, false);
    }

    private JsonNode call(Creds c, HttpRequest.Builder builder, boolean treat404AsAuth) {
        String auth = Base64.getEncoder().encodeToString((c.apiKey() + ":" + c.apiToken()).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = builder.header("Authorization", "Basic " + auth)
                .header("Accept", "application/json").timeout(Duration.ofSeconds(20)).build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Exotel request was interrupted");
        } catch (IOException e) {
            throw new IllegalStateException("Could not reach Exotel: " + e.getMessage(), e);
        }
        int code = response.statusCode();
        String raw = response.body() == null ? "" : response.body();
        if (code == 401 || code == 403) {
            throw new AuthException("Exotel rejected the account sid, API key or API token (HTTP " + code + ").");
        }
        if (treat404AsAuth && code == 404) {
            throw new AuthException("Exotel did not recognize the account SID on " + normalizeHost(c.subdomain())
                    + " (HTTP 404). Check your Account SID and region subdomain.");
        }
        JsonNode root;
        try {
            root = raw.isBlank() ? mapper.createObjectNode() : mapper.readTree(raw);
        } catch (RuntimeException e) { // Jackson 3 throws unchecked exceptions
            root = mapper.createObjectNode();
        }
        if (code < 200 || code >= 300) {
            String message = text(root.path("RestException").path("Message"));
            if (message == null) message = text(root.path("message"));
            throw new IllegalStateException("Exotel error (HTTP " + code + ")" + (message == null ? "" : ": " + message));
        }
        return root;
    }

    private static HttpRequest.Builder post(URI uri, Map<String, String> form) {
        String body = form.entrySet().stream()
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue())).collect(Collectors.joining("&"));
        return HttpRequest.newBuilder(uri).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body));
    }

    private URI uri(Creds c, String path) {
        String origin = baseOriginOverride != null
                ? baseOriginOverride
                : "https://" + normalizeHost(c.subdomain());
        return URI.create(origin + "/v1/Accounts/" + enc(c.sid()) + path);
    }

    static String normalizeHost(String subdomain) {
        if (subdomain == null || subdomain.isBlank()) return "api.in.exotel.com";
        String host = subdomain.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("https://")) host = host.substring(8);
        else if (host.startsWith("http://")) host = host.substring(7);
        int slash = host.indexOf('/');
        if (slash >= 0) host = host.substring(0, slash);
        return host.isBlank() ? "api.in.exotel.com" : host;
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }
    private static String lower(String s) { return s == null ? null : s.toLowerCase(Locale.ROOT); }
    private static String text(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) return null;
        String s = n.asString(null);
        return s == null || s.isBlank() ? null : s;
    }
    private static Integer toInt(String s) {
        try { return s == null ? null : (int) Double.parseDouble(s); } catch (NumberFormatException e) { return null; }
    }
}