package local.phonemic;

import java.util.UUID;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.ReaderException;

final class Pairing {
    static final UUID SERVICE = UUID.fromString("c5b417de-c449-47de-af05-508c9052ce77");

    static boolean validAddress(String value) {
        return value != null && value.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}")
            && !value.equals("00:00:00:00:00:00") && !value.equals("FF:FF:FF:FF:FF:FF");
    }

    static String parse(String text) {
        String[] f = text.split("/", -1);
        if (f.length != 4 || !f[0].equals("PhoneMic") || !f[1].equals("1")
            || !validAddress(f[2])
            || !SERVICE.toString().equals(f[3])) return null;
        return f[2];
    }

    static String scan(byte[] pixels, int width, int height) {
        PlanarYUVLuminanceSource source =
            new PlanarYUVLuminanceSource(pixels, width, height, 0, 0, width, height, false);
        try {
            return parse(new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source))).getText());
        } catch (ReaderException e) {
            return null;
        }
    }
}
