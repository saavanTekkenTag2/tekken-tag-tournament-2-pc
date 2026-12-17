// r47 online: the Java side of the network (NetBridge.java) - TLS sockets checked against the phone's certificate
// authorities, and the phone's player key (Android Keystore) - callable from any game thread.
#pragma once
#include <cstddef>
#include <cstdint>
#include <string>

namespace netbridge {

// A TLS connection to host:port (certificate checked for host). > 0 a handle, 0 failed (`error` says why).
int Open(const std::string& host, uint16_t port, int timeoutMs, std::string& error);
// Read timeout in ms (0: wait for ever).
bool SetTimeout(int handle, int ms);
// Blocks for bytes: > 0 read, 0 closed by the server, -1 error, -2 timed out.
int Read(int handle, void* data, size_t size);
bool Write(int handle, const void* data, size_t size);
void Close(int handle);

// The player id (0C70 + 48 bits of the key's hash); 0 = no key on this phone.
uint64_t DeviceId();
// The signed login for a server identity ("dev1:..."); "" = none.
std::string DeviceTicket(const std::string& identity);

} // namespace netbridge
