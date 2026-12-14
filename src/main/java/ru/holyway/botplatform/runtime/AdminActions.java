package ru.holyway.botplatform.runtime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;

/**
 * Scripts that used admin-only actions (deleting messages, renaming the chat) before authors had
 * to be chat administrators. They keep working exactly as written; any edit of the source makes
 * the normal rule apply. Keys are "chatId:sha256(source)".
 */
final class AdminActions {

  private static final Set<String> FROZEN = Set.of(
      "-1001079329646:cacc649d3cec266dfe3148c22a426931b28a7d4574bbfd040dd6bfb350c7c0fb",
      "-1001079329646:54e14fb916b38e1f742820ac676387976f6b0fd7a62fa511f7377331e7d5a195",
      "-1001079329646:a89c2ed0693ec99d4cccff93b8d3884526eae14f368925eb642a8eb1693362a2",
      "-1001268340763:8660e919a1b39c0f479478fa9e140cda041327a200cbe21ecca594ca32f9cd52",
      "-1001308370878:b0ca3637ad00c73453dfc13d6f2bf72d452c7d428a60cc0a3900a03bc231e096",
      "-1001308370878:a89c2ed0693ec99d4cccff93b8d3884526eae14f368925eb642a8eb1693362a2",
      "-1001308370878:b4ed6a46da624d38bf1b4725b11242e3e0befed4b506600822a3e5b91a6ac9ba",
      "-1001308370878:a9e16887ab0f9cef092da59e4caafcade051f8ef5925f84f8f26638a70655b51",
      "-1001308370878:c322279dea2b7280d81d36b4b61e7802ef4edd28541a8da89e89293934fd5dbd",
      "-1001308370878:5c69f13349046220a8ed2ad78ef54e25e08f814d774439ec90b33f54151ff246",
      "-1001308370878:a4c9fb94c498b8fdf974e1296e587664863f02f25c59fe9d0558dce92f4a886b",
      "176776536:a22d33ad12be04d3d935ed7f4d041bef3c893882014ac60fda842fabfa5861e8",
      "-1002040696856:b348aee33dafa764c4561b6366f89671c8773c9c79d459d7d4d5b0c9bcd16a24",
      "-1002040696856:052a3b1d0ffa98afeb7eeec4f35056869eefa82342a7d8ae54baee6d6a0e1eb1",
      "-4676563513:a22d33ad12be04d3d935ed7f4d041bef3c893882014ac60fda842fabfa5861e8",
      "-1002854284157:9ad040fecdc1140823fa743015dd0ac2807a2c51599a5620f929d0e72e1956bb");

  private AdminActions() {
  }

  static boolean frozen(String chatId, String source) {
    if (source == null) {
      return false;
    }
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256")
          .digest(source.getBytes(StandardCharsets.UTF_8));
      return FROZEN.contains(chatId + ":" + HexFormat.of().formatHex(hash));
    } catch (Exception e) {
      return false;
    }
  }
}
