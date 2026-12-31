package us.shandian.giga.util;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.streams.io.SharpStream;
import org.schabi.newpipe.streams.io.StoredFileHelper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class SnapHlsHelper {
    private static final Pattern RES_PAT = Pattern.compile("RESOLUTION=\\d+x(\\d+)");
    private static final Pattern BW_PAT = Pattern.compile("BANDWIDTH=(\\d+)");
    private static final Pattern EXTINF_PAT = Pattern.compile("#EXTINF:([0-9.]+)");
    private static final Pattern MAP_URI_PAT = Pattern.compile("URI=\"([^\"]+)\"");
    private static final Pattern KEY_METHOD_PAT = Pattern.compile("METHOD=([^,\\s]+)");
    private static final Pattern KEY_IV_PAT = Pattern.compile("IV=0x([0-9a-fA-F]+)");

    private SnapHlsHelper() {
    }

    public static final class HlsVariant {
        public final String url;
        public final int resolution;
        public final long bandwidthBps;
        public long estimatedBytes;

        public HlsVariant(final String url, final int resolution,
                          final long bandwidthBps, final long estimatedBytes) {
            this.url = url;
            this.resolution = resolution;
            this.bandwidthBps = bandwidthBps;
            this.estimatedBytes = estimatedBytes;
        }
    }

    public interface ProgressCallback {
        void onProgress(int doneSegments, int totalSegments, long totalBytesWritten);
    }

    public static List<HlsVariant> parseMasterPlaylist(@NonNull final String m3u8Url,
                                                       @Nullable final String referer,
                                                       @Nullable final String cookies) {
        final List<HlsVariant> result = new ArrayList<>();
        try {
            final String text = fetchText(m3u8Url, referer, cookies);
            if (TextUtils.isEmpty(text)) {
                return result;
            }
            final String[] lines = text.split("\\r?\\n");
            if (!text.contains("#EXT-X-STREAM-INF")) {
                final double dur = sumExtInfDuration(lines);
                final int res = guessResFromUrl(m3u8Url);
                result.add(new HlsVariant(m3u8Url, res, 0L, 0L));
                return result;
            }

            long pendingBw = 0;
            int pendingRes = 0;
            boolean expectingUrl = false;

            for (final String rawLine : lines) {
                final String line = rawLine.trim();
                if (line.isEmpty()) {
                    continue;
                }
                if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    pendingBw = 0;
                    pendingRes = 0;
                    final Matcher rm = RES_PAT.matcher(line);
                    if (rm.find()) {
                        pendingRes = parseIntSafe(rm.group(1));
                    }
                    final Matcher bm = BW_PAT.matcher(line);
                    if (bm.find()) {
                        pendingBw = parseLongSafe(bm.group(1));
                    }
                    expectingUrl = true;
                } else if (expectingUrl && !line.startsWith("#")) {
                    final String absUrl = resolveUrl(m3u8Url, line);
                    if (pendingRes == 0) {
                        pendingRes = guessResFromUrl(absUrl);
                    }
                    result.add(new HlsVariant(absUrl, pendingRes, pendingBw, 0L));
                    expectingUrl = false;
                }
            }

            if (!result.isEmpty()) {
                final String firstVariantText = fetchText(result.get(0).url, referer, cookies);
                if (!TextUtils.isEmpty(firstVariantText)) {
                    final double durSec = sumExtInfDuration(firstVariantText.split("\\r?\\n"));
                    if (durSec > 1.0) {
                        for (final HlsVariant v : result) {
                            if (v.bandwidthBps > 0) {
                                v.estimatedBytes = Math.round((v.bandwidthBps * durSec) / 8.0);
                            }
                        }
                    }
                }
            }
        } catch (final Exception ignored) {
        }
        return result;
    }

    public static void downloadHlsToStorage(@NonNull final String variantUrl,
                                            @Nullable final String referer,
                                            @Nullable final String cookies,
                                            @NonNull final StoredFileHelper outFile,
                                            @Nullable final ProgressCallback cb)
            throws IOException {
        final String playlist = fetchText(variantUrl, referer, cookies);
        if (TextUtils.isEmpty(playlist)) {
            throw new IOException("Empty HLS playlist");
        }

        final String[] lines = playlist.split("\\r?\\n");
        String initMapUrl = null;
        String keyUrl = null;
        byte[] keyBytes = null;
        byte[] ivBytes = null;
        boolean aes128 = false;

        final List<Segment> segments = new ArrayList<>();
        int mediaSeq = 0;

        for (final String rawLine : lines) {
            final String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                mediaSeq = parseIntSafe(line.substring("#EXT-X-MEDIA-SEQUENCE:".length()).trim());
            } else if (line.startsWith("#EXT-X-MAP:")) {
                final Matcher mm = MAP_URI_PAT.matcher(line);
                if (mm.find()) {
                    initMapUrl = resolveUrl(variantUrl, mm.group(1));
                }
            } else if (line.startsWith("#EXT-X-KEY:")) {
                final Matcher km = KEY_METHOD_PAT.matcher(line);
                final String method = km.find() ? km.group(1) : "";
                if ("AES-128".equalsIgnoreCase(method)) {
                    aes128 = true;
                    final Matcher um = MAP_URI_PAT.matcher(line);
                    if (um.find()) {
                        keyUrl = resolveUrl(variantUrl, um.group(1));
                    }
                    final Matcher ivm = KEY_IV_PAT.matcher(line);
                    if (ivm.find()) {
                        ivBytes = hexToBytes(ivm.group(1));
                    }
                } else {
                    aes128 = false;
                }
            } else if (!line.startsWith("#")) {
                final int seq = mediaSeq + segments.size();
                segments.add(new Segment(resolveUrl(variantUrl, line), seq, aes128, keyUrl, ivBytes));
            }
        }

        if (segments.isEmpty()) {
            throw new IOException("No segments in playlist");
        }

        if (keyUrl != null) {
            keyBytes = fetchBytes(keyUrl, referer, cookies);
        }

        final ExecutorService pool = Executors.newFixedThreadPool(6);
        long totalWritten = 0;
        try (SharpStream out = outFile.getStream()) {
            if (initMapUrl != null) {
                final byte[] initData = fetchBytes(initMapUrl, referer, cookies);
                out.write(initData);
                totalWritten += initData.length;
            }

            final int batchSize = 6;
            for (int start = 0; start < segments.size(); start += batchSize) {
                final int end = Math.min(segments.size(), start + batchSize);
                final List<Future<byte[]>> futures = new ArrayList<>(end - start);
                final byte[] finalKey = keyBytes;

                for (int i = start; i < end; i++) {
                    final Segment seg = segments.get(i);
                    final Callable<byte[]> task = () -> {
                        byte[] raw = fetchBytes(seg.url, referer, cookies);
                        if (seg.aes128 && finalKey != null) {
                            final byte[] iv = seg.iv != null ? seg.iv : seqToIv(seg.seq);
                            raw = decryptAes128(raw, finalKey, iv);
                        }
                        return raw;
                    };
                    futures.add(pool.submit(task));
                }

                for (int i = 0; i < futures.size(); i++) {
                    final byte[] data = futures.get(i).get();
                    out.write(data);
                    totalWritten += data.length;
                    if (cb != null) {
                        cb.onProgress(start + i + 1, segments.size(), totalWritten);
                    }
                }
            }
            out.flush();
        } catch (final IOException ioe) {
            throw ioe;
        } catch (final Exception e) {
            throw new IOException("HLS download failed: " + e.getMessage(), e);
        } finally {
            pool.shutdownNow();
        }
    }

    private static byte[] decryptAes128(final byte[] data, final byte[] key, final byte[] iv)
            throws Exception {
        final Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return cipher.doFinal(data);
    }

    private static byte[] seqToIv(final int seq) {
        final byte[] iv = new byte[16];
        iv[12] = (byte) ((seq >> 24) & 0xFF);
        iv[13] = (byte) ((seq >> 16) & 0xFF);
        iv[14] = (byte) ((seq >> 8) & 0xFF);
        iv[15] = (byte) (seq & 0xFF);
        return iv;
    }

    private static byte[] hexToBytes(final String hex) {
        final byte[] out = new byte[16];
        final String padded = String.format(Locale.ROOT, "%32s", hex).replace(' ', '0');
        for (int i = 0; i < 16; i++) {
            out[i] = (byte) Integer.parseInt(padded.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static double sumExtInfDuration(final String[] lines) {
        double sum = 0;
        for (final String l : lines) {
            if (l.startsWith("#EXTINF:")) {
                final Matcher m = EXTINF_PAT.matcher(l);
                if (m.find()) {
                    try {
                        sum += Double.parseDouble(m.group(1));
                    } catch (final Exception ignored) {
                    }
                }
            }
        }
        return sum;
    }

    private static int guessResFromUrl(@NonNull final String u) {
        final Matcher m = Pattern.compile("(2160|1440|1080|720|540|480|360|240|144)")
                .matcher(u);
        int best = 0;
        while (m.find()) {
            final int v = parseIntSafe(m.group(1));
            if (v > best) {
                best = v;
            }
        }
        return best;
    }

    private static String resolveUrl(final String baseUrl, final String rel) {
        try {
            return new URL(new URL(baseUrl), rel).toString();
        } catch (final Exception e) {
            return rel;
        }
    }

    private static String fetchText(final String urlStr,
                                    @Nullable final String referer,
                                    @Nullable final String cookies) throws IOException {
        final byte[] bytes = fetchBytes(urlStr, referer, cookies);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static byte[] fetchBytes(final String urlStr,
                                     @Nullable final String referer,
                                     @Nullable final String cookies) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", DownloaderImpl.USER_AGENT);
            if (!TextUtils.isEmpty(referer)) {
                conn.setRequestProperty("Referer", referer);
            }
            if (!TextUtils.isEmpty(cookies)) {
                conn.setRequestProperty("Cookie", cookies);
            }
            final int code = conn.getResponseCode();
            if (code < 200 || code >= 400) {
                throw new IOException("HTTP " + code);
            }
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final byte[] buf = new byte[16384];
            try (InputStream in = conn.getInputStream()) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
            }
            return out.toByteArray();
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static int parseIntSafe(final String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (final Exception e) {
            return 0;
        }
    }

    private static long parseLongSafe(final String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (final Exception e) {
            return 0L;
        }
    }

    private static final class Segment {
        final String url;
        final int seq;
        final boolean aes128;
        final String keyUrl;
        final byte[] iv;

        Segment(final String url, final int seq, final boolean aes128,
                final String keyUrl, final byte[] iv) {
            this.url = url;
            this.seq = seq;
            this.aes128 = aes128;
            this.keyUrl = keyUrl;
            this.iv = iv;
        }
    }
}
