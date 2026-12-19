package ru.holyway.botplatform.scripting.media;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Runs the real ffmpeg when it is installed (it is in the Docker image). */
public class FfmpegMediaConverterTest {

  static final FfmpegMediaConverter CONVERTER = new FfmpegMediaConverter("ffmpeg",
      Duration.ofSeconds(20), 5_000_000, Duration.ofMinutes(2));

  @BeforeAll
  static void ffmpegInstalled() {
    boolean installed;
    try {
      installed = new ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0;
    } catch (Exception e) {
      installed = false;
    }
    assumeTrue(installed, "ffmpeg is not installed");
  }

  /** One second of a 440 Hz tone, 16 bit PCM, 44.1 kHz stereo. */
  public static byte[] wav() {
    return wav(1);
  }

  static byte[] wav(int seconds) {
    int rate = 44100;
    int channels = 2;
    int samples = rate * seconds;
    ByteBuffer data = ByteBuffer.allocate(samples * channels * 2).order(ByteOrder.LITTLE_ENDIAN);
    for (int i = 0; i < samples; i++) {
      short value = (short) (Math.sin(2 * Math.PI * 440 * i / rate) * 8000);
      for (int c = 0; c < channels; c++) {
        data.putShort(value);
      }
    }
    ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
    header.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + data.capacity())
        .put("WAVE".getBytes(StandardCharsets.US_ASCII))
        .put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1)
        .putShort((short) channels).putInt(rate).putInt(rate * channels * 2)
        .putShort((short) (channels * 2)).putShort((short) 16)
        .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(data.capacity());
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes(header.array());
    out.writeBytes(data.array());
    return out.toByteArray();
  }

  @Test
  void wavBecomesOggOpusVoice() throws Exception {
    MediaConverter.Result result = CONVERTER.convert(wav(), "voice");
    assertEquals("ogg", result.extension());
    assertEquals("audio/ogg", result.mimeType());
    String head = new String(result.data(), 0, Math.min(200, result.data().length),
        StandardCharsets.ISO_8859_1);
    assertTrue(head.startsWith("OggS"));
    assertTrue(head.contains("OpusHead"));
  }

  @Test
  void wavBecomesMp3() throws Exception {
    MediaConverter.Result result = CONVERTER.convert(wav(), "mp3");
    assertEquals("audio/mpeg", result.mimeType());
    assertTrue(result.data().length > 1000);
  }

  @Test
  void playlistsCanNotReadOtherFiles() {
    byte[] playlist = "#EXTM3U\n#EXTINF:1,\nfile:///etc/passwd\n"
        .getBytes(StandardCharsets.US_ASCII);
    Exception e = assertThrows(IllegalArgumentException.class,
        () -> CONVERTER.convert(playlist, "voice"));
    assertTrue(e.getMessage().startsWith("Не удалось сконвертировать файл"));
  }

  @Test
  void unknownTargetIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> CONVERTER.convert(wav(), "flac"));
  }

  @Test
  void longMediaIsCutToTheMaximumDuration() throws Exception {
    FfmpegMediaConverter shortLimit = new FfmpegMediaConverter("ffmpeg", Duration.ofSeconds(20),
        5_000_000, Duration.ofSeconds(1));
    byte[] cut = shortLimit.convert(wav(4), "mp3").data();
    byte[] full = CONVERTER.convert(wav(4), "mp3").data();
    assertTrue(cut.length * 3 < full.length, cut.length + " vs " + full.length);
  }
}
