package ru.holyway.botplatform.scripting.media;

/** Converts audio/video files for scripts (WAV to a voice message, any audio to MP3...). */
public interface MediaConverter {

  /** A converted file: bytes, a suggested file name extension and the MIME type. */
  record Result(byte[] data, String extension, String mimeType) {
  }

  /**
   * @param input  source file bytes (any common audio or video container)
   * @param target {@code voice} (OGG/Opus, mono 48 kHz: a Telegram voice message) or {@code mp3}
   */
  Result convert(byte[] input, String target) throws Exception;

  /** Supported conversion targets. */
  static String normalizeTarget(String target) {
    String t = target == null ? "" : target.trim().toLowerCase(java.util.Locale.ROOT);
    return switch (t) {
      case "voice", "ogg", "opus" -> "voice";
      case "mp3" -> "mp3";
      default -> throw new IllegalArgumentException("Неизвестный формат конвертации: " + target
          + " (поддерживаются voice и mp3)");
    };
  }
}
