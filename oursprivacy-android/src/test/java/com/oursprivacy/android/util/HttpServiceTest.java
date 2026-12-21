package com.oursprivacy.android.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;

public class HttpServiceTest {
    @Test
    public void permanentClientFailurePreservesHttpStatusForQueueDisposition() throws Exception {
        ExecutorService threads = Executors.newSingleThreadExecutor();
        try (ServerSocket listener = new ServerSocket(0)) {
            Future<?> server = threads.submit(() -> {
                try (Socket socket = listener.accept()) {
                    BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                    String line;
                    while ((line = input.readLine()) != null && !line.isEmpty()) {}
                    socket.getOutputStream().write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n"
                            .getBytes(StandardCharsets.UTF_8));
                    socket.getOutputStream().flush();
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            try {
                new HttpService().performRequest("http://127.0.0.1:" + listener.getLocalPort()
                        + "/ingest", null, null, "{}", null);
                throw new AssertionError("HTTP 400 must report status");
            } catch (RemoteService.HttpStatusException e) {
                assertEquals(400, e.getStatusCode());
            }
            server.get(5, TimeUnit.SECONDS);
        } finally { threads.shutdownNow(); }
    }

    @Test
    public void unfollowedRedirectIsNotAnAcknowledgment() throws Exception {
        // A proxy that upgrades http to https answers with an empty 3xx. HttpURLConnection doesn't
        // follow a redirect across protocols, so the empty body must not acknowledge the batch.
        for (String status : new String[]{"301 Moved Permanently", "308 Permanent Redirect"}) {
            ExecutorService threads = Executors.newSingleThreadExecutor();
            try (ServerSocket listener = new ServerSocket(0)) {
                Future<?> server = threads.submit(() -> {
                    try (Socket socket = listener.accept()) {
                        BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                        String line;
                        while ((line = input.readLine()) != null && !line.isEmpty()) {}
                        socket.getOutputStream().write(("HTTP/1.1 " + status
                                + "\r\nLocation: https://127.0.0.1:" + listener.getLocalPort() + "/ingest"
                                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                .getBytes(StandardCharsets.UTF_8));
                        socket.getOutputStream().flush();
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
                try {
                    byte[] response = new HttpService().performRequest("http://127.0.0.1:"
                            + listener.getLocalPort() + "/ingest", null, null, "{}", null);
                    throw new AssertionError("HTTP " + status + " returned "
                            + (response == null ? "null" : response.length + " bytes") + " as success");
                } catch (RemoteService.HttpStatusException e) {
                    assertEquals(Integer.parseInt(status.substring(0, 3)), e.getStatusCode());
                }
                server.get(5, TimeUnit.SECONDS);
            } finally { threads.shutdownNow(); }
        }
    }

    @Test
    public void responseHeadersCanArriveAfterOneSecond() throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try (ServerSocket listener = new ServerSocket(0)) {
            Future<?> server = threads.submit(() -> {
                try (Socket socket = listener.accept()) {
                    BufferedReader input = new BufferedReader(
                            new InputStreamReader(socket.getInputStream()));
                    String line;
                    while ((line = input.readLine()) != null && !line.isEmpty()) {}
                    Thread.sleep(2_000);
                    socket.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes(StandardCharsets.UTF_8));
                    socket.getOutputStream().flush();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            AtomicReference<Thread> requestThread = new AtomicReference<>();
            AtomicInteger callbackCode = new AtomicInteger();
            ProxyServerInteractor proxy = new ProxyServerInteractor() {
                @Override public Map<String, String> getProxyRequestHeaders() {
                    return Collections.emptyMap();
                }
                @Override public void onProxyResponse(String path, int code) {
                    assertEquals(requestThread.get(), Thread.currentThread());
                    callbackCode.set(code);
                }
            };
            Future<byte[]> request = threads.submit(() -> {
                requestThread.set(Thread.currentThread());
                return new HttpService().performRequest(
                        "http://127.0.0.1:" + listener.getLocalPort() + "/ingest",
                        proxy, null, "{}", null, new RemoteService.RequestCancellation());
            });
            assertArrayEquals("ok".getBytes(StandardCharsets.UTF_8), request.get(5, TimeUnit.SECONDS));
            assertEquals(200, callbackCode.get());
            server.get(5, TimeUnit.SECONDS);
        } finally {
            threads.shutdownNow();
        }
    }

    @Test
    public void responseBodyCanPauseLongerThanCancellationPoll() throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try (ServerSocket listener = new ServerSocket(0)) {
            Future<?> server = threads.submit(() -> {
                try (Socket socket = listener.accept()) {
                    BufferedReader input = new BufferedReader(
                            new InputStreamReader(socket.getInputStream()));
                    String line;
                    while ((line = input.readLine()) != null && !line.isEmpty()) {}
                    socket.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\na".getBytes(StandardCharsets.UTF_8));
                    socket.getOutputStream().flush();
                    Thread.sleep(2_000);
                    socket.getOutputStream().write('b');
                    socket.getOutputStream().flush();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            Future<byte[]> request = threads.submit(() -> new HttpService().performRequest(
                    "http://127.0.0.1:" + listener.getLocalPort() + "/ingest",
                    null, null, "{}", null, new RemoteService.RequestCancellation()));
            assertArrayEquals("ab".getBytes(StandardCharsets.UTF_8), request.get(5, TimeUnit.SECONDS));
            server.get(5, TimeUnit.SECONDS);
        } finally {
            threads.shutdownNow();
        }
    }

    @Test
    public void cancellationReturnsWithoutWaitingForActiveResponse() throws Exception {
        CountDownLatch requestReceived = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try (ServerSocket listener = new ServerSocket(0)) {
            Future<?> server = threads.submit(() -> {
                try (Socket socket = listener.accept()) {
                    BufferedReader input = new BufferedReader(
                            new InputStreamReader(socket.getInputStream()));
                    String line;
                    while ((line = input.readLine()) != null && !line.isEmpty()) {}
                    socket.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 1000000\r\n\r\n".getBytes());
                    socket.getOutputStream().flush();
                    requestReceived.countDown();
                    releaseServer.await(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            RemoteService.RequestCancellation cancellation =
                    new RemoteService.RequestCancellation();
            Future<?> request = threads.submit(() -> {
                try {
                    new HttpService().performRequest(
                            "http://127.0.0.1:" + listener.getLocalPort() + "/ingest",
                            null, null, "{}", null, cancellation);
                    throw new AssertionError("request unexpectedly completed");
                } catch (IOException expected) {
                    if (!cancellation.isCancelled()) throw new AssertionError(expected);
                } catch (RemoteService.ServiceUnavailableException e) {
                    throw new AssertionError(e);
                }
            });
            assertTrue(requestReceived.await(3, TimeUnit.SECONDS));
            long started = System.nanoTime();
            cancellation.cancel();
            request.get(3, TimeUnit.SECONDS);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            System.out.println("Task11 HTTP cancellation latency: " + elapsedMs + " ms");
            assertTrue("cancellation took " + elapsedMs + " ms", elapsedMs < 2_000);
            releaseServer.countDown();
            server.get(3, TimeUnit.SECONDS);
        } finally {
            releaseServer.countDown();
            threads.shutdownNow();
        }
    }

    @Test
    public void gzipRequestsAreLabelledAndReadable() throws Exception {
        String body = "{\"event\":\"caf\u00e9\"}";
        ExecutorService threads = Executors.newSingleThreadExecutor();
        try (ServerSocket listener = new ServerSocket(0)) {
            Future<String> received = threads.submit(() -> {
                try (Socket socket = listener.accept()) {
                    DataInputStream input = new DataInputStream(socket.getInputStream());
                    StringBuilder headers = new StringBuilder();
                    while (headers.indexOf("\r\n\r\n") < 0) headers.append((char) input.readByte());
                    String head = headers.toString().toLowerCase();
                    assertTrue(head, head.contains("content-encoding: gzip"));
                    byte[] payload = new byte[Integer.parseInt(
                            head.split("content-length: ")[1].split("\r\n")[0])];
                    input.readFully(payload);
                    socket.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes(StandardCharsets.UTF_8));
                    socket.getOutputStream().flush();
                    return new String(new GZIPInputStream(new ByteArrayInputStream(payload))
                            .readAllBytes(), StandardCharsets.UTF_8);
                }
            });
            assertArrayEquals("ok".getBytes(StandardCharsets.UTF_8), new HttpService(true).performRequest(
                    "http://127.0.0.1:" + listener.getLocalPort() + "/ingest", null, null, body, null));
            assertEquals(body, received.get(5, TimeUnit.SECONDS));
        } finally {
            threads.shutdownNow();
        }
    }
}
