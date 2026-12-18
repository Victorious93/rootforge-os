// Victorious Framework: a local stand-in for adbd's pairing server, written the way
// AOSP adb's pairing_connection.cpp / pairing_auth.cpp / aes_128_gcm.cpp / tls_connection.cpp
// use BoringSSL. One connection, then exit. Usage: pair_server <port> <code>
#include <openssl/aead.h>
#include <openssl/bytestring.h>
#include <openssl/curve25519.h>
#include <openssl/digest.h>
#include <openssl/evp.h>
#include <openssl/hkdf.h>
#include <openssl/rsa.h>
#include <openssl/ssl.h>
#include <openssl/x509.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>
#include <vector>

static bool read_full(SSL* ssl, uint8_t* p, size_t n) { while (n) { int r = SSL_read(ssl, p, (int)n); if (r <= 0) return false; p += r; n -= r; } return true; }
static bool write_full(SSL* ssl, const uint8_t* p, size_t n) { while (n) { int r = SSL_write(ssl, p, (int)n); if (r <= 0) return false; p += r; n -= r; } return true; }
static int verify_any(X509_STORE_CTX*, void*) { return 1; }

struct Gcm { EVP_AEAD_CTX ctx; uint64_t enc = 0, dec = 0; };

int main(int argc, char** argv) {
  int port = atoi(argv[1]); const char* code = argv[2];
  // Self-signed RSA certificate for the server.
  bssl::UniquePtr<EVP_PKEY> pkey(EVP_PKEY_new());
  RSA* rsa = RSA_new(); BIGNUM* e = BN_new(); BN_set_word(e, 65537); RSA_generate_key_ex(rsa, 2048, e, nullptr);
  EVP_PKEY_assign_RSA(pkey.get(), rsa);
  bssl::UniquePtr<X509> x509(X509_new());
  X509_set_version(x509.get(), 2); ASN1_INTEGER_set(X509_get_serialNumber(x509.get()), 1);
  X509_gmtime_adj(X509_getm_notBefore(x509.get()), 0); X509_gmtime_adj(X509_getm_notAfter(x509.get()), 86400);
  X509_set_pubkey(x509.get(), pkey.get());
  X509_NAME* nm = X509_get_subject_name(x509.get());
  X509_NAME_add_entry_by_txt(nm, "CN", MBSTRING_ASC, (const unsigned char*)"adbd-test", -1, -1, 0);
  X509_set_issuer_name(x509.get(), nm); X509_sign(x509.get(), pkey.get(), EVP_sha256());

  bssl::UniquePtr<SSL_CTX> sctx(SSL_CTX_new(TLS_method()));
  SSL_CTX_set_min_proto_version(sctx.get(), TLS1_3_VERSION);
  SSL_CTX_set_max_proto_version(sctx.get(), TLS1_3_VERSION);
  SSL_CTX_use_certificate(sctx.get(), x509.get()); SSL_CTX_use_PrivateKey(sctx.get(), pkey.get());
  SSL_CTX_set_cert_verify_callback(sctx.get(), verify_any, nullptr);
  SSL_CTX_set_verify(sctx.get(), SSL_VERIFY_PEER | SSL_VERIFY_FAIL_IF_NO_PEER_CERT, nullptr);

  int ls = socket(AF_INET, SOCK_STREAM, 0); int one = 1; setsockopt(ls, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
  sockaddr_in a{}; a.sin_family = AF_INET; a.sin_port = htons(port); a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  if (bind(ls, (sockaddr*)&a, sizeof(a)) || listen(ls, 1)) { perror("bind"); return 1; }
  printf("listening\n"); fflush(stdout);
  int fd = accept(ls, nullptr, nullptr);
  bssl::UniquePtr<SSL> ssl(SSL_new(sctx.get())); SSL_set_fd(ssl.get(), fd);
  if (SSL_accept(ssl.get()) != 1) { printf("RESULT tls-handshake-failed\n"); return 2; }
  printf("tls %s client-cert=%s\n", SSL_get_version(ssl.get()), SSL_get_peer_certificate(ssl.get()) ? "yes" : "no");

  static const char kExportedKeyLabel[] = "adb-label";
  std::vector<uint8_t> pswd(code, code + strlen(code)); uint8_t ekm[64];
  if (!SSL_export_keying_material(ssl.get(), ekm, 64, kExportedKeyLabel, sizeof(kExportedKeyLabel), nullptr, 0, false)) return 3;
  pswd.insert(pswd.end(), ekm, ekm + 64);

  static const uint8_t kClientName[] = "adb pair client"; static const uint8_t kServerName[] = "adb pair server";
  SPAKE2_CTX* sp = SPAKE2_CTX_new(spake2_role_bob, kServerName, sizeof(kServerName), kClientName, sizeof(kClientName));
  uint8_t mine[32]; size_t ml; SPAKE2_generate_msg(sp, mine, &ml, 32, pswd.data(), pswd.size());

  uint8_t hdr[6];
  if (!read_full(ssl.get(), hdr, 6) || hdr[0] != 1 || hdr[1] != 0) { printf("RESULT bad-spake-header\n"); return 4; }
  uint32_t n = ntohl(*(uint32_t*)(hdr + 2)); std::vector<uint8_t> theirs(n); read_full(ssl.get(), theirs.data(), n);
  uint8_t out_hdr[6] = {1, 0}; *(uint32_t*)(out_hdr + 2) = htonl(32);
  write_full(ssl.get(), out_hdr, 6); write_full(ssl.get(), mine, 32);
  uint8_t km[64]; size_t kl;
  if (!SPAKE2_process_msg(sp, km, &kl, 64, theirs.data(), theirs.size())) { printf("RESULT spake-process-failed\n"); return 5; }
  uint8_t key[16]; uint8_t info[] = "adb pairing_auth aes-128-gcm key";
  HKDF(key, 16, EVP_sha256(), km, kl, nullptr, 0, info, sizeof(info) - 1);
  Gcm g; EVP_AEAD_CTX_init(&g.ctx, EVP_aead_aes_128_gcm(), key, 16, EVP_AEAD_DEFAULT_TAG_LENGTH, nullptr);

  if (!read_full(ssl.get(), hdr, 6) || hdr[0] != 1 || hdr[1] != 1) { printf("RESULT bad-peerinfo-header\n"); return 6; }
  n = ntohl(*(uint32_t*)(hdr + 2)); std::vector<uint8_t> sealed(n); read_full(ssl.get(), sealed.data(), n);
  std::vector<uint8_t> plain(n); size_t pl; uint8_t nonce[12] = {0}; memcpy(nonce, &g.dec, 8);
  if (!EVP_AEAD_CTX_open(&g.ctx, plain.data(), &pl, plain.size(), nonce, 12, sealed.data(), sealed.size(), nullptr, 0)) {
    printf("RESULT wrong-code (client peer info did not decrypt)\n"); close(fd); return 0;
  }
  g.dec++;
  printf("client-peerinfo size=%zu type=%d data=%s\n", pl, plain[0], (const char*)plain.data() + 1);

  std::vector<uint8_t> mine_info(8192, 0); mine_info[0] = 1; strcpy((char*)mine_info.data() + 1, "rootforge-test-guid");
  std::vector<uint8_t> out(8192 + 16); size_t ol; memset(nonce, 0, 12); memcpy(nonce, &g.enc, 8);
  EVP_AEAD_CTX_seal(&g.ctx, out.data(), &ol, out.size(), nonce, 12, mine_info.data(), 8192, nullptr, 0); g.enc++;
  uint8_t ph[6] = {1, 1}; *(uint32_t*)(ph + 2) = htonl((uint32_t)ol);
  write_full(ssl.get(), ph, 6); write_full(ssl.get(), out.data(), ol);
  printf("RESULT paired\n"); fflush(stdout);
  SSL_shutdown(ssl.get()); close(fd);
  return 0;
}
