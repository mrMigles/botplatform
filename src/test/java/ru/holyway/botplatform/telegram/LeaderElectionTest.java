package ru.holyway.botplatform.telegram;

import org.junit.jupiter.api.Test;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.storage.LeaseStore;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LeaderElectionTest {

  static class FakeLease implements LeaseStore {
    boolean acquire;
    boolean throwing;
    final List<String> released = new ArrayList<>();

    @Override
    public boolean tryAcquire(String name, String owner, Duration ttl) {
      if (throwing) {
        throw new RuntimeException("db down");
      }
      return acquire;
    }

    @Override
    public void release(String name, String owner) {
      released.add(name + ":" + owner);
    }
  }

  static class Events implements LeaderElection.Listener {
    int granted;
    int revoked;

    @Override
    public void onGranted() {
      granted++;
    }

    @Override
    public void onRevoked() {
      revoked++;
    }
  }

  private static BotProperties.Ha ha(boolean enabled) {
    return new BotProperties.Ha(enabled, "id", Duration.ofSeconds(30), Duration.ofSeconds(10));
  }

  @Test
  void disabledHaGrantsOnStart() {
    Events ev = new Events();
    FakeLease lease = new FakeLease();
    LeaderElection le = new LeaderElection(lease, ha(false), "i1", ev);
    le.start();
    assertTrue(le.isLeader());
    assertEquals(1, ev.granted);
    le.stop();
    assertEquals(1, ev.revoked);
    assertTrue(lease.released.isEmpty());
  }

  @Test
  void tickGrantsOnceAndRevokesWhenLost() {
    Events ev = new Events();
    FakeLease lease = new FakeLease();
    LeaderElection le = new LeaderElection(lease, ha(true), "i1", ev);
    assertEquals("i1", le.instanceId());
    lease.acquire = false;
    le.tick();
    assertFalse(le.isLeader());
    lease.acquire = true;
    le.tick();
    le.tick();
    assertTrue(le.isLeader());
    assertEquals(1, ev.granted);
    lease.acquire = false;
    le.tick();
    assertFalse(le.isLeader());
    assertEquals(1, ev.revoked);
    le.tick();
    assertEquals(1, ev.revoked);
  }

  @Test
  void stopRevokesAndReleases() {
    Events ev = new Events();
    FakeLease lease = new FakeLease();
    lease.acquire = true;
    LeaderElection le = new LeaderElection(lease, ha(true), "i1", ev);
    le.tick();
    le.stop();
    assertEquals(1, ev.revoked);
    assertEquals(List.of("telegram-leader:i1"), lease.released);
    assertFalse(le.isLeader());
  }

  @Test
  void stopWithoutLeadershipDoesNothing() {
    Events ev = new Events();
    FakeLease lease = new FakeLease();
    new LeaderElection(lease, ha(true), "i1", ev).stop();
    assertEquals(0, ev.revoked);
    assertTrue(lease.released.isEmpty());
  }

  @Test
  void storeErrorKeepsLeadershipWhileLeaseIsFresh() {
    Events ev = new Events();
    FakeLease lease = new FakeLease();
    lease.acquire = true;
    LeaderElection le = new LeaderElection(lease, ha(true), "i1", ev);
    le.tick();
    lease.throwing = true;
    le.tick();
    assertTrue(le.isLeader());
    assertEquals(0, ev.revoked);
  }

  @Test
  void storeErrorRevokesWhenLeaseMayHaveExpired() {
    Events ev = new Events();
    FakeLease lease = new FakeLease();
    lease.acquire = true;
    // heartbeat > ttl: the renewal margin is exhausted right after the first failure
    BotProperties.Ha h =
        new BotProperties.Ha(true, "id", Duration.ofSeconds(1), Duration.ofSeconds(5));
    LeaderElection le = new LeaderElection(lease, h, "i1", ev);
    le.tick();
    lease.throwing = true;
    le.tick();
    assertFalse(le.isLeader());
    assertEquals(1, ev.revoked);
  }

  @Test
  void listenerExceptionDoesNotBreakElection() {
    FakeLease lease = new FakeLease();
    lease.acquire = true;
    LeaderElection le = new LeaderElection(lease, ha(true), "i1", new LeaderElection.Listener() {
      @Override
      public void onGranted() {
        throw new IllegalStateException("boom");
      }

      @Override
      public void onRevoked() {
        throw new IllegalStateException("boom");
      }
    });
    assertDoesNotThrow(le::tick);
    assertDoesNotThrow(le::stop);
  }
}
