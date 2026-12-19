package ru.holyway.botplatform.scripting.media;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Runs the {@code ffmpeg} binary on a temporary copy of the file. The input is untrusted, so
 * ffmpeg may only read the local temp file ({@code protocol_whitelist}) through a fixed list of
 * plain media demuxers ({@code format_whitelist}: no playlists, no concat lists, nothing that
 * could reference other files or URLs). Output size and run time are bounded, and only a few
 * conversions run at the same time.
 */
public class FfmpegMediaConverter implements MediaConverter {

  static final String FORMATS = "wav,w64,mp3,ogg,flac,aiff,caf,aac,amr,"
      + "mov,mp4,m4a,3gp,3g2,mj2,matroska,webm,avi,asf,wv,ape,au,voc,mpeg";

  private final String binary;
  private final Duration timeout;
  private final long maxOutputBytes;
  private final Semaphore slots;

  public FfmpegMediaConverter(String binary, Duration timeout, long maxOutputBytes,
                              int concurrent) {
    this.binary = binary == null || binary.isBlank() ? "ffmpeg" : binary;
    this.timeout = timeout;
    this.maxOutputBytes = maxOutputBytes;
    this.slots = new Semaphore(Math.max(1, concurrent));
  }

  /** ffmpeg from {@code FFMPEG_PATH} or {@code PATH}, 20 s, 20 MB, 2 at a time. */
  public static FfmpegMediaConverter fromEnvironment() {
    return new FfmpegMediaConverter(System.getenv("FFMPEG_PATH"), Duration.ofSeconds(20),
        20L * 1024 * 1024, 2);
  }

  List<String> command(Path in, Path out, String target) {
    List<String> cmd = new ArrayList<>(List.of(binary, "-hide_banner", "-loglevel", "error",
        "-nostdin", "-y", "-threads", "1",
        "-protocol_whitelist", "file", "-format_whitelist", FORMATS,
        "-i", in.toString(),
        "-vn", "-sn", "-dn", "-map_metadata", "-1", "-fs", String.valueOf(maxOutputBytes)));
    if (target.equals("voice")) {
      cmd.addAll(List.of("-ac", "1", "-ar", "48000", "-c:a", "libopus", "-b:a", "48k",
          "-application", "voip", "-f", "ogg"));
    } else {
      cmd.addAll(List.of("-c:a", "libmp3lame", "-q:a", "4", "-f", "mp3"));
    }
    cmd.add(out.toString());
    return cmd;
  }

  @Override
  public Result convert(byte[] input, String target) throws Exception {
    String kind = MediaConverter.normalizeTarget(target);
    if (input == null || input.length == 0) {
      throw new IllegalArgumentException("Пустой файл");
    }
    if (!slots.tryAcquire(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
      throw new IllegalStateException("Конвертер занят, попробуйте позже");
    }
    Path dir = Files.createTempDirectory("botmedia");
    try {
      Path in = dir.resolve("input");
      Path out = dir.resolve(kind.equals("voice") ? "output.ogg" : "output.mp3");
      Files.write(in, input);
      Process process;
      try {
        process = new ProcessBuilder(command(in, out, kind))
            .directory(dir.toFile())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(dir.resolve("stderr").toFile())
            .start();
        process.getOutputStream().close();
      } catch (IOException e) {
        throw new IllegalStateException("Конвертация аудио недоступна: на сервере не установлен "
            + "ffmpeg", e);
      }
      if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        process.destroyForcibly();
        throw new IllegalStateException("Конвертация длилась дольше " + timeout.toSeconds()
            + " с");
      }
      if (process.exitValue() != 0 || !Files.exists(out) || Files.size(out) == 0) {
        String error = Files.exists(dir.resolve("stderr"))
            ? Files.readString(dir.resolve("stderr")).strip() : "";
        if (error.length() > 300) {
          error = error.substring(error.length() - 300);
        }
        throw new IllegalArgumentException("Не удалось сконвертировать файл"
            + (error.isEmpty() ? "" : ": " + error.replace(dir.toString(), "")));
      }
      byte[] data = Files.readAllBytes(out);
      return kind.equals("voice") ? new Result(data, "ogg", "audio/ogg")
          : new Result(data, "mp3", "audio/mpeg");
    } finally {
      slots.release();
      try (var files = Files.list(dir)) {
        files.forEach(p -> p.toFile().delete());
      } catch (IOException ignored) {
        // best effort
      }
      dir.toFile().delete();
    }
  }
}
