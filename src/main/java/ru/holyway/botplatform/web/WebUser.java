package ru.holyway.botplatform.web;

import ru.holyway.botplatform.storage.WebAuthStore;

/** The authenticated browser user, attached to the request by {@link WebSecurityFilter}. */
public record WebUser(WebAuthStore.Session session) {

  public static final String ATTRIBUTE = "bp.webUser";

  public long id() {
    return session.userId();
  }

  public String name() {
    return session.userName();
  }
}
