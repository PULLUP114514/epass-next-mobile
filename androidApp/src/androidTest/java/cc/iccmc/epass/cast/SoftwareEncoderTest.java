package cc.iccmc.epass.cast;

import android.graphics.Canvas;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import static org.junit.Assert.*;

public class SoftwareEncoderTest {
    @Test public void displayStillSendsConfigurationAndFrameDuringMaterialSession() throws Exception {
        try (HevcEncoder material = HevcEncoder.material(30, 0, 0);
             SoftwareEncoder screen = new SoftwareEncoder()) {
            assertTrue(material.parameterSets().length > 0);
            Surface surface = screen.reader.getSurface();
            Canvas canvas = surface.lockCanvas(null);
            canvas.drawColor(Color.BLUE);
            surface.unlockCanvasAndPost(canvas);

            ByteArrayOutputStream wire = new ByteArrayOutputStream();
            DisplayStream stream = new DisplayStream(wire);
            long deadline = SystemClock.elapsedRealtime() + 3000;
            while (stream.frames == 0 && SystemClock.elapsedRealtime() < deadline) {
                screen.sendLatest(stream);
                if (stream.frames == 0) SystemClock.sleep(10);
            }
            assertEquals(1, stream.frames);
            ByteBuffer packets = ByteBuffer.wrap(wire.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
            for (String tag : new String[]{"CFG1", "HEV1"}) {
                for (int i = 0; i < 4; i++) assertEquals(tag.charAt(i), packets.get());
                int size = packets.getInt();
                assertTrue(size > 0 && size <= packets.remaining());
                packets.position(packets.position() + size);
            }
            assertFalse(packets.hasRemaining());
        }
    }
}
