package net.classesarecode.triplej.cochall.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import org.junit.jupiter.api.Test;

class QrCodesTests {

    @Test
    void theCodeReadsBackAsTheAddress() throws Exception {
        String url = "https://cochall.apps.triplej.ignition.classesarecode.net/recover-code#" + "a1B2_".repeat(9);
        BitMatrix m = QrCodes.matrix(url);
        int scale = 6, w = m.getWidth() * scale, h = m.getHeight() * scale;
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) pixels[y * w + x] = m.get(x / scale, y / scale) ? 0xff000000 : 0xffffffff;
        }
        var bitmap = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w, h, pixels)));
        assertThat(new QRCodeReader().decode(bitmap, java.util.Map.of(DecodeHintType.PURE_BARCODE, true)).getText()).isEqualTo(url);
        assertThat(QrCodes.svgDataUri(url)).startsWith("data:image/svg+xml;base64,");
    }
}
