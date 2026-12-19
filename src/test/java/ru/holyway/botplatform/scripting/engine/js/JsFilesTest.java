package ru.holyway.botplatform.scripting.engine.js;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.Document;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Voice;
import ru.holyway.botplatform.runtime.IsolatedScriptServices;
import ru.holyway.botplatform.scripting.engine.HandleResult;
import ru.holyway.botplatform.scripting.engine.ScriptCompileException;
import ru.holyway.botplatform.scripting.engine.ScriptEvent;
import ru.holyway.botplatform.scripting.http.ScriptHttpClient;
import ru.holyway.botplatform.telegram.TelegramMessageEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Files in v2 scripts: attachments of messages, downloads, conversion and uploads. */
class JsFilesTest {

  static final JsScriptEngine ENGINE = new JsScriptEngine(
      JsScriptEngineTest.properties(java.time.Duration.ofSeconds(5), 200_000));

  RecordingChatGateway gateway;
  IsolatedScriptServices services;

  @org.junit.jupiter.api.AfterAll
  static void close() {
    ENGINE.close();
  }

  @BeforeEach
  void setUp() {
    gateway = new RecordingChatGateway();
    services = new IsolatedScriptServices(null, 10);
  }

  static Message document(String name, String mime) {
    Message m = JsScriptEngineTest.message(null);
    Document d = new Document();
    d.setFileId("DOC1");
    d.setFileUniqueId("u1");
    d.setFileName(name);
    d.setMimeType(mime);
    d.setFileSize(1234L);
    m.setDocument(d);
    return m;
  }

  JsCompiledScript compile(String source) throws ScriptCompileException {
    return (JsCompiledScript) ENGINE.compile(JsScriptEngineTest.record(source),
        true);
  }

  HandleResult run(JsCompiledScript script, Message message) {
    ScriptEvent event = new ScriptEvent(ScriptEvent.Kind.MESSAGE, JsScriptEngineTest.CHAT,
        new TelegramMessageEntity(message, null, null));
    if (!script.mayHandle(event)) {
      return HandleResult.SKIPPED;
    }
    return script.run(event, services, JsScriptEngineTest.record("x"), gateway,
        (m, u, h, b) -> new ScriptHttpClient.HttpResult(200, "", Map.of())).result();
  }

  @Test
  void wavDocumentIsRepliedAsVoiceMessage() throws Exception {
    JsCompiledScript script = compile("on.file('wav', m => m.replyVoice(m.file.toVoice()))");
    assertEquals(HandleResult.STOP, run(script, document("Запись.WAV", "audio/x-wav")));
    List<RecordingChatGateway.Action> actions = gateway.actions();
    assertEquals(1, actions.size());
    assertEquals("send_voice", actions.get(0).type());
    assertTrue(actions.get(0).text().startsWith("Запись.ogg ("), actions.get(0).text());
    assertEquals(7, actions.get(0).options().replyTo());
  }

  @Test
  void fileFilterSkipsOtherFilesAndText() throws Exception {
    JsCompiledScript script = compile("on.file(['wav', 'audio/flac'], m => m.reply('ok'))");
    assertEquals(HandleResult.SKIPPED, run(script, document("song.mp3", "audio/mpeg")));
    assertEquals(HandleResult.SKIPPED, run(script, JsScriptEngineTest.message("wav")));
    assertEquals(HandleResult.STOP, run(script, document("x", "audio/flac")));
    // no name: the extension comes from the MIME type
    assertEquals(HandleResult.STOP, run(script, document(null, "audio/wav")));
  }

  @Test
  void attachmentDescribesTheFile() throws Exception {
    JsCompiledScript script = compile("on.file(m => m.reply([m.file.kind, m.file.name, m.file.ext,"
        + " m.file.mimeType, m.file.size, m.file.fileId, m.document === m.file].join('|')))");
    run(script, document("a.wav", "audio/x-wav"));
    assertEquals("document|a.wav|wav|audio/x-wav|1234|DOC1|true", gateway.actions().get(0).text());

    Message voice = JsScriptEngineTest.message(null);
    Voice v = new Voice();
    v.setFileId("V1");
    v.setFileUniqueId("vu");
    v.setDuration(3);
    v.setMimeType("audio/ogg");
    voice.setVoice(v);
    run(script, voice);
    assertEquals("voice|voice.ogg|ogg|audio/ogg||V1|false", gateway.actions().get(1).text());
  }

  @Test
  void attachmentsCanBeResentByFileIdAndTextFilesCreated() throws Exception {
    JsCompiledScript script = compile("""
        on.file('wav', m => {
          m.replyAudio(m.file, 'как есть')
          const f = files.fromText('a;b\\n1;2', 'table.csv')
          chat.sendDocument(f, f.name + ' ' + f.size)
          chat.sendVoice(media.toMp3(m.file))
        })""");
    run(script, document("a.wav", "audio/x-wav"));
    List<RecordingChatGateway.Action> actions = gateway.actions();
    assertEquals("send_audio", actions.get(0).type());
    assertEquals("DOC1 | как есть", actions.get(0).text());
    assertEquals("send_document", actions.get(1).type());
    assertEquals("table.csv (7 bytes) | table.csv 7", actions.get(1).text());
    assertEquals("send_voice", actions.get(2).type());
    assertTrue(actions.get(2).text().startsWith("a.mp3 ("));
  }

  @Test
  void forgedFileObjectsAndTopLevelDownloadsAreRejected() throws Exception {
    JsCompiledScript script = compile("on.file(m => chat.sendVoice({handle: 0, name: 'x'}))");
    RuntimeException e = assertThrows(RuntimeException.class,
        () -> run(script, document("a.wav", "audio/x-wav")));
    assertTrue(e.getMessage().contains("Нужен URL"), e.getMessage());

    assertThrows(ScriptCompileException.class,
        () -> compile("files.download('X'); on.file(m => 1)"));
  }

  @Test
  void realFfmpegConversionEndToEnd() throws Exception {
    org.junit.jupiter.api.Assumptions.assumeTrue(ffmpeg(), "ffmpeg is not installed");
    byte[][] sent = new byte[1][];
    var converter = new ru.holyway.botplatform.scripting.media.FfmpegMediaConverter("ffmpeg",
        java.time.Duration.ofSeconds(20), 5_000_000, 1);
    gateway = new RecordingChatGateway() {
      @Override
      public byte[] download(String fileId, long maxBytes) {
        return ru.holyway.botplatform.scripting.media.FfmpegMediaConverterTest.wav();
      }

      @Override
      public ru.holyway.botplatform.scripting.media.MediaConverter.Result convert(byte[] data,
                                                                                  String target)
          throws Exception {
        return converter.convert(data, target);
      }

      @Override
      public int sendFile(String kind, String chatId, byte[] data, String fileName,
                          String caption, SendOptions options) {
        sent[0] = data;
        return super.sendFile(kind, chatId, data, fileName, caption, options);
      }
    };
    JsCompiledScript script = compile("on.file('wav', m => m.replyVoice(m.file.toVoice()))");
    assertEquals(HandleResult.STOP, run(script, document("a.wav", "audio/x-wav")));
    assertEquals("send_voice", gateway.actions().get(0).type());
    assertEquals("OggS", new String(sent[0], 0, 4, java.nio.charset.StandardCharsets.US_ASCII));
  }

  static boolean ffmpeg() {
    try {
      return new ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0;
    } catch (Exception e) {
      return false;
    }
  }
}
