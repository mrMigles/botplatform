package ru.holyway.botplatform.scripting.engine.js;

import org.graalvm.polyglot.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.management.NotificationEmitter;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryNotificationInfo;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * GraalJS community edition has no per-context heap limit. Strings are capped by an engine
 * option; as a last line of defence this guard cancels every running script when the old
 * generation crosses 85% after a garbage collection, so one script can not take the bot down.
 */
final class JsMemoryGuard {

  private static final Logger LOGGER = LoggerFactory.getLogger(JsMemoryGuard.class);

  private final Set<Context> active = ConcurrentHashMap.newKeySet();

  JsMemoryGuard() {
    try {
      for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
        if (pool.getType() == MemoryType.HEAP && pool.isCollectionUsageThresholdSupported()
            && pool.getUsage().getMax() > 0) {
          pool.setCollectionUsageThreshold((long) (pool.getUsage().getMax() * 0.85));
        }
      }
      NotificationEmitter emitter = (NotificationEmitter) ManagementFactory.getMemoryMXBean();
      emitter.addNotificationListener((notification, handback) -> {
        if (MemoryNotificationInfo.MEMORY_COLLECTION_THRESHOLD_EXCEEDED
            .equals(notification.getType()) && !active.isEmpty()) {
          LOGGER.warn("Heap is almost full, cancelling {} running JS scripts", active.size());
          cancelAll();
        }
      }, null, null);
    } catch (Exception e) {
      LOGGER.warn("Memory guard is not available: {}", e.getMessage());
    }
  }

  void add(Context context) {
    active.add(context);
  }

  void remove(Context context) {
    active.remove(context);
  }

  void cancelAll() {
    for (Context context : active) {
      try {
        context.close(true);
      } catch (Exception ignored) {
        // already closed
      }
    }
  }
}
