// Victorious Framework: a local stand-in for adbd's Wireless debugging connect port, the
// way AOSP adb's transport.cpp (A_STLS) and tls_connection.cpp use BoringSSL. It reads the
// host's CNXN in the clear, answers STLS, waits for the host's STLS, runs a TLS 1.3 server
// handshake that requires a client certificate and lists an unrelated "issuer" in its
// certificate request (adbd lists one per paired key), prints the SHA-256 of the client
// certificate's public key, then sends CNXN over TLS. One connection, then exit.
// Usage: connect_server <port>
#include <openssl/digest.h>
#include <openssl/evp.h>
#include <openssl/rsa.h>
#include <openssl/sha.h>
#include <openssl/ssl.h>
#include <openssl/x509.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>
#include <string>
#include <vector>

static const uint32_t A_CNXN = 0x4e584e43, A_STLS = 0x534C5453, A_STLS_VERSION = 0x01000000, A_VERSION = 0x01000001;

static bool fd_read(int fd, uint8_t* p, size_t n) { while (n) { ssize_t r = read(fd, p, n); if (r <= 0) return false; p += r; n -= r; } return true; }
static bool fd_write(int fd, const uint8_t* p, size_t n) { while (n) { ssize_t r = write(fd, p, n); if (r <= 0) return false; p += r; n -= r; } return true; }
static bool ssl_write(SSL* s, const uint8_t* p, size_t n) { while (n) { int r = SSL_write(s, p, (int)n); if (r <= 0) return false; p += r; n -= r; } return true; }
static uint32_t le32(const uint8_t* p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }
static void put32(uint8_t* p, uint32_t v) { p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24; }
static std::vector<uint8_t> header(uint32_t cmd, uint32_t a0, uint32_t a1, const std::string& payload) {
  std::vector<uint8_t> h(24); uint32_t sum = 0; for (unsigned char c : payload) sum += c;
  put32(&h[0], cmd); put32(&h[4], a0); put32(&h[8], a1); put32(&h[12], (uint32_t)payload.size()); put32(&h[16], sum); put32(&h[20], cmd ^ 0xffffffff);
  return h;
}
static int verify_any(X509_STORE_CTX*, void*) { return 1; }

int main(int argc, char** argv) {
  int port = atoi(argv[1]);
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
  // adbd names each paired key in the CA list; this name matches no key the client has.
  bssl::UniquePtr<STACK_OF(X509_NAME)> cas(sk_X509_NAME_new_null());
  X509_NAME* ca = X509_NAME_new();
  X509_NAME_add_entry_by_txt(ca, "O", MBSTRING_ASC, (const unsigned char*)"AdbKey-0", -1, -1, 0);
  X509_NAME_add_entry_by_txt(ca, "CN", MBSTRING_ASC, (const unsigned char*)"0000000000000000000000000000000000000000000000000000000000000000", -1, -1, 0);
  sk_X509_NAME_push(cas.get(), ca);
  SSL_CTX_set_client_CA_list(sctx.get(), cas.release());

  int ls = socket(AF_INET, SOCK_STREAM, 0); int one = 1; setsockopt(ls, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
  sockaddr_in a{}; a.sin_family = AF_INET; a.sin_port = htons(port); a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  if (bind(ls, (sockaddr*)&a, sizeof(a)) || listen(ls, 1)) { perror("bind"); return 1; }
  printf("listening\n"); fflush(stdout);
  int fd = accept(ls, nullptr, nullptr);

  uint8_t h[24];
  if (!fd_read(fd, h, 24) || le32(h) != A_CNXN) { printf("RESULT no-cnxn\n"); return 2; }
  std::vector<uint8_t> payload(le32(h + 12)); fd_read(fd, payload.data(), payload.size());
  printf("host-cnxn version=0x%08x banner=%.*s\n", le32(h + 4), (int)payload.size(), (const char*)payload.data());
  auto stls = header(A_STLS, A_STLS_VERSION, 0, ""); fd_write(fd, stls.data(), stls.size());
  if (!fd_read(fd, h, 24) || le32(h) != A_STLS) { printf("RESULT no-host-stls\n"); return 3; }
  printf("host-stls version=0x%08x\n", le32(h + 4)); fflush(stdout);

  bssl::UniquePtr<SSL> ssl(SSL_new(sctx.get())); SSL_set_fd(ssl.get(), fd);
  if (SSL_accept(ssl.get()) != 1) { printf("RESULT tls-handshake-failed\n"); return 4; }
  bssl::UniquePtr<X509> peer(SSL_get_peer_certificate(ssl.get()));
  if (!peer) { printf("RESULT no-client-cert\n"); return 5; }
  uint8_t* der = nullptr; int dl = i2d_X509_PUBKEY(X509_get_X509_PUBKEY(peer.get()), &der);
  uint8_t md[32]; SHA256(der, dl, md); OPENSSL_free(der);
  printf("tls %s client-spki-sha256=", SSL_get_version(ssl.get())); for (int i = 0; i < 32; i++) printf("%02x", md[i]); printf("\n");

  std::string banner = std::string("device::ro.product.name=harness;ro.product.model=Harness;ro.product.device=harness;") + '\0';
  auto cnxn = header(A_CNXN, A_VERSION, 1024 * 1024, banner);
  ssl_write(ssl.get(), cnxn.data(), cnxn.size()); ssl_write(ssl.get(), (const uint8_t*)banner.data(), banner.size());
  printf("RESULT connected\n"); fflush(stdout);
  uint8_t sink[64]; SSL_read(ssl.get(), sink, sizeof(sink));  // wait for the client to close
  SSL_shutdown(ssl.get()); close(fd);
  return 0;
}
