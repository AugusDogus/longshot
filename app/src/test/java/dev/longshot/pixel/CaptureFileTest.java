package dev.longshot.pixel;

import android.graphics.Bitmap;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CaptureFileTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void theLastRowUnderThe192MiBLimitIsKeptAndTheNextIsRefused() throws Exception {
        // 85 pixels make a 256-byte scanline, which divides the limit exactly.
        int width = 85, rows = 192 * 1024 * 1024 / 256, batch = 8192;
        Bitmap block = Bitmap.createBitmap(width, batch, Bitmap.Config.ARGB_8888);
        block.eraseColor(0xff336699);
        Bitmap row = Bitmap.createBitmap(width, 1, Bitmap.Config.ARGB_8888);
        try (CaptureFile file = new CaptureFile(temp.getRoot(), width)) {
            for (int kept = 0; kept < rows; kept += batch) file.append(block, 0, kept);
            assertEquals(rows, file.height);
            IOException full = assertThrows(IOException.class, () -> file.append(row, 0, rows));
            assertTrue(full.getMessage(), full.getMessage().contains("192 MB"));
            // The frames already captured can still be saved.
            assertEquals(rows, file.height);
            assertEquals(96, temp.getRoot().listFiles().length);
            ByteBuffer header = ByteBuffer.allocate(33);
            assertEquals("Header read", assertThrows(IOException.class, () -> file.writePng(new OutputStream() {
                int seen;
                @Override public void write(int b) throws IOException {
                    header.put((byte) b);
                    if (++seen == 33) throw new IOException("Header read");
                }
            })).getMessage());
            header.flip();
            assertEquals(0x89504e47, header.getInt());
            assertEquals(0x0d0a1a0a, header.getInt());
            assertEquals(13, header.getInt());
            assertEquals(0x49484452, header.getInt());
            assertEquals(width, header.getInt());
            assertEquals(rows, header.getInt());
        }
        assertEquals(0, temp.getRoot().listFiles().length);
    }
}

