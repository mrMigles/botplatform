package ru.holyway.botplatform.storage.memory;

import ru.holyway.botplatform.storage.LeaseStore;

import java.time.Duration;

/** Single process: whoever asks first is the leader forever. */
public class MemoryLeaseStore implements LeaseStore {

  private volatile String owner;

  @Override
  public synchronized boolean tryAcquire(String name, String candidate, Duration ttl) {
    if (owner == null) {
      owner = candidate;
    }
    return owner.equals(candidate);
  }

  @Override
  public synchronized void release(String name, String candidate) {
    if (candidate.equals(owner)) {
      owner = null;
    }
  }
}
