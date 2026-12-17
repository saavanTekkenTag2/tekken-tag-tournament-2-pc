// Android: replaces community_tls.cpp (TLS over Windows SChannel). r47: the online server runs behind Cloudflare
// (server-cf/): the game's byte stream to it goes in WebSocket binary messages (wss://<host>/ws) over a TLS socket the
// phone's own Java stack opens and checks - certificate chain and host name, like a browser (netbridge_android.cpp).
// The server's "fingerprint" the client pins and signs its login for is that of the host name: SHA-256("ttt2-wss:" +
// host in lower case), the same as server-cf/src/devauth.js identityFor (Cloudflare's certificates change).
// A port of 28200 (the community servers' default) means 443 here: the address "host" alone is enough.
// socket_ holds the bridge's handle while connected; in_ the raw WebSocket bytes, plain_ the messages' payloads.
#include "community_tls.h"
#include "netbridge_android.h"
#include <algorithm>
#include <cctype>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <random>

extern "C" void Ttt2Sha256(const void* data, size_t size, uint8_t out[32]);   // win32_core.cpp

namespace community {
namespace {

int64_t NowUs()
{
    return std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

void RandomBytes(uint8_t* out, size_t n)
{
    static thread_local std::mt19937_64 rng{ std::random_device{}() ^ uint64_t(NowUs()) };
    for (size_t i = 0; i < n; ++i) out[i] = uint8_t(rng());
}

std::string Base64(const uint8_t* p, size_t n)
{
    static const char* t = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    std::string out;
    for (size_t i = 0; i < n; i += 3)
    {
        const uint32_t v = uint32_t(p[i]) << 16 | (i + 1 < n ? uint32_t(p[i + 1]) << 8 : 0) | (i + 2 < n ? p[i + 2] : 0);
        out += t[(v >> 18) & 63];
        out += t[(v >> 12) & 63];
        out += i + 1 < n ? t[(v >> 6) & 63] : '=';
        out += i + 2 < n ? t[v & 63] : '=';
    }
    return out;
}

// Applies the read deadline (or none) on this handle before a blocking read.
void ApplyDeadline(int handle, int64_t deadlineUs)
{
    static thread_local int lastHandle = 0;
    static thread_local int64_t lastDeadline = -1;
    if (handle == lastHandle && deadlineUs == lastDeadline && !deadlineUs) return;   // "for ever" already set
    int ms = 0;
    if (deadlineUs) ms = int(std::max<int64_t>(1, (deadlineUs - NowUs()) / 1000));
    netbridge::SetTimeout(handle, ms);
    lastHandle = handle;
    lastDeadline = deadlineUs;
}

} // namespace

TlsStream::~TlsStream() { Close(); }

bool TlsStream::Connect(const std::string& hostIn, uint16_t port, int timeoutMs,
                        const std::function<bool(const uint8_t (&)[32])>& verify, std::string& error)
{
    Close();
    std::string host = hostIn;
    for (char& c : host) c = char(std::tolower(static_cast<unsigned char>(c)));
    if (port == 28200) port = 443;
    // The identity first: a pinned server that is not this one is refused before anything is sent.
    const std::string seed = "ttt2-wss:" + host;
    uint8_t fp[32];
    Ttt2Sha256(seed.data(), seed.size(), fp);
    if (verify && !verify(fp)) { error = "the server is not the one saved under this address"; return false; }

    std::string why;
    const int handle = netbridge::Open(host, port, timeoutMs, why);
    if (handle <= 0) { error = "could not reach " + host + " (" + why + ")"; return false; }
    socket_ = handle;
    in_.clear();
    plain_.clear();
    plainAt_ = 0;

    uint8_t key[16];
    RandomBytes(key, sizeof(key));
    const std::string request = "GET /ws HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                                "Sec-WebSocket-Key: " + Base64(key, sizeof(key)) + "\r\nSec-WebSocket-Version: 13\r\n"
                                "User-Agent: TTT2-Android\r\n\r\n";
    if (!netbridge::Write(handle, request.data(), request.size())) { error = "the server closed the connection"; Close(); return false; }
    // The answer's header (101 Switching Protocols); bytes after it are already WebSocket frames.
    std::string header;
    for (;;)
    {
        const size_t end = header.find("\r\n\r\n");
        if (end != std::string::npos)
        {
            in_.assign(header.begin() + end + 4, header.end());
            header.resize(end);
            break;
        }
        if (header.size() > 16384) { error = "the server's answer was not understood"; Close(); return false; }
        ApplyDeadline(handle, deadlineUs_ ? deadlineUs_ : NowUs() + int64_t(timeoutMs) * 1000);
        char chunk[2048];
        const int n = netbridge::Read(handle, chunk, sizeof(chunk));
        if (n <= 0) { error = n == -2 ? "the server did not answer in time" : "the server closed the connection"; Close(); return false; }
        header.append(chunk, size_t(n));
    }
    if (header.compare(0, 12, "HTTP/1.1 101") != 0)
    {
        const size_t eol = header.find("\r\n");
        error = "the server refused the game's connection (" + header.substr(0, std::min<size_t>(eol, 80)) + ")";
        Close();
        return false;
    }
    protocol_ = "TLS + WebSocket";
    return true;
}

bool TlsStream::Send(const void* data, size_t size)
{
    std::lock_guard l(sendMutex_);
    const int handle = socket_;
    if (handle == INVALID_SOCKET) return false;
    // One binary message, masked (RFC 6455: a client masks every frame).
    std::vector<uint8_t> frame;
    frame.reserve(size + 14);
    frame.push_back(0x82);
    if (size < 126) frame.push_back(uint8_t(0x80 | size));
    else if (size <= 0xFFFF) { frame.push_back(0x80 | 126); frame.push_back(uint8_t(size >> 8)); frame.push_back(uint8_t(size)); }
    else { frame.push_back(0x80 | 127); for (int i = 7; i >= 0; --i) frame.push_back(uint8_t(uint64_t(size) >> (8 * i))); }
    uint8_t mask[4];
    RandomBytes(mask, 4);
    frame.insert(frame.end(), mask, mask + 4);
    const uint8_t* p = static_cast<const uint8_t*>(data);
    for (size_t i = 0; i < size; ++i) frame.push_back(uint8_t(p[i] ^ mask[i & 3]));
    return netbridge::Write(handle, frame.data(), frame.size());
}

int TlsStream::Recv(void* data, size_t size)
{
    for (;;)
    {
        if (plainAt_ < plain_.size())
        {
            const size_t n = std::min(size, plain_.size() - plainAt_);
            std::memcpy(data, plain_.data() + plainAt_, n);
            plainAt_ += n;
            if (plainAt_ == plain_.size()) { plain_.clear(); plainAt_ = 0; }
            return int(n);
        }
        // A whole frame in in_?
        if (in_.size() >= 2)
        {
            const uint8_t op = in_[0] & 0x0F;
            const bool masked = (in_[1] & 0x80) != 0;
            uint64_t len = in_[1] & 0x7F;
            size_t at = 2;
            bool whole = true;
            if (len == 126) { if (in_.size() < 4) whole = false; else { len = uint64_t(in_[2]) << 8 | in_[3]; at = 4; } }
            else if (len == 127)
            {
                if (in_.size() < 10) whole = false;
                else { len = 0; for (int i = 0; i < 8; ++i) len = len << 8 | in_[2 + i]; at = 10; }
            }
            if (whole && len > (2u << 20)) return -1;                 // more than the protocol ever sends
            if (whole && in_.size() >= at + (masked ? 4 : 0) + len)
            {
                uint8_t mask[4] = {};
                if (masked) { std::memcpy(mask, &in_[at], 4); at += 4; }
                std::vector<uint8_t> payload(in_.begin() + at, in_.begin() + at + size_t(len));
                if (masked) for (size_t i = 0; i < payload.size(); ++i) payload[i] ^= mask[i & 3];
                in_.erase(in_.begin(), in_.begin() + at + size_t(len));
                if (op == 0x2 || op == 0x0) { plain_ = std::move(payload); plainAt_ = 0; continue; }
                if (op == 0x8) return 0;                                   // the server closed
                if (op == 0x9)                                             // ping: pong with the same bytes
                {
                    std::lock_guard l(sendMutex_);
                    std::vector<uint8_t> pong{ 0x8A, uint8_t(0x80 | std::min<size_t>(payload.size(), 125)) };
                    uint8_t m[4];
                    RandomBytes(m, 4);
                    pong.insert(pong.end(), m, m + 4);
                    for (size_t i = 0; i < payload.size() && i < 125; ++i) pong.push_back(uint8_t(payload[i] ^ m[i & 3]));
                    if (socket_ != INVALID_SOCKET) netbridge::Write(socket_, pong.data(), pong.size());
                }
                continue;                                                  // pong / text: nothing for the game
            }
        }
        const int handle = socket_;
        if (handle == INVALID_SOCKET) return -1;
        ApplyDeadline(handle, deadlineUs_);
        uint8_t chunk[16384];
        const int n = netbridge::Read(handle, chunk, sizeof(chunk));
        if (n == 0) return 0;
        if (n < 0) return -1;
        in_.insert(in_.end(), chunk, chunk + n);
    }
}

void TlsStream::Close()
{
    const int handle = socket_;
    socket_ = INVALID_SOCKET;
    if (handle != INVALID_SOCKET) netbridge::Close(handle);
}

void TlsStream::Shutdown()
{
    // Closing the Java socket is what unblocks a read; the handle stays recorded until Close.
    if (socket_ != INVALID_SOCKET) netbridge::Close(socket_);
}

bool TlsStream::PeerAddress(sockaddr_storage&, int&) const { return false; }   // no UDP side behind Cloudflare
bool TlsStream::Handshake(const std::string&, std::string& error) { error = "unused"; return false; }
bool TlsStream::SendRaw(const void*, size_t) { return false; }
bool TlsStream::RecvSome(std::vector<uint8_t>&) { return false; }

bool Sha256(const void* data, size_t size, uint8_t (&out)[32])
{
    Ttt2Sha256(data, size, out);
    return true;
}

} // namespace community
