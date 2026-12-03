package com.smarttravel.common.pdf;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QrCodePngGeneratorTest {

    @Test
    @DisplayName("Generated QR PNG decodes to the exact verification URL")
    void generatedQrCanBeDecoded() throws Exception {
        String payload = "https://smart-travel-sage.vercel.app/verify/hotel/opaque-token-123456789";
        byte[] png = QrCodePngGenerator.generate(payload, 384);

        var image = ImageIO.read(new ByteArrayInputStream(png));
        assertThat(image).isNotNull();
        assertThat(image.getWidth()).isEqualTo(384);
        assertThat(image.getHeight()).isEqualTo(384);

        BinaryBitmap bitmap = new BinaryBitmap(
                new HybridBinarizer(new BufferedImageLuminanceSource(image)));
        assertThat(new MultiFormatReader().decode(bitmap).getText()).isEqualTo(payload);
    }

    @Test
    @DisplayName("QR generator rejects missing payloads and too-small images")
    void rejectsInvalidInput() {
        assertThatThrownBy(() -> QrCodePngGenerator.generate(" ", 320))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QrCodePngGenerator.generate("https://example.test/verify", 64))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
