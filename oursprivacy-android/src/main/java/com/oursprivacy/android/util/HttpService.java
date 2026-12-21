package com.oursprivacy.android.util;

import static com.oursprivacy.android.util.OPConstants.URL.OURSPRIVACY_API;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

/**
 * Posts JSON bodies to the ingest endpoint. Not thread-safe; the SDK serializes
 * all calls through {@code AnalyticsMessages.Worker}.
 */
public final class HttpService implements RemoteService {

    private final boolean mShouldGzip;
    // Set on a background thread by checkIsOursPrivacyBlocked(); read by the flush worker.
    private static volatile boolean sIsOursPrivacyBlocked;
    private static final String DEFAULT_HOST = hostOf(OURSPRIVACY_API);

    private static final int MIN_UNAVAILABLE_HTTP_RESPONSE_CODE = HttpURLConnection.HTTP_INTERNAL_ERROR;
    private static final int MAX_UNAVAILABLE_HTTP_RESPONSE_CODE = 599;

    public HttpService(boolean shouldGzipRequestPayload) {
        mShouldGzip = shouldGzipRequestPayload;
    }

    public HttpService() {
        this(false);
    }

    @Override
    public void checkIsOursPrivacyBlocked() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    final InetAddress addr = InetAddress.getByName(DEFAULT_HOST);
                    sIsOursPrivacyBlocked = addr.isLoopbackAddress() || addr.isAnyLocalAddress();
                    if (sIsOursPrivacyBlocked) {
                        OPLog.v(LOGTAG, "AdBlocker is enabled. Won't be able to use OursPrivacy services.");
                    }
                } catch (Exception ignored) {}
            }
        }).start();
    }

    @SuppressLint("MissingPermission")
    @SuppressWarnings({"MissingPermission", "deprecation"})
    @Override
    public boolean isOnline(Context context, OfflineMode offlineMode) {
        if (isOfflineMode(offlineMode)) return false;
        try {
            final ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            final NetworkInfo netInfo = cm.getActiveNetworkInfo();
            if (netInfo == null) return true;
            return netInfo.isConnectedOrConnecting();
        } catch (final SecurityException e) {
            // ACCESS_NETWORK_STATE not granted — assume online and let the request fail naturally.
            return true;
        }
    }

    private boolean isOfflineMode(OfflineMode offlineMode) {
        try {
            return offlineMode != null && offlineMode.isOffline();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * POSTs {@code body} as {@code application/json} to {@code endpointUrl}.
     * {@code params} is ignored — the canonical ingest endpoint takes a JSON body, not form params.
     */
    @Override
    public byte[] performRequest(String endpointUrl,
                                 ProxyServerInteractor interactor,
                                 Map<String, Object> params,
                                 String body,
                                 SSLSocketFactory socketFactory)
            throws ServiceUnavailableException, IOException {
        return performRequest(endpointUrl, interactor, params, body, socketFactory,
                new RequestCancellation());
    }

    @Override
    public byte[] performRequest(String endpointUrl,
                                 ProxyServerInteractor interactor,
                                 Map<String, Object> params,
                                 String body,
                                 SSLSocketFactory socketFactory,
                                 RequestCancellation cancellation)
            throws ServiceUnavailableException, IOException {
        OPLog.v(LOGTAG, "Attempting request");
        if (body == null) {
            throw new IOException("HttpService.performRequest called with null body");
        }
        // The DNS check only covers the default host. A custom serverURL (a first-party proxy) is how
        // apps get past a blocked default host, so it is always attempted.
        if (sIsOursPrivacyBlocked && isDefaultHost(endpointUrl)) {
            OPLog.v(LOGTAG, "Default ingest host is blocked; keeping events queued.");
            return null;
        }

        byte[] response = null;
        int retries = 0;
        boolean succeeded = false;

        // Workaround for a known HttpURLConnection bug where stale connections cause spurious EOFExceptions.
        while (retries < 3 && !succeeded) {
            checkNotCancelled(cancellation);
            OutputStream out = null;
            HttpURLConnection connection = null;
            boolean responseReaderOwnsConnection = false;
            try {
                final URL url = new URL(endpointUrl);
                connection = (HttpURLConnection) url.openConnection();
                final HttpURLConnection activeConnection = connection;
                cancellation.setOnCancel(activeConnection::disconnect);
                checkNotCancelled(cancellation);
                if (socketFactory != null && connection instanceof HttpsURLConnection) {
                    ((HttpsURLConnection) connection).setSSLSocketFactory(socketFactory);
                }

                if (interactor != null && isProxyRequest(endpointUrl)) {
                    final Map<String, String> headers = interactor.getProxyRequestHeaders();
                    if (headers != null) {
                        for (Map.Entry<String, String> e : headers.entrySet()) {
                            connection.setRequestProperty(e.getKey(), e.getValue());
                        }
                    }
                }

                connection.setConnectTimeout(2000);
                connection.setReadTimeout(30000);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setRequestProperty("Accept", "application/json");

                // Headers are fixed once the output stream opens.
                if (mShouldGzip) connection.setRequestProperty("Content-Encoding", "gzip");

                final byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                out = connection.getOutputStream();
                checkNotCancelled(cancellation);
                if (mShouldGzip) {
                    final GZIPOutputStream gz = new GZIPOutputStream(new BufferedOutputStream(out));
                    gz.write(payload);
                    gz.flush();
                    gz.close();
                } else {
                    out.write(payload);
                    out.flush();
                }
                out.close();
                out = null;
                checkNotCancelled(cancellation);

                // The request body is complete before the reader owns the connection; cancellation must not wait for disconnect().
                cancellation.setOnCancel(null);
                checkNotCancelled(cancellation);
                final HttpURLConnection responseConnection = connection;
                final AtomicReference<Integer> proxyResponseCode = new AtomicReference<>();
                FutureTask<byte[]> reader = new FutureTask<>(() -> {
                    try {
                        final int status = responseConnection.getResponseCode();
                        if (interactor != null && isProxyRequest(endpointUrl)) {
                            proxyResponseCode.set(status);
                        }
                        // Only a 2xx acknowledges a batch. An unfollowed redirect (for example http to
                        // https) has an empty body that would otherwise count as an acknowledgment.
                        if (status >= 300 && status < 400) throw new HttpStatusException(status);
                        try (InputStream in = responseConnection.getInputStream()) {
                            return slurp(in);
                        }
                    } catch (IOException e) {
                        if (!cancellation.isCancelled()
                                && responseConnection.getResponseCode() >= MIN_UNAVAILABLE_HTTP_RESPONSE_CODE
                                && responseConnection.getResponseCode() <= MAX_UNAVAILABLE_HTTP_RESPONSE_CODE) {
                            throw new ServiceUnavailableException("Service Unavailable",
                                    responseConnection.getHeaderField("Retry-After"));
                        }
                        if (!cancellation.isCancelled()) {
                            int status = responseConnection.getResponseCode();
                            if (status >= 400 && status < 500) throw new HttpStatusException(status);
                        }
                        throw e;
                    } finally {
                        responseConnection.disconnect();
                    }
                });
                Thread responseThread = new Thread(reader, "com.oursprivacy.android.HttpResponse");
                responseThread.setDaemon(true);
                responseThread.start();
                responseReaderOwnsConnection = true;
                try {
                    response = awaitResponse(reader, cancellation);
                } finally {
                    if (interactor != null && !cancellation.isCancelled()) {
                        Integer code = proxyResponseCode.get();
                        if (code != null) interactor.onProxyResponse(endpointUrl, code);
                    }
                }
                checkNotCancelled(cancellation);
                succeeded = true;
            } catch (final EOFException e) {
                OPLog.d(LOGTAG, "Stale connection; retrying.");
                retries++;
            } catch (final IOException e) {
                checkNotCancelled(cancellation);
                if (!responseReaderOwnsConnection && connection != null
                        && connection.getResponseCode() >= MIN_UNAVAILABLE_HTTP_RESPONSE_CODE
                        && connection.getResponseCode() <= MAX_UNAVAILABLE_HTTP_RESPONSE_CODE) {
                    throw new ServiceUnavailableException("Service Unavailable",
                            connection.getHeaderField("Retry-After"));
                }
                throw e;
            } catch (final RuntimeException e) {
                if (cancellation.isCancelled()) throw new IOException("Request cancelled", e);
                throw e;
            } finally {
                if (out != null) try { out.close(); } catch (IOException ignored) {}
                if (connection != null && !responseReaderOwnsConnection) connection.disconnect();
                cancellation.setOnCancel(null);
            }
        }

        if (retries >= 3) {
            OPLog.v(LOGTAG, "Could not connect to OursPrivacy service after three retries.");
        }
        checkNotCancelled(cancellation);
        return response;
    }

    private static void checkNotCancelled(RequestCancellation cancellation) throws IOException {
        if (cancellation.isCancelled()) throw new IOException("Request cancelled");
    }

    /** True when the endpoint's host is the default ingest host, whatever its scheme, path or query. */
    private static boolean isDefaultHost(String endpointUrl) {
        final String host = hostOf(endpointUrl);
        return host != null && host.equalsIgnoreCase(DEFAULT_HOST);
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isProxyRequest(String endpointUrl) {
        return !endpointUrl.toLowerCase().contains(OURSPRIVACY_API.toLowerCase());
    }

    private static byte[] awaitResponse(FutureTask<byte[]> reader,
                                        RequestCancellation cancellation)
            throws ServiceUnavailableException, IOException {
        while (true) {
            checkNotCancelled(cancellation);
            try {
                return reader.get(100, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                continue;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while reading response", e);
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof ServiceUnavailableException) {
                    throw (ServiceUnavailableException) cause;
                }
                if (cause instanceof IOException) throw (IOException) cause;
                if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                throw new IOException("Unable to read response", cause);
            }
        }
    }

    private static byte[] slurp(InputStream in) throws IOException {
        final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        final byte[] data = new byte[8192];
        int n;
        while ((n = in.read(data, 0, data.length)) != -1) {
            buf.write(data, 0, n);
        }
        return buf.toByteArray();
    }

    private static final String LOGTAG = "OursPrivacy.Http";
}
