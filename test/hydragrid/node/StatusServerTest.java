package hydragrid.node;

import hydragrid.test.Check;
import hydragrid.test.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class StatusServerTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static HttpResponse<String> send(StatusServer s, String method, String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + s.port() + path))
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        return HTTP.send(req, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    public void servesStatusAsJsonAndMetricsAsText() throws Exception {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("node", "w\"1");
        status.put("tiles", 3);
        status.put("job", null);
        status.put("list", List.of(true, 1.5));
        StatusServer s = new StatusServer(0, () -> status, () -> "hydragrid_x 1\n");
        try {
            HttpResponse<String> r = send(s, "GET", "/status");
            Check.equal(200, r.statusCode(), "status code");
            Check.equal("{\"node\":\"w\\\"1\",\"tiles\":3,\"job\":null,\"list\":[true,1.5]}", r.body(), "JSON body");
            Check.equal("application/json", r.headers().firstValue("Content-Type").orElse(""), "content type");
            Check.equal("hydragrid_x 1\n", send(s, "GET", "/metrics").body(), "metrics body");
            Check.equal(404, send(s, "GET", "/status/extra").statusCode(), "unknown sub-path");
            Check.equal(404, send(s, "GET", "/").statusCode(), "root");
            Check.equal(405, send(s, "POST", "/status").statusCode(), "POST is not allowed");
        } finally {
            s.stop();
        }
    }

    @Test
    public void aFailingProviderGivesA500NotAnEmptyPage() throws Exception {
        StatusServer s = new StatusServer(0, () -> { throw new IllegalStateException("boom"); }, () -> "");
        try {
            HttpResponse<String> r = send(s, "GET", "/status");
            Check.equal(500, r.statusCode(), "status code");
            Check.isTrue(r.body().contains("boom"), "error in body: " + r.body());
        } finally {
            s.stop();
        }
    }

    @Test
    public void portOption() {
        Check.equal(-1, StatusServer.parsePort("off"), "off");
        Check.equal(8081, StatusServer.parsePort("8081"), "number");
        Check.throwsType(IllegalArgumentException.class, () -> StatusServer.parsePort("70000"), "out of range");
        Check.throwsType(IllegalArgumentException.class, () -> StatusServer.parsePort("abc"), "not a number");
    }
}
