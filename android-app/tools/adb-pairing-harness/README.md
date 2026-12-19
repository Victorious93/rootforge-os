# ADB pairing interop harness (Victorious Framework)

Local checks for `:core` `ai.rootforge.os.adbwifi` against BoringSSL, the library adbd
uses. Not run in CI. Nothing here is shipped.

- `kat.cc` prints SPAKE2 vectors (both roles' private scalars, messages and the 64-byte
  key) as JSON lines. They are committed as
  `core/src/test/resources/ai/rootforge/os/adbwifi/spake2-boringssl-vectors.jsonl`.
- `cipher.cc` prints HKDF + AES-128-GCM vectors the way adb's `aes_128_gcm.cpp` builds
  them (`pairing-cipher-boringssl-vectors.jsonl`).
- `pair_server.cc` is a one-shot stand-in for adbd's pairing service: TLS 1.3 server that
  requires a client certificate, keying material exported with the label `"adb-label"`
  plus its NUL, SPAKE2 as bob, then the PeerInfo exchange.

Build BoringSSL from source (for example the copy vendored in the `boring-sys` crate,
checksum from the crates.io index), then:

```
g++ -O1 -I<boringssl>/include kat.cc <build>/libcrypto.a -lpthread -o kat
g++ -O1 -I<boringssl>/include cipher.cc <build>/libcrypto.a -lpthread -o cipher
g++ -O1 -I<boringssl>/include pair_server.cc <build>/libssl.a <build>/libcrypto.a -lpthread -o pair_server
./pair_server 47123 482913 &
RF_PAIR_SERVER_PORT=47123 RF_PAIR_CODE=482913 \
RF_CONSCRYPT_JAR=/path/to/conscrypt-openjdk-uber-2.5.2.jar \
./gradlew :core:test --tests 'ai.rootforge.os.adbwifi.AdbPairingTest' --rerun
```

- `connect_server.cc` is a one-shot stand-in for adbd's Wireless debugging connect port:
  CNXN in the clear, STLS both ways, a TLS 1.3 server that requires a client certificate
  and lists an unrelated issuer (adbd lists one per paired key), then CNXN over TLS.

```
g++ -O1 -I<boringssl>/include connect_server.cc <build>/libssl.a <build>/libcrypto.a -lpthread -o connect_server
./connect_server 47131 &
RF_CONNECT_SERVER_PORT=47131 [RF_CONSCRYPT_JAR=...] ./gradlew :core:test --tests 'ai.rootforge.os.adbwifi.AdbTlsTest' --rerun
```

Set `RF_PAIR_EXPECT=failed` and give the server a different code to check the wrong-code path.
