package us.shandian.giga.util;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import org.jcodec.common.io.SeekableByteChannel;
import org.jcodec.containers.mp4.MP4Util;
import org.jcodec.containers.mp4.boxes.MetaValue;
import org.jcodec.movtool.MetadataEditor;
import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.streams.io.SharpStream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import us.shandian.giga.get.DownloadMission;

public final class SnapFetchMetadataHelper {
    private static final String TAG = "SnapFetchMeta";

    private static final int FOURCC_COVR = 0x636F7672; // covr (Cover Art)
    private static final int FOURCC_NAME = 0xA96E616D; // ©nam (Title)
    private static final int FOURCC_ART = 0xA9415254;  // ©ART (Artist/Channel)
    private static final int FOURCC_ALB = 0xA9616C62;  // ©alb (Album)
    private static final int FOURCC_TOO = 0xA9746F6F;  // ©too (Encoder/App)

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
                final SharpSeekableByteChannel channel = new SharpSeekableByteChannel(stream);
                final MP4Util.Movie movie = MP4Util.parseFullMovieChannel(channel);
                if (movie == null || movie.getMoov() == null) {
                    return;
                }

                final MetadataEditor.MovieEditor editor =
                        MetadataEditor.MovieEditor.createFromMovie(movie.getMoov());
                final Map<Integer, MetaValue> itunesMeta = editor.getItunesMeta();

                if (hasText(mission.snapTitle)) {
                    itunesMeta.put(FOURCC_NAME, MetaValue.createString(mission.snapTitle.trim()));
                }
                if (hasText(mission.snapArtist)) {
                    itunesMeta.put(FOURCC_ART, MetaValue.createString(mission.snapArtist.trim()));
                    itunesMeta.put(FOURCC_ALB, MetaValue.createString(mission.snapArtist.trim()));
                }
                itunesMeta.put(FOURCC_TOO, MetaValue.createString("SnapFetch"));

                if (coverJpeg != null && coverJpeg.length > 0) {
                    itunesMeta.put(FOURCC_COVR, MetaValue.createOther(MetaValue.TYPE_JPEG, coverJpeg));
                }

                editor.apply(movie.getMoov());

                final List<MP4Util.Atom> rootAtoms = MP4Util.getRootAtoms(channel);
                MP4Util.Atom moovAtom = null;
                for (final MP4Util.Atom atom : rootAtoms) {
                    if ("moov".equals(atom.getHeader().getFourcc())) {
                        moovAtom = atom;
                        break;
                    }
                }

                if (moovAtom == null) {
                    return;
                }

                final long fileSize = channel.size();
                final long moovEnd = moovAtom.getOffset() + moovAtom.getHeader().getSize();

                if (moovEnd >= fileSize) {
                    channel.setPosition(moovAtom.getOffset());
                    MP4Util.writeMovie(channel, movie.getMoov());
                    channel.truncate(channel.position());
                } else {
                    final ByteBuffer checkBuf = ByteBuffer.allocate(4);
                    channel.setPosition(moovAtom.getOffset() + 4);
                    channel.read(checkBuf);
                    checkBuf.flip();
                    final String fourcc = new String(checkBuf.array(), StandardCharsets.US_ASCII);
                    if ("moov".equals(fourcc)) {
                        channel.setPosition(moovAtom.getOffset() + 4);
                        channel.write(ByteBuffer.wrap("free".getBytes(StandardCharsets.US_ASCII)));
                    }
                    channel.setPosition(fileSize);
                    MP4Util.writeMovie(channel, movie.getMoov());
                }
                stream.flush();
            }
        } catch (final Exception e) {
            Log.w(TAG, "Metadata embed skipped/failed: " + e.getMessage());
        }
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

    private static final class SharpSeekableByteChannel implements SeekableByteChannel {
        private final SharpStream stream;
        private long pos = 0;

        SharpSeekableByteChannel(final SharpStream stream) {
            this.stream = stream;
        }

        @Override
        public int read(final ByteBuffer dst) throws IOException {
            final int remaining = dst.remaining();
            if (remaining <= 0) {
                return 0;
            }
            final byte[] buf = new byte[Math.min(remaining, 65536)];
            final int read = stream.read(buf, 0, buf.length);
            if (read <= 0) {
                return -1;
            }
            dst.put(buf, 0, read);
            pos += read;
            return read;
        }

        @Override
        public int write(final ByteBuffer src) throws IOException {
            final int remaining = src.remaining();
            if (remaining <= 0) {
                return 0;
            }
            final byte[] buf = new byte[remaining];
            src.get(buf);
            stream.write(buf, 0, buf.length);
            pos += buf.length;
            return buf.length;
        }

        @Override
        public boolean isOpen() {
            return !stream.isClosed();
        }

        @Override
        public void close() {
            stream.close();
        }

        @Override
        public long position() {
            return pos;
        }

        @Override
        public SeekableByteChannel setPosition(final long newPosition) throws IOException {
            stream.seek(newPosition);
            pos = newPosition;
            return this;
        }

        @Override
        public long size() throws IOException {
            return stream.length();
        }

        @Override
        public SeekableByteChannel truncate(final long size) throws IOException {
            if (stream.canSetLength()) {
                stream.setLength(size);
            }
            if (pos > size) {
                pos = size;
            }
            return this;
        }
    }
}
