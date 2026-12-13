package ru.holyway.botplatform.scripting.http;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;

import static org.junit.jupiter.api.Assertions.*;

class PublicOnlyDnsResolverTest {

  private static boolean internal(String literal) throws UnknownHostException {
    return ScriptHttpClient.PublicOnlyDnsResolver.isInternal(InetAddress.getByName(literal));
  }

  @Test
  void internalAddresses() throws Exception {
    for (String ip : new String[]{"127.0.0.1", "127.1.2.3", "10.0.0.1", "192.168.1.1",
        "172.16.0.1", "172.31.255.255", "169.254.169.254", "100.64.0.1", "100.127.255.255",
        "0.0.0.0", "::1", "fc00::1", "fd12:3456::1", "fe80::1", "224.0.0.1"}) {
      assertTrue(internal(ip), ip);
    }
  }

  @Test
  void publicAddresses() throws Exception {
    for (String ip : new String[]{"8.8.8.8", "1.1.1.1", "172.32.0.1", "100.63.0.1",
        "100.128.0.1", "2606:4700:4700::1111"}) {
      assertFalse(internal(ip), ip);
    }
  }

  @Test
  void rawBytesAddress() throws Exception {
    assertTrue(ScriptHttpClient.PublicOnlyDnsResolver.isInternal(
        InetAddress.getByAddress(new byte[]{10, 1, 2, 3})));
  }

  @Test
  void resolveRejectsLoopbackLiteral() {
    assertThrows(UnknownHostException.class,
        () -> new ScriptHttpClient.PublicOnlyDnsResolver().resolve("127.0.0.1"));
  }
}
