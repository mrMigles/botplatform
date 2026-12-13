package ru.holyway.botplatform.telegram;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.storage.LeaseStore;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * High availability: any number of instances may run, exactly one of them (the lease holder)
 * polls Telegram and runs cron scripts. Telegram allows only one getUpdates consumer per token,
 * so this is the natural active/passive model. When the leader dies its lease expires and a
 * standby instance takes over within {@code leaseTtl}.
 */
public class LeaderElection {

  public interface Listener {
    void onGranted();

    void onRevoked();
  }

  private static final Logger LOGGER = LoggerFactory.getLogger(LeaderElection.class);
  static final String LEASE = "telegram-leader";

  private final LeaseStore leases;
  private final String instanceId;
  private final Duration ttl;
  private final Duration heartbeat;
  private final boolean enabled;
  private final Listener listener;
  private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
      r -> {
        Thread t = new Thread(r, "leader-election");
        t.setDaemon(true);
        return t;
      });
  private volatile boolean leader;
  private volatile Instant lastRenewed = Instant.EPOCH;

  public LeaderElection(LeaseStore leases, BotProperties.Ha ha, String instanceId,
                        Listener listener) {
    this.leases = leases;
    this.instanceId = instanceId;
    this.ttl = ha.leaseTtl();
    this.heartbeat = ha.heartbeat();
    this.enabled = ha.enabled();
    this.listener = listener;
  }

  public void start() {
    if (!enabled) {
      LOGGER.info("HA is disabled, instance {} acts as the leader", instanceId);
      grant();
      return;
    }
    executor.scheduleWithFixedDelay(this::tick, 0, heartbeat.toMillis(), TimeUnit.MILLISECONDS);
  }

  void tick() {
    try {
      boolean acquired = leases.tryAcquire(LEASE, instanceId, ttl);
      if (acquired) {
        lastRenewed = Instant.now();
        if (!leader) {
          grant();
        }
      } else if (leader) {
        LOGGER.warn("Lease taken over by another instance");
        revoke();
      }
    } catch (Exception e) {
      LOGGER.warn("Leader election failed: {}", e.getMessage());
      // can not renew: step down before the lease expires to avoid two pollers
      if (leader && Instant.now().isAfter(lastRenewed.plus(ttl.minus(heartbeat)))) {
        revoke();
      }
    }
  }

  private synchronized void grant() {
    if (leader) {
      return;
    }
    leader = true;
    LOGGER.info("Instance {} became the leader", instanceId);
    try {
      listener.onGranted();
    } catch (Exception e) {
      LOGGER.error("Could not start leader duties", e);
    }
  }

  private synchronized void revoke() {
    if (!leader) {
      return;
    }
    leader = false;
    LOGGER.info("Instance {} is no longer the leader", instanceId);
    try {
      listener.onRevoked();
    } catch (Exception e) {
      LOGGER.error("Could not stop leader duties", e);
    }
  }

  public void stop() {
    executor.shutdownNow();
    if (leader) {
      revoke();
      if (enabled) {
        try {
          leases.release(LEASE, instanceId);
        } catch (Exception e) {
          LOGGER.warn("Could not release lease: {}", e.getMessage());
        }
      }
    }
  }

  public boolean isLeader() {
    return leader;
  }

  public String instanceId() {
    return instanceId;
  }
}
