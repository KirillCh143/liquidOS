package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaDataSource;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Local patch, not upstream: fast, resilient HTTPS {@link MediaDataSource} for Apple's aerial streams.
 *
 * <p>Android's built-in {@code MediaHTTPConnection} uses a 30-second connect/read timeout and has no way to skip
 * broken CDN edge nodes: when {@code sylvan.apple.com} resolves to an edge IP that drops TLS handshakes, playback
 * stalls for 30-40+ seconds or fails completely. On top of that, Apple's {@code .mov} files place the {@code moov}
 * atom at the end of the file (150-700 MB), forcing three separate Range requests before the first frame decodes.
 *
 * <p>This data source:
 * <ul>
 *   <li>Uses short TCP connect (2.5 s) and TLS handshake (2.5 s) timeouts and fails over immediately to the next
 *       IP, putting failing IPs into a temporary cooldown map.</li>
 *   <li>Remembers verified working IPs across launches and falls back to public UDP DNS (1.1.1.1 / 8.8.8.8) when
 *       the local resolver returns only broken edge IPs. Every connection still validates the full TLS chain
 *       (system roots + bundled {@code apple_root_ca.pem}) and strict hostname verification.</li>
 *   <li>Caches the initial 64 KB header and the trailing {@code moov} atom (up to 4 MB) over a single warm HTTP/1.1
 *       keep-alive TLS socket, then streams {@code mdat} continuously.</li>
 *   <li>Unblocks any in-flight I/O immediately on {@link #close()} by closing the active socket.</li>
 * </ul>
 */
final class AerialDataSource extends MediaDataSource {

    private static final String TAG = "AerialDataSource";
    private static final String PREFS = "aerial_net";
    private static final String KEY_GOOD_IPS = "good_ips";

    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int HANDSHAKE_TIMEOUT_MS = 2500;
    private static final int READ_TIMEOUT_MS = 8000;
    private static final int DNS_TIMEOUT_MS = 1500;
    private static final long BAD_IP_TTL_MS = 10 * 60_000L;

    private static final int HEAD_CACHE_SIZE = 64 * 1024;
    private static final int MIN_TAIL_FETCH = 512 * 1024;
    private static final int TAIL_CACHE_MAX = 4 * 1024 * 1024;
    private static final int SOCKET_BUF_SIZE = 64 * 1024;
    private static final int MAX_SKIP_BYTES = 32 * 1024;
    private static final int MAX_GOOD_IPS = 4;
    private static final int MAX_REDIRECTS = 3;
    private static final String[] FALLBACK_DNS = {"1.1.1.1", "8.8.8.8"};

    private static final ConcurrentHashMap<String, Long> BAD_IPS = new ConcurrentHashMap<>();
    private static final Object GOOD_IPS_LOCK = new Object();
    private static List<String> goodIpsCache;

    private static final Object SSL_LOCK = new Object();
    private static volatile SSLSocketFactory cachedSslFactory;

    private final Context appContext;
    private final Object ioLock = new Object();
    private String currentUrl;
    private String preferredIp;

    private volatile boolean closed;
    private volatile Socket activeSocket;

    private SSLSocket socket;
    private BufferedInputStream in;
    private OutputStream out;
    private boolean keepAlive;
    private boolean streamOpen;
    private long streamPos;
    private long streamRemaining;

    private long totalSize = -1;
    private byte[] headBuf;
    private byte[] tailBuf;
    private long tailStart = -1;

    AerialDataSource(Context context, String url) {
        this.appContext = context.getApplicationContext();
        this.currentUrl = url;
    }

    @Override
    public long getSize() throws IOException {
        synchronized (ioLock) {
            if (closed) throw new IOException("Closed");
            ensureInitialized();
            return totalSize;
        }
    }

    @Override
    public int readAt(long position, byte[] buffer, int offset, int size) throws IOException {
        synchronized (ioLock) {
            if (closed) throw new IOException("Closed");
            if (size <= 0) return 0;
            ensureInitialized();
            if (totalSize >= 0 && position >= totalSize) return -1;

            int want = totalSize >= 0 ? (int) Math.min(size, totalSize - position) : size;
            if (want <= 0) return -1;

            if (headBuf != null && position < headBuf.length) {
                int avail = headBuf.length - (int) position;
                int n = Math.min(want, avail);
                System.arraycopy(headBuf, (int) position, buffer, offset, n);
                return n;
            }

            if (tailBuf != null && position >= tailStart && position < tailStart + tailBuf.length) {
                int rel = (int) (position - tailStart);
                int n = Math.min(want, tailBuf.length - rel);
                System.arraycopy(tailBuf, rel, buffer, offset, n);
                return n;
            }

            // Apple's aerial .mov files place the moov atom at the end of the file, and Android's extractor sniffers
            // also probe the last 128 bytes (ID3v1) before MPEG4Extractor reads moov. Fetch at least 512 KB from EOF
            // on the first tail probe (and extend backwards if a larger moov sits earlier) so every tail/moov read
            // is served from memory over the same warm keep-alive TLS socket.
            if (totalSize > HEAD_CACHE_SIZE && position >= totalSize - TAIL_CACHE_MAX
                    && (tailBuf == null || position < tailStart)) {
                long fetchStart = Math.max(HEAD_CACHE_SIZE, Math.min(position, totalSize - MIN_TAIL_FETCH));
                long fetchEnd = tailBuf == null ? totalSize : tailStart;
                long fetchLen = fetchEnd - fetchStart;
                if (fetchLen > 0 && fetchLen <= TAIL_CACHE_MAX) {
                    if (streamOpen) closeSocketLocked();
                    HttpResponse resp = sendRangeRequest(fetchStart, fetchEnd - 1);
                    if (resp.status == 206 && resp.contentLength == fetchLen) {
                        byte[] chunk = readExact((int) fetchLen);
                        streamOpen = false;
                        streamRemaining = 0;
                        if (!keepAlive) closeSocketLocked();
                        if (tailBuf == null) {
                            tailBuf = chunk;
                        } else {
                            byte[] merged = new byte[chunk.length + tailBuf.length];
                            System.arraycopy(chunk, 0, merged, 0, chunk.length);
                            System.arraycopy(tailBuf, 0, merged, chunk.length, tailBuf.length);
                            tailBuf = merged;
                        }
                        tailStart = fetchStart;
                        int rel = (int) (position - tailStart);
                        int n = Math.min(want, tailBuf.length - rel);
                        System.arraycopy(tailBuf, rel, buffer, offset, n);
                        return n;
                    }
                    if (resp.status != 206) closeSocketLocked();
                }
            }

            for (int attempt = 0; attempt < 2; attempt++) {
                if (closed) throw new IOException("Closed");
                try {
                    ensureStreamAt(position);
                    int toRead = want;
                    if (streamRemaining >= 0 && toRead > streamRemaining) {
                        toRead = (int) streamRemaining;
                    }
                    if (toRead <= 0) return -1;
                    int n = in.read(buffer, offset, toRead);
                    if (n > 0) {
                        streamPos += n;
                        if (streamRemaining > 0) {
                            streamRemaining -= n;
                            if (streamRemaining == 0) {
                                streamOpen = false;
                                if (!keepAlive) closeSocketLocked();
                            }
                        }
                        return n;
                    }
                    // Unexpected EOF before totalSize: drop socket and retry once.
                    closeSocketLocked();
                    if (totalSize >= 0 && position >= totalSize) return -1;
                } catch (IOException e) {
                    closeSocketLocked();
                    if (closed || attempt == 1) throw e;
                }
            }
            return -1;
        }
    }

    @Override
    public void close() {
        closed = true;
        closeQuietly(activeSocket);
        activeSocket = null;
        synchronized (ioLock) {
            closeSocketLocked();
            headBuf = null;
            tailBuf = null;
        }
    }

    // ---- HTTP/1.1 framing & streaming ------------------------------------------------------------

    private void ensureInitialized() throws IOException {
        if (totalSize >= 0) return;
        HttpResponse resp = sendRangeRequest(0, HEAD_CACHE_SIZE - 1);
        if (resp.status == 206) {
            long parsedTotal = parseTotalSize(resp.contentRange, resp.contentLength);
            if (parsedTotal <= 0) throw new IOException("Missing Content-Range total size");
            int len = (int) Math.min(resp.contentLength, HEAD_CACHE_SIZE);
            byte[] head = readExact(len);
            if (resp.contentLength > len) {
                streamOpen = true;
                streamPos = len;
                streamRemaining = resp.contentLength - len;
            } else {
                streamOpen = false;
                streamRemaining = 0;
                if (!keepAlive) closeSocketLocked();
            }
            totalSize = parsedTotal;
            headBuf = head;
        } else if (resp.status == 200) {
            totalSize = resp.contentLength;
            int len = totalSize > 0 ? (int) Math.min(totalSize, HEAD_CACHE_SIZE) : HEAD_CACHE_SIZE;
            byte[] head = readUpTo(len);
            headBuf = head;
            streamPos = head.length;
            if (totalSize >= 0) {
                streamRemaining = totalSize - head.length;
                streamOpen = streamRemaining > 0;
                if (!streamOpen && !keepAlive) closeSocketLocked();
            } else {
                streamRemaining = -1;
                streamOpen = true;
            }
        } else {
            closeSocketLocked();
            throw new IOException("HTTP " + resp.status);
        }
    }

    private void ensureStreamAt(long position) throws IOException {
        if (streamOpen && socket != null) {
            if (streamPos == position) return;
            long delta = position - streamPos;
            if (delta > 0 && delta <= MAX_SKIP_BYTES && (streamRemaining < 0 || delta < streamRemaining)) {
                skipExact(delta);
                streamPos += delta;
                if (streamRemaining > 0) streamRemaining -= delta;
                return;
            }
            // Active response body still has unread bytes; close socket cleanly before seeking.
            closeSocketLocked();
        }
        HttpResponse resp = sendRangeRequest(position, -1);
        if (resp.status == 206) {
            if (totalSize < 0) {
                long parsed = parseTotalSize(resp.contentRange, resp.contentLength);
                if (parsed > 0) totalSize = parsed;
            }
            streamPos = position;
            streamRemaining = resp.contentLength;
            streamOpen = streamRemaining != 0;
        } else if (resp.status == 200 && position == 0) {
            if (totalSize < 0) totalSize = resp.contentLength;
            streamPos = 0;
            streamRemaining = resp.contentLength;
            streamOpen = streamRemaining != 0;
        } else {
            closeSocketLocked();
            throw new IOException("Unexpected HTTP " + resp.status + " for range " + position);
        }
    }

    private HttpResponse sendRangeRequest(long start, long endInclusive) throws IOException {
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            URL u = new URL(currentUrl);
            if (!"https".equalsIgnoreCase(u.getProtocol())) {
                throw new IOException("Unsupported scheme: " + u.getProtocol());
            }
            String host = u.getHost();
            int port = u.getPort() > 0 ? u.getPort() : 443;
            String path = u.getFile().isEmpty() ? "/" : u.getFile();

            HttpResponse resp = executeOnce(host, port, path, start, endInclusive);
            if (resp.status == 301 || resp.status == 302 || resp.status == 307 || resp.status == 308) {
                closeSocketLocked();
                if (resp.location == null || resp.location.isEmpty()) {
                    throw new IOException("Redirect without Location");
                }
                URL next = new URL(u, resp.location);
                if (!"https".equalsIgnoreCase(next.getProtocol())) {
                    throw new IOException("Refusing non-HTTPS redirect");
                }
                currentUrl = next.toString();
                continue;
            }
            return resp;
        }
        throw new IOException("Too many redirects");
    }

    private HttpResponse executeOnce(String host, int port, String path, long start, long endInclusive)
            throws IOException {
        // If we already hold a warm keep-alive socket, try it first; if the server closed it while idle,
        // transparently open a fresh socket and retry once.
        for (int attempt = 0; attempt < 2; attempt++) {
            if (closed) throw new IOException("Closed");
            boolean reused = socket != null && !socket.isClosed() && !streamOpen;
            if (!reused) {
                closeSocketLocked();
                SSLSocket s = connectWithFailover(host, port);
                socket = s;
                in = new BufferedInputStream(s.getInputStream(), SOCKET_BUF_SIZE);
                out = s.getOutputStream();
            }
            try {
                String range = endInclusive >= start
                        ? "bytes=" + start + "-" + endInclusive
                        : "bytes=" + start + "-";
                String req = "GET " + path + " HTTP/1.1\r\n"
                        + "Host: " + host + "\r\n"
                        + "Range: " + range + "\r\n"
                        + "Connection: keep-alive\r\n"
                        + "User-Agent: AppleCoreMedia/1.0\r\n\r\n";
                out.write(req.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                HttpResponse resp = readResponseHeaders();
                if (resp != null) {
                    keepAlive = resp.keepAlive;
                    return resp;
                }
                // Server closed an idle keep-alive socket before sending a status line.
                closeSocketLocked();
                if (!reused) throw new EOFException("Empty HTTP response");
            } catch (IOException e) {
                closeSocketLocked();
                if (closed || !reused) throw e;
            }
        }
        throw new IOException("Request failed");
    }

    private HttpResponse readResponseHeaders() throws IOException {
        String statusLine = readHeaderLine(in);
        if (statusLine == null) return null;
        int sp1 = statusLine.indexOf(' ');
        if (sp1 < 0) throw new IOException("Malformed status line: " + statusLine);
        int sp2 = statusLine.indexOf(' ', sp1 + 1);
        String codeStr = sp2 > sp1 ? statusLine.substring(sp1 + 1, sp2) : statusLine.substring(sp1 + 1);
        int status;
        try {
            status = Integer.parseInt(codeStr.trim());
        } catch (NumberFormatException e) {
            throw new IOException("Bad HTTP status: " + statusLine);
        }

        long contentLength = -1;
        String contentRange = null;
        String location = null;
        boolean ka = true;

        String line;
        while ((line = readHeaderLine(in)) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String name = line.substring(0, colon).trim().toLowerCase(Locale.US);
            String value = line.substring(colon + 1).trim();
            switch (name) {
                case "content-length":
                    try {
                        contentLength = Long.parseLong(value);
                    } catch (NumberFormatException ignored) {
                    }
                    break;
                case "content-range":
                    contentRange = value;
                    break;
                case "location":
                    location = value;
                    break;
                case "connection":
                    if (value.toLowerCase(Locale.US).contains("close")) ka = false;
                    break;
                default:
                    break;
            }
        }
        return new HttpResponse(status, contentLength, contentRange, location, ka);
    }

    private static String readHeaderLine(InputStream input) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(128);
        int b;
        boolean any = false;
        while ((b = input.read()) != -1) {
            any = true;
            if (b == '\n') break;
            if (b != '\r') line.write(b);
            if (line.size() > 8192) throw new IOException("Header line too long");
        }
        if (!any) return null;
        return new String(line.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private byte[] readExact(int len) throws IOException {
        byte[] buf = new byte[len];
        int pos = 0;
        while (pos < len) {
            int n = in.read(buf, pos, len - pos);
            if (n < 0) throw new EOFException("Unexpected EOF at " + pos + "/" + len);
            pos += n;
        }
        return buf;
    }

    private byte[] readUpTo(int maxLen) throws IOException {
        byte[] buf = new byte[maxLen];
        int pos = 0;
        while (pos < maxLen) {
            int n = in.read(buf, pos, maxLen - pos);
            if (n < 0) break;
            pos += n;
        }
        if (pos == maxLen) return buf;
        byte[] trimmed = new byte[pos];
        System.arraycopy(buf, 0, trimmed, 0, pos);
        return trimmed;
    }

    private void skipExact(long count) throws IOException {
        byte[] scratch = new byte[4096];
        long left = count;
        while (left > 0) {
            int n = in.read(scratch, 0, (int) Math.min(scratch.length, left));
            if (n < 0) throw new EOFException("EOF while skipping");
            left -= n;
        }
    }

    private void closeSocketLocked() {
        streamOpen = false;
        streamRemaining = 0;
        SSLSocket s = socket;
        socket = null;
        in = null;
        out = null;
        if (s != null) {
            if (activeSocket == s) activeSocket = null;
            closeQuietly(s);
        }
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    // ---- Fast IP failover, bad-IP cooldown, fallback DNS, TLS ------------------------------------

    private SSLSocket connectWithFailover(String host, int port) throws IOException {
        long now = System.currentTimeMillis();
        List<String> systemIps = resolveSystemIps(host);
        List<String> cachedGood = getGoodIps(appContext);
        if (preferredIp != null) {
            List<String> boosted = new ArrayList<>(cachedGood.size() + 1);
            boosted.add(preferredIp);
            boosted.addAll(cachedGood);
            cachedGood = boosted;
        }

        List<String> candidates = orderCandidates(systemIps, cachedGood, BAD_IPS, now);
        Set<String> tried = new LinkedHashSet<>();

        SSLSocket connected = tryCandidates(host, port, candidates, tried);
        if (connected != null) return connected;

        // If system DNS + cached IPs all failed (e.g. cold start when local DNS handed out a broken edge IP),
        // ask public UDP DNS (1.1.1.1 / 8.8.8.8) for fresh A records and try any untried ones.
        if (!closed) {
            List<String> fallbackIps = resolveFallbackDns(host);
            List<String> fresh = orderCandidates(fallbackIps, Collections.emptyList(), BAD_IPS, System.currentTimeMillis());
            connected = tryCandidates(host, port, fresh, tried);
            if (connected != null) return connected;
        }

        // Last resort: if every system IP was previously blacklisted (e.g. Wi-Fi just came back), try them once.
        if (!closed && !systemIps.isEmpty()) {
            connected = tryCandidates(host, port, systemIps, tried);
            if (connected != null) return connected;
        }

        throw new IOException("All IPs failed for " + host);
    }

    private SSLSocket tryCandidates(String host, int port, List<String> candidates, Set<String> tried)
            throws IOException {
        SSLSocketFactory factory = getSslSocketFactory(appContext);
        for (String ip : candidates) {
            if (closed) throw new IOException("Closed");
            if (!tried.add(ip)) continue;
            long t0 = System.currentTimeMillis();
            Socket raw = null;
            SSLSocket ssl = null;
            try {
                raw = new Socket();
                activeSocket = raw;
                raw.connect(new InetSocketAddress(InetAddress.getByName(ip), port), CONNECT_TIMEOUT_MS);
                if (closed) {
                    closeQuietly(raw);
                    throw new IOException("Closed");
                }
                ssl = (SSLSocket) factory.createSocket(raw, host, port, true);
                activeSocket = ssl;
                SSLParameters params = ssl.getSSLParameters();
                params.setServerNames(Collections.singletonList(new SNIHostName(host)));
                ssl.setSSLParameters(params);
                ssl.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
                ssl.startHandshake();
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
                    throw new SSLPeerUnverifiedException("Hostname mismatch for " + host);
                }
                ssl.setSoTimeout(READ_TIMEOUT_MS);
                BAD_IPS.remove(ip);
                preferredIp = ip;
                recordGoodIp(appContext, ip);
                Log.d(TAG, "Connected to " + host + " via " + ip + " in " + (System.currentTimeMillis() - t0) + " ms");
                return ssl;
            } catch (IOException e) {
                closeQuietly(ssl != null ? ssl : raw);
                if (activeSocket == ssl || activeSocket == raw) activeSocket = null;
                if (closed) throw new IOException("Closed");
                BAD_IPS.put(ip, System.currentTimeMillis() + BAD_IP_TTL_MS);
                Log.w(TAG, "Edge " + ip + " failed for " + host + " after "
                        + (System.currentTimeMillis() - t0) + " ms: " + e.getMessage());
            }
        }
        return null;
    }

    private static List<String> resolveSystemIps(String host) {
        List<String> out = new ArrayList<>();
        try {
            InetAddress[] addrs = InetAddress.getAllByName(host);
            for (InetAddress a : addrs) {
                String ip = a.getHostAddress();
                if (ip != null) out.add(ip);
            }
        } catch (Exception e) {
            Log.w(TAG, "System DNS failed for " + host + ": " + e.getMessage());
        }
        return out;
    }

    private static List<String> resolveFallbackDns(String host) {
        List<String> out = new ArrayList<>();
        Random rng = new Random();
        for (String server : FALLBACK_DNS) {
            try (DatagramSocket sock = new DatagramSocket()) {
                sock.setSoTimeout(DNS_TIMEOUT_MS);
                int txId = rng.nextInt(0xFFFF);
                byte[] query = buildDnsQuery(host, txId);
                InetAddress dnsAddr = InetAddress.getByName(server);
                sock.send(new DatagramPacket(query, query.length, dnsAddr, 53));
                byte[] respBuf = new byte[512];
                DatagramPacket resp = new DatagramPacket(respBuf, respBuf.length);
                sock.receive(resp);
                List<String> ips = parseDnsARecords(respBuf, resp.getLength(), txId);
                for (String ip : ips) {
                    if (!out.contains(ip)) out.add(ip);
                }
                if (!out.isEmpty()) break;
            } catch (Exception e) {
                Log.w(TAG, "Fallback DNS " + server + " failed: " + e.getMessage());
            }
        }
        return out;
    }

    private static List<String> getGoodIps(Context context) {
        synchronized (GOOD_IPS_LOCK) {
            if (goodIpsCache == null) {
                goodIpsCache = new ArrayList<>();
                SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                String saved = sp.getString(KEY_GOOD_IPS, "");
                if (saved != null && !saved.isEmpty()) {
                    for (String part : saved.split(",")) {
                        String trimmed = part.trim();
                        if (!trimmed.isEmpty() && !goodIpsCache.contains(trimmed)) {
                            goodIpsCache.add(trimmed);
                        }
                    }
                }
            }
            return new ArrayList<>(goodIpsCache);
        }
    }

    private static void recordGoodIp(Context context, String ip) {
        if (ip == null || ip.indexOf(':') >= 0) return; // cache IPv4 only
        synchronized (GOOD_IPS_LOCK) {
            List<String> current = getGoodIps(context);
            current.remove(ip);
            current.add(0, ip);
            while (current.size() > MAX_GOOD_IPS) current.remove(current.size() - 1);
            goodIpsCache = current;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < current.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(current.get(i));
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_GOOD_IPS, sb.toString())
                    .apply();
        }
    }

    private static SSLSocketFactory getSslSocketFactory(Context context) throws IOException {
        SSLSocketFactory f = cachedSslFactory;
        if (f != null) return f;
        synchronized (SSL_LOCK) {
            if (cachedSslFactory != null) return cachedSslFactory;
            try {
                KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
                ks.load(null, null);

                // Keep all system roots so any CA rotation on Apple's CDN still works.
                TrustManagerFactory sysTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                sysTmf.init((KeyStore) null);
                int idx = 0;
                for (TrustManager tm : sysTmf.getTrustManagers()) {
                    if (tm instanceof X509TrustManager) {
                        X509Certificate[] issuers = ((X509TrustManager) tm).getAcceptedIssuers();
                        if (issuers != null) {
                            for (X509Certificate cert : issuers) {
                                ks.setCertificateEntry("sys-" + (idx++), cert);
                            }
                        }
                    }
                }

                // Add Apple Root CA, which sylvan.apple.com chains to and Android's store omits.
                try (InputStream ca = context.getResources().openRawResource(R.raw.apple_root_ca)) {
                    CertificateFactory cf = CertificateFactory.getInstance("X.509");
                    ks.setCertificateEntry("apple-root-ca", cf.generateCertificate(ca));
                }

                TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                tmf.init(ks);
                SSLContext sc = SSLContext.getInstance("TLS");
                sc.init(null, tmf.getTrustManagers(), null);
                cachedSslFactory = sc.getSocketFactory();
                return cachedSslFactory;
            } catch (Exception e) {
                throw new IOException("TLS init failed", e);
            }
        }
    }

    // ---- Pure helpers (unit-tested) --------------------------------------------------------------

    /** Parses the total file length from a Content-Range header ("bytes 0-65535/245679439"), or falls back to Content-Length. */
    static long parseTotalSize(String contentRange, long contentLength) {
        if (contentRange != null) {
            int slash = contentRange.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < contentRange.length()) {
                String totalStr = contentRange.substring(slash + 1).trim();
                if (!"*".equals(totalStr)) {
                    try {
                        long v = Long.parseLong(totalStr);
                        if (v >= 0) return v;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return contentLength;
    }

    /**
     * Orders candidate IPs: non-blacklisted verified working IPv4s first (so DNS rotating to a broken edge IP
     * never causes a 2.5 s stall), then fresh system DNS IPv4s, then non-blacklisted IPv6s (deduplicated).
     */
    static List<String> orderCandidates(List<String> systemIps, List<String> cachedGoodIps,
                                        Map<String, Long> badIps, long nowMs) {
        Set<String> v4 = new LinkedHashSet<>();
        Set<String> v6 = new LinkedHashSet<>();
        addFiltered(cachedGoodIps, badIps, nowMs, v4, v6);
        addFiltered(systemIps, badIps, nowMs, v4, v6);
        List<String> out = new ArrayList<>(v4.size() + v6.size());
        out.addAll(v4);
        out.addAll(v6);
        return out;
    }

    private static void addFiltered(List<String> ips, Map<String, Long> badIps, long nowMs,
                                    Set<String> v4, Set<String> v6) {
        if (ips == null) return;
        for (String ip : ips) {
            if (ip == null || ip.isEmpty()) continue;
            Long blockedUntil = badIps == null ? null : badIps.get(ip);
            if (blockedUntil != null && blockedUntil > nowMs) continue;
            if (isIpv4Literal(ip)) v4.add(ip);
            else v6.add(ip);
        }
    }

    static boolean isIpv4Literal(String ip) {
        if (ip == null || ip.indexOf(':') >= 0) return false;
        int dots = 0;
        for (int i = 0; i < ip.length(); i++) {
            char c = ip.charAt(i);
            if (c == '.') dots++;
            else if (c < '0' || c > '9') return false;
        }
        return dots == 3;
    }

    /** Builds an RFC 1035 DNS query packet for an IN A record. */
    static byte[] buildDnsQuery(String host, int txId) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(64);
        buf.write((txId >> 8) & 0xFF);
        buf.write(txId & 0xFF);
        buf.write(0x01); // RD = 1
        buf.write(0x00);
        buf.write(0x00);
        buf.write(0x01); // QDCOUNT = 1
        buf.write(0x00);
        buf.write(0x00); // ANCOUNT = 0
        buf.write(0x00);
        buf.write(0x00); // NSCOUNT = 0
        buf.write(0x00);
        buf.write(0x00); // ARCOUNT = 0
        for (String label : host.split("\\.")) {
            byte[] lb = label.getBytes(StandardCharsets.US_ASCII);
            buf.write(lb.length & 0x3F);
            buf.write(lb, 0, lb.length);
        }
        buf.write(0x00); // root label
        buf.write(0x00);
        buf.write(0x01); // QTYPE = A
        buf.write(0x00);
        buf.write(0x01); // QCLASS = IN
        return buf.toByteArray();
    }

    /** Extracts IPv4 A records from an RFC 1035 DNS response packet. */
    static List<String> parseDnsARecords(byte[] data, int len, int expectedTxId) {
        List<String> ips = new ArrayList<>();
        if (data == null || len < 12) return ips;
        int txId = ((data[0] & 0xFF) << 8) | (data[1] & 0xFF);
        if (txId != (expectedTxId & 0xFFFF)) return ips;
        int flags = ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
        if ((flags & 0x8000) == 0 || (flags & 0x000F) != 0) return ips; // must be response, NOERROR

        int qdCount = ((data[4] & 0xFF) << 8) | (data[5] & 0xFF);
        int anCount = ((data[6] & 0xFF) << 8) | (data[7] & 0xFF);

        int pos = 12;
        for (int i = 0; i < qdCount; i++) {
            pos = skipDnsName(data, pos, len);
            if (pos < 0 || pos + 4 > len) return ips;
            pos += 4; // QTYPE + QCLASS
        }

        for (int i = 0; i < anCount; i++) {
            pos = skipDnsName(data, pos, len);
            if (pos < 0 || pos + 10 > len) return ips;
            int type = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            int cls = ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
            int rdLen = ((data[pos + 8] & 0xFF) << 8) | (data[pos + 9] & 0xFF);
            pos += 10;
            if (pos + rdLen > len) return ips;
            if (type == 1 && cls == 1 && rdLen == 4) {
                String ip = (data[pos] & 0xFF) + "." + (data[pos + 1] & 0xFF) + "."
                        + (data[pos + 2] & 0xFF) + "." + (data[pos + 3] & 0xFF);
                if (!ips.contains(ip)) ips.add(ip);
            }
            pos += rdLen;
        }
        return ips;
    }

    private static int skipDnsName(byte[] data, int pos, int len) {
        int steps = 0;
        while (pos < len && steps++ < 128) {
            int b = data[pos] & 0xFF;
            if (b == 0) return pos + 1;
            if ((b & 0xC0) == 0xC0) return pos + 2 <= len ? pos + 2 : -1;
            pos += 1 + b;
        }
        return -1;
    }

    private static final class HttpResponse {
        final int status;
        final long contentLength;
        final String contentRange;
        final String location;
        final boolean keepAlive;

        HttpResponse(int status, long contentLength, String contentRange, String location, boolean keepAlive) {
            this.status = status;
            this.contentLength = contentLength;
            this.contentRange = contentRange;
            this.location = location;
            this.keepAlive = keepAlive;
        }
    }
}
