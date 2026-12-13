package ru.holyway.botplatform.storage;

import java.time.Duration;

/** Distributed lease used for leader election between bot instances. */
public interface LeaseStore {

  /** Acquires or renews the lease; returns true when {@code owner} holds it afterwards. */
  boolean tryAcquire(String name, String owner, Duration ttl);

  void release(String name, String owner);
}
