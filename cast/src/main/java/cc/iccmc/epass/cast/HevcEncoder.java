package cc.iccmc.epass.cast;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaFormat;
import java.io.IOException;
import java.nio.ByteBuffer;

public final class HevcEncoder implements AutoCloseable {
    static { System.loadLibrary("castencoder"); }
    private static native long open(boolean material, int fps, int matrix, boolean fullRange);
    private static native byte[] headers(long handle);
    private static native byte[] rgba(long handle, ByteBuffer data, int rowStride, int pixelStride);
    private static native boolean scalePlane(long handle, int index, ByteBuffer data, int rowStride,
                                            int pixelStride, int left, int top, int width, int height,
                                            int rotation);
    private static native byte[] encode(long handle);
    private static native void release(long handle);

    private long handle;

    private HevcEncoder(long nativeHandle) throws IOException {
        if (nativeHandle == 0) throw new IOException("无法启动 x265 编码器");
        handle = nativeHandle;
    }

    static HevcEncoder display() throws IOException {
        return new HevcEncoder(open(false, 15, 0, false));
    }

    public static HevcEncoder material(int fps, int standard, int range) throws IOException {
        int matrix;
        switch (standard) {
            case MediaFormat.COLOR_STANDARD_BT709: matrix = 1; break;
            case MediaFormat.COLOR_STANDARD_BT601_PAL: matrix = 5; break;
            case MediaFormat.COLOR_STANDARD_BT601_NTSC: matrix = 6; break;
            case MediaFormat.COLOR_STANDARD_BT2020: matrix = 9; break;
            default: matrix = 0;
        }
        return new HevcEncoder(open(true, fps, matrix, range == MediaFormat.COLOR_RANGE_FULL));
    }

    public byte[] parameterSets() throws IOException {
        byte[] data = headers(handle);
        if (data == null) throw new IOException("无法生成 HEVC 参数集");
        return data;
    }

    byte[] screen(Image.Plane plane) {
        return rgba(handle, plane.getBuffer().slice(), plane.getRowStride(), plane.getPixelStride());
    }

    public void load(Image image, Rect crop, int rotation) throws IOException {
        if (image.getFormat() != ImageFormat.YUV_420_888 || !image.getCropRect().contains(crop))
            throw new IOException("解码画面不是有效的 8 位 YUV 4:2:0");
        Image.Plane[] planes = image.getPlanes();
        for (int i = 0; i < 3; ++i) {
            Image.Plane plane = planes[i];
            int div = i == 0 ? 1 : 2;
            if (!scalePlane(handle, i, plane.getBuffer().slice(), plane.getRowStride(),
                    plane.getPixelStride(), crop.left / div, crop.top / div, crop.width() / div,
                    crop.height() / div, rotation))
                throw new IOException("无法读取解码画面的像素平面");
        }
    }

    public byte[] nextFrame() throws IOException {
        byte[] frame = encode(handle);
        if (frame == null || frame.length < 6) throw new IOException("x265 压制失败");
        return frame;
    }

    @Override public void close() {
        release(handle);
        handle = 0;
    }
}
