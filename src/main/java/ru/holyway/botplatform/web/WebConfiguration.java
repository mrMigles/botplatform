package ru.holyway.botplatform.web;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.holyway.botplatform.config.BotConfiguration.CommandPlugin;
import ru.holyway.botplatform.config.BotProperties;
import ru.holyway.botplatform.runtime.PermissionService;
import ru.holyway.botplatform.runtime.ScriptRuntime;
import ru.holyway.botplatform.storage.ChatInfoStore;
import ru.holyway.botplatform.storage.WebAuthStore;

@Configuration
public class WebConfiguration {

  private static boolean devMode(BotProperties properties) {
    return properties.web().devLogin() && properties.isMemoryStorage();
  }

  @Bean
  public WebAuthService webAuthService(WebAuthStore store, BotProperties properties) {
    return new WebAuthService(store, properties.web());
  }

  @Bean
  public TelegramLoginVerifier telegramLoginVerifier(BotProperties properties) {
    return new TelegramLoginVerifier(properties.telegram().token(), java.time.Duration.ofHours(24));
  }

  @Bean
  public AuthController.WebSettings webSettings(BotProperties properties) {
    return new AuthController.WebSettings(devMode(properties),
        properties.telegram().username());
  }

  @Bean
  public WebAccess webAccess(PermissionService permissions, ChatInfoStore chats,
                             ScriptRuntime runtime, BotProperties properties) {
    return new WebAccess(permissions, chats, runtime, devMode(properties));
  }

  @Bean
  public FilterRegistrationBean<WebSecurityFilter> webSecurityFilter(WebAuthService auth) {
    FilterRegistrationBean<WebSecurityFilter> registration =
        new FilterRegistrationBean<>(new WebSecurityFilter(auth));
    registration.addUrlPatterns("/*");
    registration.setOrder(1);
    return registration;
  }

  @Bean
  public CommandPlugin webCommandPlugin(WebAuthService auth, BotProperties properties) {
    WebCommands commands = new WebCommands(auth);
    ru.holyway.botplatform.command.ScriptViews.setWebEnabled(auth.configured());
    ru.holyway.botplatform.telegram.ui.EditorLinks.configure(
        auth.configured() ? properties.web().baseUrl() : null,
        properties.web().telegramLogin() && properties.telegram().configured());
    return router -> router.register(commands.web()).register(commands.logout())
        .registerCallbacks(commands).registerStart("web", commands::startLink);
  }
}
