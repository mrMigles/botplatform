package ru.holyway.botplatform.scripting.engine.groovy;

import ru.holyway.botplatform.scripting.Script;
import ru.holyway.botplatform.scripting.ScriptContext;
import ru.holyway.botplatform.scripting.ScriptServices;
import ru.holyway.botplatform.scripting.TelegramScriptEntity;
import ru.holyway.botplatform.scripting.engine.CompiledScript;
import ru.holyway.botplatform.scripting.engine.HandleResult;
import ru.holyway.botplatform.scripting.engine.ScheduleSpec;
import ru.holyway.botplatform.scripting.engine.ScriptEvent;
import ru.holyway.botplatform.scripting.entity.MessageScriptEntity;
import ru.holyway.botplatform.scripting.entity.TimePredicate;
import ru.holyway.botplatform.storage.ScriptRecord;

import java.util.List;

public class GroovyCompiledScript implements CompiledScript {

  private final Script script;
  private final boolean legacyUnsafe;

  public GroovyCompiledScript(Script script, boolean legacyUnsafe) {
    this.script = script;
    this.legacyUnsafe = legacyUnsafe;
  }

  public Script script() {
    return script;
  }

  @Override
  public int order() {
    return script.getOrder();
  }

  @Override
  public boolean enabledInSource() {
    return script.isEnabled();
  }

  @Override
  public List<ScheduleSpec> schedules() {
    if (script.getPredicates() instanceof TimePredicate time) {
      return List.of(new ScheduleSpec(time.getTrigger(), time.getTrigger().getExpression()));
    }
    return List.of();
  }

  @Override
  public HandleResult handle(ScriptEvent event, ScriptServices services, ScriptRecord record) {
    ScriptContext ctx = context(event, services);
    if (script.getPredicates() != null && script.check(ctx)) {
      script.execute(ctx);
      return script.isStopable() ? HandleResult.STOP : HandleResult.CONTINUE;
    }
    return HandleResult.SKIPPED;
  }

  @Override
  public void runSchedule(int index, ScriptEvent event, ScriptServices services,
                          ScriptRecord record) {
    script.execute(context(event, services));
  }

  private ScriptContext context(ScriptEvent event, ScriptServices services) {
    return new ScriptContext(new MessageScriptEntity(event.entity()), new TelegramScriptEntity(),
        script).withServices(services);
  }

  @Override
  public boolean legacyUnsafe() {
    return legacyUnsafe;
  }
}
