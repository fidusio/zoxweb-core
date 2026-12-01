package org.zoxweb.server.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.zoxweb.shared.http.HTTPCallException;
import org.zoxweb.shared.http.HTTPMessageConfig;
import org.zoxweb.shared.http.HTTPMessageConfigInterface;
import org.zoxweb.shared.http.HTTPMethod;
import org.zoxweb.shared.http.HTTPResponseData;
import org.zoxweb.shared.util.ProgressMonitor;
import org.zoxweb.shared.util.SUS;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the response body streaming of {@link OkHTTPCall#sendRequest()}: the output
 * stream, auto close and progress monitor set on the message config.
 * <p>
 * Hermetic: the calls go to a JDK http server bound to the loopback interface on a
 * free port, started and stopped by the test.
 */
public class OkHTTPCallOutputStreamTest {

    // not a multiple of the 8K copy buffer, so the last chunk is partial
    private static final byte[] PAYLOAD = new byte[1024 * 1024 + 1234];
    private static final String NOT_FOUND_BODY = "{\"error\":\"not found\"}";

    private static HttpServer server;
    private static String baseURL;

    /**
     * Output stream that keeps what was written and records if it was closed.
     */
    static class TrackingOutputStream
            extends ByteArrayOutputStream {
        volatile boolean closed = false;

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }

    /**
     * Progress monitor that keeps every notification it received.
     */
    static class RecordingMonitor
            implements ProgressMonitor<Long> {
        // each entry is {current, max}
        final List<long[]> updates = new ArrayList<>();

        @Override
        public void update(Long current, Long max) {
            updates.add(new long[]{current, max});
        }

        long last() {
            return updates.get(updates.size() - 1)[0];
        }
    }

    @BeforeAll
    public static void startServer() throws IOException {
        new Random(7).nextBytes(PAYLOAD);

        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);

        // body with a Content-Length
        server.createContext("/file", exchange -> respond(exchange, 200, PAYLOAD, PAYLOAD.length));
        // same body sent chunked, the length is not announced
        server.createContext("/chunked", exchange -> respond(exchange, 200, PAYLOAD, 0));
        // error with a body
        server.createContext("/missing", exchange -> {
            byte[] body = SUS.getBytes(NOT_FOUND_BODY);
            respond(exchange, 404, body, body.length);
        });

        server.start();
        baseURL = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    public static void stopServer() {
        if (server != null)
            server.stop(0);
    }

    // responseLength 0 means chunked transfer for the JDK server
    private static void respond(HttpExchange exchange, int status, byte[] body, long responseLength) throws IOException {
        try {
            exchange.sendResponseHeaders(status, responseLength);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        } finally {
            exchange.close();
        }
    }

    private static HTTPMessageConfigInterface get(String uri) {
        return HTTPMessageConfig.createAndInit(baseURL, uri, HTTPMethod.GET);
    }

    @Test
    public void inMemoryWithoutOutputStream() throws IOException {
        HTTPResponseData hrd = OkHTTPCall.send(get("file"));

        assertEquals(200, hrd.getStatus());
        assertArrayEquals(PAYLOAD, hrd.getData());
    }

    @Test
    public void downloadToOutputStream() throws IOException {
        TrackingOutputStream out = new TrackingOutputStream();
        HTTPMessageConfigInterface hmci = get("file").setOutputStream(out, false);

        HTTPResponseData hrd = OkHTTPCall.send(hmci);

        assertEquals(200, hrd.getStatus());
        assertArrayEquals(PAYLOAD, out.toByteArray(), "the whole body must be in the output stream");
        assertEquals(0, hrd.getData().length, "the body must not be held in the response data");
        assertFalse(out.closed, "the stream stays open without auto close");
    }

    @Test
    public void autoCloseClosesTheStream() throws IOException {
        TrackingOutputStream out = new TrackingOutputStream();

        OkHTTPCall.send(get("file").setOutputStream(out, true));

        assertArrayEquals(PAYLOAD, out.toByteArray());
        assertTrue(out.closed, "the stream must be closed with auto close");
    }

    @Test
    public void progressMonitorReportsRunningTotal() throws IOException {
        TrackingOutputStream out = new TrackingOutputStream();
        RecordingMonitor monitor = new RecordingMonitor();

        OkHTTPCall.send(get("file").setOutputStream(out, false).setProgressMonitor(monitor));

        assertArrayEquals(PAYLOAD, out.toByteArray());

        assertTrue(monitor.updates.size() > 1, "a 1 MB body is many chunks");
        long previous = 0;
        for (long[] update : monitor.updates) {
            long chunk = update[0] - previous;
            assertTrue(chunk > 0 && chunk <= 8192, "each update adds one chunk to the running total: " + chunk);
            assertEquals(PAYLOAD.length, update[1], "max is the content length on every update");
            previous = update[0];
        }
        assertEquals(PAYLOAD.length, monitor.last(), "the last update is the full size, a running total and not a delta");
    }

    @Test
    public void progressMonitorUnknownTotal() throws IOException {
        TrackingOutputStream out = new TrackingOutputStream();
        RecordingMonitor monitor = new RecordingMonitor();

        OkHTTPCall.send(get("chunked").setOutputStream(out, false).setProgressMonitor(monitor));

        assertArrayEquals(PAYLOAD, out.toByteArray());
        assertFalse(monitor.updates.isEmpty(), "the monitor must be notified");
        for (long[] update : monitor.updates) {
            assertEquals(-1, update[1], "max is -1 when the length is not announced");
        }
        assertEquals(PAYLOAD.length, monitor.last(), "the last update is the full size");
    }

    @Test
    public void errorAsExceptionKeepsBodyOutOfTheStream() {
        TrackingOutputStream out = new TrackingOutputStream();
        RecordingMonitor monitor = new RecordingMonitor();
        HTTPMessageConfigInterface hmci = get("missing").setOutputStream(out, true).setProgressMonitor(monitor);

        HTTPCallException e = assertThrows(HTTPCallException.class, () -> OkHTTPCall.send(hmci));

        assertEquals(404, e.getResponseData().getStatus());
        assertEquals(NOT_FOUND_BODY, e.getResponseData().getDataAsString(), "the error body stays in the exception");
        assertEquals(0, out.size(), "nothing is written to the stream on error");
        assertTrue(monitor.updates.isEmpty(), "the monitor is not notified on error");        assertTrue(out.closed, "auto close applies on error too");
    }

    @Test
    public void errorAsResponseKeepsBodyOutOfTheStream() throws IOException {
        TrackingOutputStream out = new TrackingOutputStream();
        HTTPMessageConfigInterface hmci = get("missing").setOutputStream(out, false);
        hmci.setHTTPErrorAsException(false);

        HTTPResponseData hrd = OkHTTPCall.send(hmci);

        assertEquals(404, hrd.getStatus());
        assertEquals(NOT_FOUND_BODY, hrd.getDataAsString(), "the error body is returned in memory");
        assertEquals(0, out.size(), "nothing is written to the stream on error");
        assertFalse(out.closed, "the stream stays open without auto close");
    }

    @Test
    public void nullOutputStreamRemovesIt() throws IOException {
        TrackingOutputStream out = new TrackingOutputStream();
        HTTPMessageConfigInterface hmci = get("file").setOutputStream(out, true);
        hmci.setOutputStream(null, true);

        HTTPResponseData hrd = OkHTTPCall.send(hmci);

        assertArrayEquals(PAYLOAD, hrd.getData(), "without a stream the body is back in memory");
        assertEquals(0, out.size());
        assertFalse(out.closed);
    }
}
