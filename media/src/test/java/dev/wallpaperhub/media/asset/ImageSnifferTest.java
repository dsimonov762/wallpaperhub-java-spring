package dev.wallpaperhub.media.asset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ImageSnifferTest {

    static byte[] png() {
        byte[] data = new byte[64];
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
        System.arraycopy(signature, 0, data, 0, signature.length);
        return data;
    }

    static byte[] jpeg() {
        return new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F', 0};
    }

    static byte[] webp() {
        return "RIFF$\u0000\u0000\u0000WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1);
    }

    /** An {@code ftyp} box of 24 bytes: major brand, version 0, then compatible brands. */
    static byte[] ftyp(String major, String... compatible) {
        int size = 16 + 4 * compatible.length;
        byte[] data = new byte[size + 8];
        data[3] = (byte) size;
        System.arraycopy("ftyp".getBytes(StandardCharsets.ISO_8859_1), 0, data, 4, 4);
        System.arraycopy(major.getBytes(StandardCharsets.ISO_8859_1), 0, data, 8, 4);
        for (int i = 0; i < compatible.length; i++) {
            System.arraycopy(compatible[i].getBytes(StandardCharsets.ISO_8859_1), 0, data, 16 + 4 * i, 4);
        }
        return data;
    }

    @Test
    void theFourFormatsAreRecognisedFromTheirFirstBytes() {
        assertThat(ImageSniffer.detect(jpeg())).contains(ImageFormat.JPEG);
        assertThat(ImageSniffer.detect(png())).contains(ImageFormat.PNG);
        assertThat(ImageSniffer.detect(webp())).contains(ImageFormat.WEBP);
        assertThat(ImageSniffer.detect(ftyp("avif", "mif1", "miaf"))).contains(ImageFormat.AVIF);
        assertThat(ImageSniffer.detect(ftyp("avis"))).contains(ImageFormat.AVIF);
    }

    @Test
    void anAvifThatIsOnlyACompatibleBrandIsStillAvif() {
        assertThat(ImageSniffer.detect(ftyp("mif1", "miaf", "avif"))).contains(ImageFormat.AVIF);
    }

    @Test
    void otherIsoMediaFilesAreNotAvif() {
        assertThat(ImageSniffer.detect(ftyp("isom", "iso2", "mp41"))).isEqualTo(Optional.empty());
        assertThat(ImageSniffer.detect(ftyp("heic", "mif1"))).isEqualTo(Optional.empty());
    }

    @Test
    void aRiffFileThatIsNotWebpIsNotAnImage() {
        byte[] wave = "RIFF$\u0000\u0000\u0000WAVEfmt ".getBytes(StandardCharsets.ISO_8859_1);

        assertThat(ImageSniffer.detect(wave)).isEqualTo(Optional.empty());
    }

    @Test
    void textBehindAnImageNameIsNotAnImage() {
        assertThat(ImageSniffer.detect("this is not a png".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo(Optional.empty());
        assertThat(ImageSniffer.detect("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo(Optional.empty());
    }

    @Test
    void shortAndEmptyInputIsNotAnImage() {
        assertThat(ImageSniffer.detect(new byte[0])).isEqualTo(Optional.empty());
        assertThat(ImageSniffer.detect(new byte[] {(byte) 0xFF, (byte) 0xD8})).isEqualTo(Optional.empty());
        assertThat(ImageSniffer.detect(new byte[] {(byte) 0x89, 'P', 'N', 'G'})).isEqualTo(Optional.empty());
    }
}
