// Victorious Framework: AES-128-GCM vectors exactly as adb's Aes128Gcm builds them.
#include <openssl/aead.h>
#include <openssl/digest.h>
#include <openssl/hkdf.h>
#include <openssl/rand.h>
#include <stdio.h>
#include <string.h>
#include <stdint.h>
static void hex(const char* k, const uint8_t* b, size_t n, int last) {
  printf("\"%s\":\"", k); for (size_t i = 0; i < n; i++) printf("%02x", b[i]); printf("\"%s", last ? "" : ",");
}
int main() {
  for (int r = 0; r < 3; r++) {
    uint8_t km[64]; RAND_bytes(km, 64);
    uint8_t key[16]; uint8_t info[] = "adb pairing_auth aes-128-gcm key";
    if (!HKDF(key, 16, EVP_sha256(), km, 64, nullptr, 0, info, sizeof(info) - 1)) return 1;
    EVP_AEAD_CTX ctx; EVP_AEAD_CTX_init(&ctx, EVP_aead_aes_128_gcm(), key, 16, EVP_AEAD_DEFAULT_TAG_LENGTH, nullptr);
    printf("{"); hex("keyMaterial", km, 64, 0); hex("aesKey", key, 16, 0);
    for (uint64_t seq = 0; seq < 2; seq++) {
      uint8_t pt[40]; size_t ptlen = 10 + r * 13 + seq; RAND_bytes(pt, ptlen);
      uint8_t nonce[12] = {0}; memcpy(nonce, &seq, sizeof(seq));
      uint8_t ct[64]; size_t ctlen;
      if (!EVP_AEAD_CTX_seal(&ctx, ct, &ctlen, sizeof(ct), nonce, 12, pt, ptlen, nullptr, 0)) return 2;
      char k1[16], k2[16]; snprintf(k1, 16, "plain%llu", (unsigned long long)seq); snprintf(k2, 16, "sealed%llu", (unsigned long long)seq);
      hex(k1, pt, ptlen, 0); hex(k2, ct, ctlen, seq == 1);
    }
    printf("}\n"); EVP_AEAD_CTX_cleanup(&ctx);
  }
  return 0;
}
