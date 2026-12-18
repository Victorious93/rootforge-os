// Victorious Framework: emits SPAKE2 known-answer vectors from BoringSSL for RootForge tests.
#include <openssl/curve25519.h>
#include <openssl/rand.h>
#include <stdio.h>
#include <string.h>
#include <stdint.h>

struct ctx_prefix { uint8_t private_key[32]; uint8_t my_msg[32]; uint8_t password_scalar[32]; uint8_t password_hash[64]; };

static void hex(const char* k, const uint8_t* b, size_t n, int last) {
  printf("\"%s\":\"", k); for (size_t i = 0; i < n; i++) printf("%02x", b[i]); printf("\"%s", last ? "" : ",");
}

int main(int argc, char** argv) {
  static const uint8_t client[] = "adb pair client";
  static const uint8_t server[] = "adb pair server";
  int runs = argc > 1 ? atoi(argv[1]) : 4;
  for (int r = 0; r < runs; r++) {
    uint8_t pw[6 + 64];
    size_t pwlen;
    if (r == 0) { memcpy(pw, "123456", 6); pwlen = 6; }
    else { memcpy(pw, "654321", 6); RAND_bytes(pw + 6, 64); pwlen = 70; }
    SPAKE2_CTX* a = SPAKE2_CTX_new(spake2_role_alice, client, sizeof(client), server, sizeof(server));
    SPAKE2_CTX* b = SPAKE2_CTX_new(spake2_role_bob, server, sizeof(server), client, sizeof(client));
    uint8_t am[32], bm[32], ak[64], bk[64]; size_t l1, l2, k1, k2;
    if (!SPAKE2_generate_msg(a, am, &l1, 32, pw, pwlen) || !SPAKE2_generate_msg(b, bm, &l2, 32, pw, pwlen)) return 1;
    if (!SPAKE2_process_msg(a, ak, &k1, 64, bm, 32) || !SPAKE2_process_msg(b, bk, &k2, 64, am, 32)) return 2;
    if (k1 != 64 || memcmp(ak, bk, 64) != 0) return 3;
    const ctx_prefix* ap = (const ctx_prefix*)a; const ctx_prefix* bp = (const ctx_prefix*)b;
    printf("{");
    hex("password", pw, pwlen, 0);
    hex("alicePrivate", ap->private_key, 32, 0);
    hex("bobPrivate", bp->private_key, 32, 0);
    hex("passwordScalar", ap->password_scalar, 32, 0);
    hex("aliceMsg", am, 32, 0);
    hex("bobMsg", bm, 32, 0);
    hex("key", ak, 64, 1);
    printf("}\n");
    SPAKE2_CTX_free(a); SPAKE2_CTX_free(b);
  }
  return 0;
}
