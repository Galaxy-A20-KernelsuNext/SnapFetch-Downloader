package us.shandian.giga.util;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.streams.io.SharpStream;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import us.shandian.giga.get.DownloadMission;

public final class SnapFetchMetadataHelper {
    private static final String TAG = "SnapFetchMeta";

    private static final int FOURCC_COVR = 0x636F7672; // covr (Cover Art)
    private static final int FOURCC_NAME = 0xA96E616D; // ©nam (Title)
    private static final int FOURCC_ART = 0xA9415254;  // ©ART (Artist/Channel)
    private static final int FOURCC_ALB = 0xA9616C62;  // ©alb (Album)
    private static final int FOURCC_TOO = 0xA9746F6F;  // ©too (App)

    private static final int TYPE_UTF8 = 1;
    private static final int TYPE_JPEG = 13;

    private SnapFetchMetadataHelper() {
    }

    public static boolean shouldEmbed(final DownloadMission mission) {
        if (mission == null || mission.storage == null || !mission.storage.canWrite()) {
            return false;
        }
        final String name = mission.storage.getName();
        if (name == null) {
            return false;
        }
        final String lower = name.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".mp4") && !lower.endsWith(".m4a") && !lower.endsWith(".m4v")) {
            return false;
        }
        return hasText(mission.snapTitle) || hasText(mission.snapArtist) || hasText(mission.snapThumbnailUrl);
    }

    public static void embedMetadataSafely(final DownloadMission mission) {
        if (!shouldEmbed(mission)) {
            return;
        }
        try {
            byte[] coverJpeg = null;
            if (hasText(mission.snapThumbnailUrl)) {
                coverJpeg = downloadAndConvertThumbnailToJpeg(mission.snapThumbnailUrl);
            }

            try (SharpStream stream = mission.storage.getStream()) {
                if (stream == null || !stream.canSeek() || !stream.canRead() || !stream.canWrite()) {
                    return;
                }

                final long fileLen = stream.length();
                long pos = 0;
                long moovOffset = -1;
                long moovSize = -1;
                final byte[] hdr = new byte[8];

                while (pos + 8 <= fileLen) {
                    stream.seek(pos);
                    if (!readFully(stream, hdr, 8)) {
                        break;
                    }
                    long boxSize = readUInt32(hdr, 0);
                    final String fourcc = new String(hdr, 4, 4, StandardCharsets.US_ASCII);
                    if (boxSize == 1) {
                        if (pos + 16 > fileLen) {
                            break;
                        }
                        final byte[] ext = new byte[8];
                        if (!readFully(stream, ext, 8)) {
                            break;
                        }
                        boxSize = readUInt64(ext, 0);
                    } else if (boxSize == 0) {
                        boxSize = fileLen - pos;
                    }
                    if (boxSize < 8 || pos + boxSize > fileLen) {
                        break;
                    }
                    if ("moov".equals(fourcc)) {
                        moovOffset = pos;
                        moovSize = boxSize;
                        break;
                    }
                    pos += boxSize;
                }

                if (moovOffset < 0 || moovSize < 16 || moovSize > 16L * 1024L * 1024L) {
                    return;
                }

                stream.seek(moovOffset);
                final byte[] oldMoov = new byte[(int) moovSize];
                if (!readFully(stream, oldMoov, oldMoov.length)) {
                    return;
                }

                if (readUInt32(oldMoov, 0) != moovSize) {
                    return;
                }

                final ByteArrayOutputStream moovBody = new ByteArrayOutputStream();
                int childPos = 8;
                while (childPos + 8 <= oldMoov.length) {
                    final long childSizeLong = readUInt32(oldMoov, childPos);
                    if (childSizeLong < 8 || childPos + childSizeLong > oldMoov.length) {
                        break;
                    }
                    final int childSize = (int) childSizeLong;
                    final String childFourcc = new String(oldMoov, childPos + 4, 4, StandardCharsets.US_ASCII);
                    if (!"udta".equals(childFourcc)) {
                        moovBody.write(oldMoov, childPos, childSize);
                    }
                    childPos += childSize;
                }

                final byte[] udtaBox = buildUdtaBox(mission.snapTitle, mission.snapArtist, coverJpeg);
                if (udtaBox.length <= 8) {
                    return;
                }
                moovBody.write(udtaBox);

                final byte[] newMoov = wrapBox("moov", moovBody.toByteArray());

                if (moovOffset + moovSize >= fileLen) {
                    stream.seek(moovOffset);
                    stream.write(newMoov);
                    if (stream.canSetLength() && moovOffset + newMoov.length < fileLen) {
                        stream.setLength(moovOffset + newMoov.length);
                    }
                } else {
                    stream.seek(moovOffset + 4);
                    stream.write("free".getBytes(StandardCharsets.US_ASCII));
                    stream.seek(fileLen);
                    stream.write(newMoov);
                }
                stream.flush();
            }
        } catch (final Exception e) {
            Log.w(TAG, "Metadata embed skipped/failed: " + e.getMessage());
        }
    }

    private static byte[] buildUdtaBox(final String title, final String artist, final byte[] coverJpeg)
            throws IOException {
        final ByteArrayOutputStream ilstBody = new ByteArrayOutputStream();

        if (hasText(title)) {
            ilstBody.write(buildItemBox(FOURCC_NAME, TYPE_UTF8, title.trim().getBytes(StandardCharsets.UTF_8)));
        }
        if (hasText(artist)) {
            final byte[] artistBytes = artist.trim().getBytes(StandardCharsets.UTF_8);
            ilstBody.write(buildItemBox(FOURCC_ART, TYPE_UTF8, artistBytes));
            ilstBody.write(buildItemBox(FOURCC_ALB, TYPE_UTF8, artistBytes));
        }
        ilstBody.write(buildItemBox(FOURCC_TOO, TYPE_UTF8, "SnapFetch".getBytes(StandardCharsets.UTF_8)));

        if (coverJpeg != null && coverJpeg.length > 0) {
            ilstBody.write(buildItemBox(FOURCC_COVR, TYPE_JPEG, coverJpeg));
        }

        final ByteArrayOutputStream hdlrBody = new ByteArrayOutputStream();
        final DataOutputStream hdlrOut = new DataOutputStream(hdlrBody);
        hdlrOut.writeInt(0); // version + flags
        hdlrOut.writeInt(0); // pre_defined
        hdlrOut.write("mdir".getBytes(StandardCharsets.US_ASCII));
        hdlrOut.write("appl".getBytes(StandardCharsets.US_ASCII));
        hdlrOut.writeInt(0);
        hdlrOut.writeInt(0);
        hdlrOut.writeByte(0);
        hdlrOut.flush();

        final byte[] hdlrBox = wrapBox("hdlr", hdlrBody.toByteArray());
        final byte[] ilstBox = wrapBox("ilst", ilstBody.toByteArray());

        final ByteArrayOutputStream metaBody = new ByteArrayOutputStream();
        final DataOutputStream metaOut = new DataOutputStream(metaBody);
        metaOut.writeInt(0); // FullBox version + flags
        metaOut.write(hdlrBox);
        metaOut.write(ilstBox);
        metaOut.flush();

        final byte[] metaBox = wrapBox("meta", metaBody.toByteArray());
        return wrapBox("udta", metaBox);
    }

    private static byte[] buildItemBox(final int tag, final int dataType, final byte[] payload)
            throws IOException {
        final ByteArrayOutputStream dataBody = new ByteArrayOutputStream();
        final DataOutputStream dataOut = new DataOutputStream(dataBody);
        dataOut.writeInt(dataType);
        dataOut.writeInt(0); // locale
        dataOut.write(payload);
        dataOut.flush();

        final byte[] dataBox = wrapBox("data", dataBody.toByteArray());

        final ByteArrayOutputStream itemOut = new ByteArrayOutputStream();
        final DataOutputStream dos = new DataOutputStream(itemOut);
        dos.writeInt(8 + dataBox.length);
        dos.writeInt(tag);
        dos.write(dataBox);
        dos.flush();
        return itemOut.toByteArray();
    }

    private static byte[] wrapBox(final String fourcc, final byte[] body) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(8 + body.length);
        final DataOutputStream dos = new DataOutputStream(out);
        dos.writeInt(8 + body.length);
        dos.write(fourcc.getBytes(StandardCharsets.US_ASCII));
        dos.write(body);
        dos.flush();
        return out.toByteArray();
    }

    private static boolean readFully(final SharpStream stream, final byte[] dst, final int len)
            throws IOException {
        int total = 0;
        while (total < len) {
            final int read = stream.read(dst, total, len - total);
            if (read <= 0) {
                return false;
            }
            total += read;
        }
        return true;
    }

    private static long readUInt32(final byte[] buf, final int offset) {
        return ((buf[offset] & 0xFFL) << 24)
                | ((buf[offset + 1] & 0xFFL) << 16)
                | ((buf[offset + 2] & 0xFFL) << 8)
                | (buf[offset + 3] & 0xFFL);
    }

    private static long readUInt64(final byte[] buf, final int offset) {
        long val = 0;
        for (int i = 0; i < 8; i++) {
            val = (val << 8) | (buf[offset + i] & 0xFFL);
        }
        return val;
    }

    private static byte[] downloadAndConvertThumbnailToJpeg(final String thumbUrl) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(thumbUrl).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", DownloaderImpl.USER_AGENT);
            if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) {
                return null;
            }
            final ByteArrayOutputStream rawOut = new ByteArrayOutputStream();
            final byte[] buf = new byte[8192];
            try (InputStream in = conn.getInputStream()) {
                int len;
                while ((len = in.read(buf)) != -1) {
                    rawOut.write(buf, 0, len);
                }
            }
            final byte[] rawBytes = rawOut.toByteArray();
            final Bitmap decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length);
            if (decoded == null) {
                return null;
            }
            final Bitmap scaled = scaleDownIfNeeded(decoded, 720);
            final ByteArrayOutputStream jpegOut = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.JPEG, 90, jpegOut);
            if (scaled != decoded) {
                scaled.recycle();
            }
            decoded.recycle();
            return jpegOut.toByteArray();
        } catch (final Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static Bitmap scaleDownIfNeeded(final Bitmap src, final int maxDim) {
        final int w = src.getWidth();
        final int h = src.getHeight();
        if (w <= maxDim && h <= maxDim) {
            return src;
        }
        final float ratio = Math.min((float) maxDim / w, (float) maxDim / h);
        final int nw = Math.max(1, Math.round(w * ratio));
        final int nh = Math.max(1, Math.round(h * ratio));
        return Bitmap.createScaledBitmap(src, nw, nh, true);
    }

    private static boolean hasText(final String s) {
        return s != null && !s.trim().isEmpty();
    }
}
