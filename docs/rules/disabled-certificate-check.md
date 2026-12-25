# disabled-certificate-check

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Code that accepts every TLS certificate, or a certificate that was made for another host. The connection is still encrypted, but nobody knows with whom. Anyone on the way can read and change what goes through it.

```text
warning[disabled-certificate-check]: this accepts the certificate of any server
 --> src/main/java/com/example/TrustAll.java:12:5
   = evidence: `checkServerTrusted` does nothing, and only an exception refuses a certificate
   = evidence: anyone between the two can then read and change what is sent
   = fix: put the certificate of the server into a trust store and leave the checks on
   = legit if: the connection never leaves this machine — suppress with `// jakiri-ignore[disabled-certificate-check]: <reason>`
```

## Fix

Give the client a trust store with the certificate of the server:

```java
var trusted = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
trusted.init(keyStoreWithTheCertificate);
```

## When it stays silent

- `checkServerTrusted` throws an exception or calls something that may.
- The `HostnameVerifier` looks at the host.

## Suppression

```java
// jakiri-ignore[disabled-certificate-check]: talks to the container next to it
public void checkServerTrusted(X509Certificate[] chain, String type) {}
```

Also supports `// jakiri-ignore-file[disabled-certificate-check]: <reason>` and `@SuppressWarnings("jakiri:disabled-certificate-check")` with an adjacent `// <reason>` comment.
