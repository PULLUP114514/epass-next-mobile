package cc.iccmc.epass.cast;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import java.io.IOException;
import java.nio.ByteBuffer;

final class SoftwareEncoder implements AutoCloseable {
    final ImageReader reader;
    private final HevcEncoder encoder;

    SoftwareEncoder() throws IOException {
        reader = ImageReader.newInstance(720, 1280, PixelFormat.RGBA_8888, 2);
        try {
            encoder = HevcEncoder.display();
        } catch (IOException e) {
            reader.close();
            throw DisplayStream.incompatible(e.getMessage());
        }
    }

    void sendLatest(DisplayStream sender) throws IOException {
        try (Image image = reader.acquireLatestImage()) {
            if (image == null) return;
            byte[] data = encoder.screen(image.getPlanes()[0]);
            if (data == null) throw DisplayStream.incompatible("无法编码采集的画面");
            if (data.length > 0) sender.accept(ByteBuffer.wrap(data));
        }
    }

    @Override public void close() { reader.close(); encoder.close(); }
}
