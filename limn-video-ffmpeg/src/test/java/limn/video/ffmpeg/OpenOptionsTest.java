package limn.video.ffmpeg;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** How a file is opened, said by what differs from the usual: no library is loaded to say it. */
class OpenOptionsTest {

    @Test
    void theDefaultsAreWhatOpeningAFileAloneDoes() {
        FfmpegMedia.Options usual = FfmpegMedia.Options.DEFAULTS;
        assertEquals(new FfmpegMedia.Options(true, FfmpegMedia.DEFAULT_SLOTS, FfmpegMedia.Hardware.PREFER), usual);
    }

    @Test
    void eachChangeLeavesTheRest() {
        FfmpegMedia.Options silent = FfmpegMedia.Options.DEFAULTS.withoutAudio();
        assertEquals(new FfmpegMedia.Options(false, FfmpegMedia.DEFAULT_SLOTS, FfmpegMedia.Hardware.PREFER), silent);
        assertEquals(new FfmpegMedia.Options(false, 8, FfmpegMedia.Hardware.PREFER), silent.withSlots(8));
        FfmpegMedia.Hardware other = FfmpegMedia.Hardware.values()[FfmpegMedia.Hardware.values().length - 1];
        assertEquals(new FfmpegMedia.Options(true, FfmpegMedia.DEFAULT_SLOTS, other),
                FfmpegMedia.Options.DEFAULTS.withHardware(other));
    }

    @Test
    void whatCannotBeOpenedIsRefusedWhereItIsSaid() {
        assertThrows(IllegalArgumentException.class, () -> FfmpegMedia.Options.DEFAULTS.withSlots(0));
        assertThrows(IllegalArgumentException.class, () -> FfmpegMedia.Options.DEFAULTS.withSlots(17));
        assertThrows(NullPointerException.class, () -> FfmpegMedia.Options.DEFAULTS.withHardware(null));
        assertThrows(NullPointerException.class, () -> FfmpegMedia.open(java.nio.file.Path.of("x.mp4"), null));
    }
}
