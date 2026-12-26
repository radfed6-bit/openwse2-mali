// Network shims: WS2_32.dll (Winsock 2), WINHTTP.dll, WININET.dll, and urlmon.dll.
//
// Supports two modes:
//   - Offline (default, `config.online == false`): preserves deterministic offline behavior for
//     host tests (`socket` -> WSAENETDOWN, lookups -> WSAHOST_NOT_FOUND, WinHTTP send ->
//     ERROR_WINHTTP_NAME_NOT_RESOLVED, URLDownloadToFileA -> INET_E_RESOURCE_NOT_FOUND).
//   - Online (`config.online == true`, enabled via `Net::created_hook()` on Android): full POSIX
//     UDP/TCP/IPv4/IPv6 Winsock2 (including WSASendTo/WSARecvFrom/select/WSAIoctl/getaddrinfo/
//     gethostbyname), real WinHTTP client (delegating HTTPS/HTTP through an optional platform
//     transport callback such as Android HttpURLConnection, with a built-in POSIX HTTP/1.1 TCP
//     client for plain HTTP), and real `URLDownloadToFileA` for FastDL maps/modules.
//
// Header-only; compiles standalone under `-std=c++20 -O2 -Wall -Wextra -Werror`.

#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cctype>
#include <cerrno>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <functional>
#include <initializer_list>
#include <limits>
#include <memory>
#include <mutex>
#include <span>
#include <string>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

#if !defined(_WIN32)
#include <arpa/inet.h>
#include <fcntl.h>
#include <netdb.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <unistd.h>
#endif

#include "wse/recomp/cpu_state.h"
#include "wse/recomp/runtime.h"
#include "wse/recomp/shim_crt.h"
#include "wse/recomp/teb.h"

namespace wse::recomp::shim {

inline constexpr std::uint32_t kWsaeFault = 10014, kWsaeInval = 10022, kWsaeWouldBlock = 10035,
                               kWsaeInProgress = 10036, kWsaeAlready = 10037, kWsaeNotSock = 10038,
                               kWsaeMsgSize = 10040, kWsaeNoProtoOpt = 10042, kWsaeOpNotSupp = 10045,
                               kWsaeAfNoSupport = 10047,
                               kWsaeAddrInUse = 10048, kWsaeAddrNotAvail = 10049, kWsaeNetDown = 10050,
                               kWsaeNetUnreach = 10051, kWsaeConnAborted = 10053, kWsaeConnReset = 10054,
                               kWsaeNoBufs = 10055, kWsaeIsConn = 10056, kWsaeNotConn = 10057,
                               kWsaeTimedOut = 10060, kWsaeConnRefused = 10061, kWsaeHostUnreach = 10065,
                               kWsaNotInitialised = 10093, kWsaHostNotFound = 11001;
inline constexpr std::uint64_t kInvalidSocket = ~std::uint64_t{0};
inline constexpr std::uint32_t kSocketError = 0xFFFFFFFFU;
inline constexpr std::uint32_t kErrorWinhttpTimeout = 12002, kErrorWinhttpInvalidUrl = 12005,
                               kErrorWinhttpNameNotResolved = 12007, kErrorWinhttpIncorrectHandleType = 12018,
                               kErrorWinhttpIncorrectHandleState = 12019, kErrorWinhttpCannotConnect = 12029,
                               kErrorWinhttpConnectionError = 12030;
inline constexpr std::uint32_t kInetEResourceNotFound = 0x800C0005U;
inline constexpr std::uint32_t kWinhttpFlagSecure = 0x00800000U;

struct NetHttpResponse {
    int status = 0;
    std::vector<std::uint8_t> body;
    std::string raw_headers;
    std::string error;
};

struct NetConfig {
    using HttpTransportFn = std::function<bool(const std::string& method,
                                               const std::string& url,
                                               const std::string& extra_headers,
                                               std::span<const std::uint8_t> body,
                                               int connect_timeout_ms,
                                               int read_timeout_ms,
                                               NetHttpResponse& out)>;
    using WriteFileFn = std::function<bool(const std::string& guest_path, std::span<const std::uint8_t> data)>;

    bool online = false;
    HttpTransportFn http_transport{};
    WriteFileFn write_file{};
    std::function<void(const std::string&)> on_log{};
};

class Net {
public:
    NetConfig config{};

    // Hook set by the Android runner (`r4_jni.cpp`) to enable online multiplayer, HTTPS transport,
    // and writable FastDL without touching `r4_startup.cpp` (preserving `translator_fingerprint`).
    static std::function<void(Net&)>& created_hook() {
        static std::function<void(Net&)> hook;
        return hook;
    }

    explicit Net(Runtime& rt) : rt_(rt) {
        if (auto& h = created_hook()) h(*this);
    }
    ~Net() { cleanup_all(); }
    Net(const Net&) = delete;
    Net& operator=(const Net&) = delete;

    std::size_t install() {
        std::size_t n = 0;
        auto ws = [&](const char* name, int ordinal, Runtime::ImportShim shim) {
            n += rt_.set_import("WS2_32.dll", name, shim);
            if (ordinal != 0) n += rt_.set_import("WS2_32.dll", "#" + std::to_string(ordinal), shim);
        };
        using crt_detail::get;
        using crt_detail::put;

        // WSAStartup(wVersionRequested, LPWSADATA)
        ws("WSAStartup", 115, [this](CpuState& s) {
            const std::uint64_t d = win64_arg(s, 1);
            if (d == 0) return win64_return(s, kWsaeFault);
            std::memset(reinterpret_cast<void*>(static_cast<std::uintptr_t>(d)), 0, 408);
            put<std::uint16_t>(d, 0x0202);
            put<std::uint16_t>(d + 2, 0x0202);
            std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(d + 16)), "WinSock 2.0", 12);
            const char* status = config.online ? "Running" : "Offline";
            std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(d + 16 + 257)),
                        status, std::strlen(status) + 1);
            ++started_;
            win64_return(s, 0);
        });
        ws("WSACleanup", 116, [this](CpuState& s) {
            if (started_.load() == 0) {
                teb::set_error(s, kWsaNotInitialised);
                return win64_return(s, kSocketError);
            }
            --started_;
            win64_return(s, 0);
        });
        ws("WSAGetLastError", 111, [](CpuState& s) {
            win64_return(s, s.teb != 0 ? crt_detail::get<std::uint32_t>(s.teb + 0x68) : 0);
        });
        ws("WSASetLastError", 112, [](CpuState& s) {
            teb::set_error(s, static_cast<std::uint32_t>(win64_arg(s, 0)));
            win64_return(s, 0);
        });

        // socket(af, type, protocol)
        ws("socket", 23, [this](CpuState& s) {
            win64_return(s, create_socket(s, static_cast<int>(win64_arg(s, 0)),
                                          static_cast<int>(win64_arg(s, 1)),
                                          static_cast<int>(win64_arg(s, 2))));
        });
        // WSASocketW(af, type, protocol, lpProtocolInfo, g, dwFlags)
        ws("WSASocketW", 0, [this](CpuState& s) {
            win64_return(s, create_socket(s, static_cast<int>(win64_arg(s, 0)),
                                          static_cast<int>(win64_arg(s, 1)),
                                          static_cast<int>(win64_arg(s, 2))));
        });
        ws("closesocket", 3, [this](CpuState& s) {
            if (!config.online) {
                teb::set_error(s, kWsaeNotSock);
                return win64_return(s, kSocketError);
            }
            int fd = -1;
            {
                const std::lock_guard<std::mutex> lock(sock_m_);
                const auto it = sockets_.find(win64_arg(s, 0));
                if (it == sockets_.end()) {
                    teb::set_error(s, kWsaeNotSock);
                    return win64_return(s, kSocketError);
                }
                fd = it->second.fd;
                sockets_.erase(it);
            }
#if !defined(_WIN32)
            if (fd >= 0 && ::close(fd) != 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
#else
            (void)fd;
#endif
            win64_return(s, 0);
        });
        ws("shutdown", 22, [this](CpuState& s) {
            int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const int how = static_cast<int>(win64_arg(s, 1));
            const int phow = (how == 0) ? SHUT_RD : (how == 1) ? SHUT_WR : SHUT_RDWR;
            if (::shutdown(fd, phow) != 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            win64_return(s, 0);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });
        ws("bind", 2, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            sockaddr_storage ss{};
            socklen_t slen = 0;
            if (!win_to_posix_sockaddr(win64_arg(s, 1), static_cast<int>(win64_arg(s, 2)), ss, slen)) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            if (::bind(fd, reinterpret_cast<const sockaddr*>(&ss), slen) != 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            win64_return(s, 0);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });
        ws("connect", 4, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            sockaddr_storage ss{};
            socklen_t slen = 0;
            if (!win_to_posix_sockaddr(win64_arg(s, 1), static_cast<int>(win64_arg(s, 2)), ss, slen)) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            if (::connect(fd, reinterpret_cast<const sockaddr*>(&ss), slen) != 0) {
                int err = errno;
                // Windows non-blocking connect returns WSAEWOULDBLOCK (not WSAEINPROGRESS).
                if (err == EINPROGRESS) {
                    teb::set_error(s, kWsaeWouldBlock);
                } else {
                    teb::set_error(s, errno_to_wsa(err));
                }
                return win64_return(s, kSocketError);
            }
            win64_return(s, 0);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });
        ws("listen", 13, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const int backlog = std::clamp<int>(static_cast<int>(win64_arg(s, 1)), 1, 128);
            if (::listen(fd, backlog) != 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            win64_return(s, 0);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });
        ws("accept", 1, [this](CpuState& s) {
            const std::uint64_t lhandle = win64_arg(s, 0);
            const int fd = lookup_fd(s, lhandle);
            if (fd < 0) return win64_return(s, kInvalidSocket);
#if !defined(_WIN32)
            bool listen_nb = false;
            {
                const std::lock_guard<std::mutex> lock(sock_m_);
                if (const auto it = sockets_.find(lhandle); it != sockets_.end()) {
                    listen_nb = it->second.nonblocking;
                }
            }
            sockaddr_storage ss{};
            socklen_t slen = sizeof(ss);
            const int cfd = ::accept(fd, reinterpret_cast<sockaddr*>(&ss), &slen);
            if (cfd < 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kInvalidSocket);
            }
            (void)::fcntl(cfd, F_SETFD, FD_CLOEXEC);
            if (listen_nb) {
                const int fl = ::fcntl(cfd, F_GETFL, 0);
                if (fl >= 0) (void)::fcntl(cfd, F_SETFL, fl | O_NONBLOCK);
            }
            const std::uint64_t addr_ptr = win64_arg(s, 1);
            const std::uint64_t len_ptr = win64_arg(s, 2);
            if (addr_ptr != 0U && len_ptr != 0U) {
                posix_to_win_sockaddr(ss, slen, addr_ptr, len_ptr);
            }
            const std::uint64_t h = register_fd(cfd, ss.ss_family, SOCK_STREAM, IPPROTO_TCP, listen_nb);
            win64_return(s, h);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kInvalidSocket);
#endif
        });
        ws("send", 19, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const std::uint64_t buf = win64_arg(s, 1);
            const int len = static_cast<int>(win64_arg(s, 2));
            const int flags = map_msg_flags(static_cast<int>(win64_arg(s, 3))) | kMsgNoSignal;
            if ((buf == 0U && len > 0) || len < 0) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            const ssize_t r = ::send(fd, reinterpret_cast<const void*>(static_cast<std::uintptr_t>(buf)),
                                     static_cast<std::size_t>(len), flags);
            if (r < 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            win64_return(s, static_cast<std::uint64_t>(r));
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });
        ws("recv", 16, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const std::uint64_t buf = win64_arg(s, 1);
            const int len = static_cast<int>(win64_arg(s, 2));
            const int flags = map_msg_flags(static_cast<int>(win64_arg(s, 3)));
            if ((buf == 0U && len > 0) || len < 0) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            const ssize_t r = ::recv(fd, reinterpret_cast<void*>(static_cast<std::uintptr_t>(buf)),
                                     static_cast<std::size_t>(len), flags);
            if (r < 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            win64_return(s, static_cast<std::uint64_t>(r));
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });
        ws("sendto", 20, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const std::uint64_t buf = win64_arg(s, 1);
            const int len = static_cast<int>(win64_arg(s, 2));
            const int flags = map_msg_flags(static_cast<int>(win64_arg(s, 3))) | kMsgNoSignal;
            const std::uint64_t to_ptr = win64_arg(s, 4);
            const int to_len = static_cast<int>(win64_arg(s, 5));
            if ((buf == 0U && len > 0) || len < 0) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            ssize_t r = -1;
            if (to_ptr != 0U && to_len > 0) {
                sockaddr_storage ss{};
                socklen_t slen = 0;
                if (!win_to_posix_sockaddr(to_ptr, to_len, ss, slen)) {
                    teb::set_error(s, kWsaeFault);
                    return win64_return(s, kSocketError);
                }
                r = ::sendto(fd, reinterpret_cast<const void*>(static_cast<std::uintptr_t>(buf)),
                             static_cast<std::size_t>(len), flags,
                             reinterpret_cast<const sockaddr*>(&ss), slen);
            } else {
                r = ::send(fd, reinterpret_cast<const void*>(static_cast<std::uintptr_t>(buf)),
                           static_cast<std::size_t>(len), flags);
            }
            if (r < 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            win64_return(s, static_cast<std::uint64_t>(r));
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });
        ws("recvfrom", 17, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const std::uint64_t buf = win64_arg(s, 1);
            const int len = static_cast<int>(win64_arg(s, 2));
            const int flags = map_msg_flags(static_cast<int>(win64_arg(s, 3)));
            const std::uint64_t from_ptr = win64_arg(s, 4);
            const std::uint64_t fromlen_ptr = win64_arg(s, 5);
            if ((buf == 0U && len > 0) || len < 0) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            sockaddr_storage ss{};
            socklen_t slen = sizeof(ss);
            const ssize_t r = ::recvfrom(fd, reinterpret_cast<void*>(static_cast<std::uintptr_t>(buf)),
                                         static_cast<std::size_t>(len), flags,
                                         from_ptr != 0U ? reinterpret_cast<sockaddr*>(&ss) : nullptr,
                                         from_ptr != 0U ? &slen : nullptr);
            if (r < 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            if (from_ptr != 0U && fromlen_ptr != 0U) {
                posix_to_win_sockaddr(ss, slen, from_ptr, fromlen_ptr);
            }
            win64_return(s, static_cast<std::uint64_t>(r));
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });
        // WSASendTo(s, lpBuffers, dwBufferCount, lpNumberOfBytesSent, dwFlags, lpTo, iTolen, lpOverlapped, lpCompletion)
        ws("WSASendTo", 0, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const std::uint64_t bufs_ptr = win64_arg(s, 1);
            const std::uint32_t buf_cnt = static_cast<std::uint32_t>(win64_arg(s, 2));
            const std::uint64_t sent_ptr = win64_arg(s, 3);
            const int flags = map_msg_flags(static_cast<int>(win64_arg(s, 4))) | kMsgNoSignal;
            const std::uint64_t to_ptr = win64_arg(s, 5);
            const int to_len = static_cast<int>(win64_arg(s, 6));
            if (bufs_ptr == 0U && buf_cnt > 0U) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            const std::uint32_t count = std::min<std::uint32_t>(buf_cnt, 64U);
            std::vector<iovec> iovs(count);
            for (std::uint32_t i = 0; i < count; ++i) {
                // Win64 WSABUF: u32 len (4), pad (4), char* buf (8).
                const std::uint64_t entry = bufs_ptr + static_cast<std::uint64_t>(i) * 16U;
                const std::uint32_t blen = get<std::uint32_t>(entry);
                const std::uint64_t bptr = get<std::uint64_t>(entry + 8U);
                iovs[i].iov_base = reinterpret_cast<void*>(static_cast<std::uintptr_t>(bptr));
                iovs[i].iov_len = blen;
            }
            msghdr mh{};
            sockaddr_storage ss{};
            socklen_t slen = 0;
            if (to_ptr != 0U && to_len > 0) {
                if (!win_to_posix_sockaddr(to_ptr, to_len, ss, slen)) {
                    teb::set_error(s, kWsaeFault);
                    return win64_return(s, kSocketError);
                }
                mh.msg_name = &ss;
                mh.msg_namelen = slen;
            }
            mh.msg_iov = iovs.empty() ? nullptr : iovs.data();
            mh.msg_iovlen = iovs.size();
            const ssize_t r = ::sendmsg(fd, &mh, flags);
            if (r < 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            if (sent_ptr != 0U) put<std::uint32_t>(sent_ptr, static_cast<std::uint32_t>(r));
            win64_return(s, 0);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });
        // WSARecvFrom(s, lpBuffers, dwBufferCount, lpNumberOfBytesRecvd, lpFlags, lpFrom, lpFromlen, lpOverlapped, lpCompletion)
        ws("WSARecvFrom", 0, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const std::uint64_t bufs_ptr = win64_arg(s, 1);
            const std::uint32_t buf_cnt = static_cast<std::uint32_t>(win64_arg(s, 2));
            const std::uint64_t recvd_ptr = win64_arg(s, 3);
            const std::uint64_t flags_ptr = win64_arg(s, 4);
            const std::uint64_t from_ptr = win64_arg(s, 5);
            const std::uint64_t fromlen_ptr = win64_arg(s, 6);
            if (bufs_ptr == 0U && buf_cnt > 0U) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            const int flags = flags_ptr != 0U ? map_msg_flags(static_cast<int>(get<std::uint32_t>(flags_ptr))) : 0;
            const std::uint32_t count = std::min<std::uint32_t>(buf_cnt, 64U);
            std::vector<iovec> iovs(count);
            for (std::uint32_t i = 0; i < count; ++i) {
                const std::uint64_t entry = bufs_ptr + static_cast<std::uint64_t>(i) * 16U;
                const std::uint32_t blen = get<std::uint32_t>(entry);
                const std::uint64_t bptr = get<std::uint64_t>(entry + 8U);
                iovs[i].iov_base = reinterpret_cast<void*>(static_cast<std::uintptr_t>(bptr));
                iovs[i].iov_len = blen;
            }
            msghdr mh{};
            sockaddr_storage ss{};
            if (from_ptr != 0U) {
                mh.msg_name = &ss;
                mh.msg_namelen = sizeof(ss);
            }
            mh.msg_iov = iovs.empty() ? nullptr : iovs.data();
            mh.msg_iovlen = iovs.size();
            const ssize_t r = ::recvmsg(fd, &mh, flags);
            if (r < 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            if (recvd_ptr != 0U) put<std::uint32_t>(recvd_ptr, static_cast<std::uint32_t>(r));
            if (flags_ptr != 0U) put<std::uint32_t>(flags_ptr, 0U);
            if (from_ptr != 0U && fromlen_ptr != 0U) {
                posix_to_win_sockaddr(ss, mh.msg_namelen, from_ptr, fromlen_ptr);
            }
            win64_return(s, 0);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });

        // select(nfds, readfds, writefds, exceptfds, timeout)
        ws("select", 18, [this](CpuState& s) {
            if (!config.online) {
                teb::set_error(s, kWsaeInval);
                return win64_return(s, kSocketError);
            }
#if !defined(_WIN32)
            const std::uint64_t r_ptr = win64_arg(s, 1);
            const std::uint64_t w_ptr = win64_arg(s, 2);
            const std::uint64_t e_ptr = win64_arg(s, 3);
            const std::uint64_t tv_ptr = win64_arg(s, 4);

            struct Watch {
                std::uint64_t handle = 0;
                int fd = -1;
                bool want_r = false, want_w = false, want_e = false;
            };
            std::vector<Watch> watches;
            auto add_set = [&](std::uint64_t set_ptr, int kind) -> bool {
                if (set_ptr == 0U) return true;
                const std::uint32_t cnt = std::min<std::uint32_t>(get<std::uint32_t>(set_ptr), 64U);
                for (std::uint32_t i = 0; i < cnt; ++i) {
                    const std::uint64_t h = get<std::uint64_t>(set_ptr + 8U + 8U * std::uint64_t{i});
                    const int fd = lookup_fd_silent(h);
                    if (fd < 0) return false;
                    Watch* found = nullptr;
                    for (Watch& wt : watches) {
                        if (wt.handle == h) {
                            found = &wt;
                            break;
                        }
                    }
                    if (found == nullptr) {
                        watches.push_back(Watch{h, fd, false, false, false});
                        found = &watches.back();
                    }
                    if (kind == 0) found->want_r = true;
                    else if (kind == 1) found->want_w = true;
                    else found->want_e = true;
                }
                return true;
            };
            if (!add_set(r_ptr, 0) || !add_set(w_ptr, 1) || !add_set(e_ptr, 2)) {
                teb::set_error(s, kWsaeNotSock);
                return win64_return(s, kSocketError);
            }
            if (watches.empty()) {
                teb::set_error(s, kWsaeInval);
                return win64_return(s, kSocketError);
            }

            int timeout_ms = -1;
            if (tv_ptr != 0U) {
                // Win64 timeval uses 32-bit `long` fields: { int32 tv_sec, int32 tv_usec }.
                const std::int32_t sec = get<std::int32_t>(tv_ptr);
                const std::int32_t usec = get<std::int32_t>(tv_ptr + 4U);
                if (sec < 0 || usec < 0) {
                    teb::set_error(s, kWsaeInval);
                    return win64_return(s, kSocketError);
                }
                const std::int64_t total = static_cast<std::int64_t>(sec) * 1000LL + (usec + 999) / 1000;
                timeout_ms = static_cast<int>(std::min<std::int64_t>(total, INT32_MAX));
            }

            std::vector<pollfd> pfds(watches.size());
            for (std::size_t i = 0; i < watches.size(); ++i) {
                pfds[i].fd = watches[i].fd;
                short ev = 0;
                if (watches[i].want_r) ev |= POLLIN;
                if (watches[i].want_w) ev |= POLLOUT;
                if (watches[i].want_e) ev |= POLLPRI;
                pfds[i].events = ev;
                pfds[i].revents = 0;
            }
            int pr = 0;
            do {
                pr = ::poll(pfds.data(), static_cast<nfds_t>(pfds.size()), timeout_ms);
            } while (pr < 0 && errno == EINTR);
            if (pr < 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }

            std::vector<std::uint64_t> out_r, out_w, out_e;
            for (std::size_t i = 0; i < watches.size(); ++i) {
                const short rev = pfds[i].revents;
                const bool err_to_e = watches[i].want_e && (rev & POLLERR) != 0;
                if (watches[i].want_r && (rev & (POLLIN | POLLHUP | POLLERR)) != 0) out_r.push_back(watches[i].handle);
                if (watches[i].want_w && !err_to_e && (rev & (POLLOUT | POLLERR)) != 0) out_w.push_back(watches[i].handle);
                if (watches[i].want_e && (rev & (POLLPRI | POLLERR | POLLNVAL)) != 0) out_e.push_back(watches[i].handle);
            }
            auto write_set = [&](std::uint64_t set_ptr, const std::vector<std::uint64_t>& handles) {
                if (set_ptr == 0U) return;
                const std::uint32_t cnt = static_cast<std::uint32_t>(std::min<std::size_t>(handles.size(), 64U));
                put<std::uint32_t>(set_ptr, cnt);
                for (std::uint32_t i = 0; i < cnt; ++i) {
                    put<std::uint64_t>(set_ptr + 8U + 8U * std::uint64_t{i}, handles[i]);
                }
            };
            write_set(r_ptr, out_r);
            write_set(w_ptr, out_w);
            write_set(e_ptr, out_e);
            win64_return(s, static_cast<std::uint64_t>(out_r.size() + out_w.size() + out_e.size()));
#else
            teb::set_error(s, kWsaeInval);
            win64_return(s, kSocketError);
#endif
        });

        // __WSAFDIsSet(SOCKET, fd_set*): fd_set is u32 count (padded to 8) then SOCKET[64].
        ws("__WSAFDIsSet", 151, [](CpuState& s) {
            const std::uint64_t set = win64_arg(s, 1);
            const std::uint32_t count = set != 0 ? get<std::uint32_t>(set) : 0;
            for (std::uint32_t i = 0; i < count && i < 64; ++i) {
                if (get<std::uint64_t>(set + 8 + 8 * std::uint64_t{i}) == win64_arg(s, 0)) return win64_return(s, 1);
            }
            win64_return(s, 0);
        });

        // setsockopt(s, level, optname, optval, optlen)
        ws("setsockopt", 21, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const int win_lvl = static_cast<int>(win64_arg(s, 1));
            const int win_opt = static_cast<int>(win64_arg(s, 2));
            const std::uint64_t val_ptr = win64_arg(s, 3);
            const int optlen = static_cast<int>(win64_arg(s, 4));
            if (val_ptr == 0U || optlen <= 0) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            // Handle SO_SNDTIMEO / SO_RCVTIMEO: Windows uses DWORD milliseconds; POSIX uses timeval.
            if (win_lvl == 0xFFFF && (win_opt == 0x1005 || win_opt == 0x1006) && optlen >= 4) {
                const std::uint32_t ms = get<std::uint32_t>(val_ptr);
                timeval tv{};
                tv.tv_sec = static_cast<decltype(tv.tv_sec)>(ms / 1000U);
                tv.tv_usec = static_cast<decltype(tv.tv_usec)>((ms % 1000U) * 1000U);
                const int popt = (win_opt == 0x1005) ? SO_SNDTIMEO : SO_RCVTIMEO;
                if (::setsockopt(fd, SOL_SOCKET, popt, &tv, sizeof(tv)) != 0) {
                    teb::set_error(s, errno_to_wsa(errno));
                    return win64_return(s, kSocketError);
                }
                return win64_return(s, 0);
            }
            // Handle SO_LINGER: Windows uses {u_short l_onoff, u_short l_linger} (4 B); POSIX uses {int, int} (8 B).
            if (win_lvl == 0xFFFF && win_opt == 0x0080) {
                if (optlen < 4) {
                    teb::set_error(s, kWsaeFault);
                    return win64_return(s, kSocketError);
                }
                linger lg{};
                lg.l_onoff = static_cast<int>(get<std::uint16_t>(val_ptr));
                lg.l_linger = static_cast<int>(get<std::uint16_t>(val_ptr + 2U));
                if (::setsockopt(fd, SOL_SOCKET, SO_LINGER, &lg, sizeof(lg)) != 0) {
                    teb::set_error(s, errno_to_wsa(errno));
                    return win64_return(s, kSocketError);
                }
                return win64_return(s, 0);
            }
            int plvl = 0, popt = 0;
            if (!map_sockopt(win_lvl, win_opt, plvl, popt)) {
                // Unknown Windows-specific socket option (e.g. SO_EXCLUSIVEADDRUSE): succeed gracefully.
                return win64_return(s, 0);
            }
            if (::setsockopt(fd, plvl, popt,
                             reinterpret_cast<const void*>(static_cast<std::uintptr_t>(val_ptr)),
                             static_cast<socklen_t>(optlen)) != 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            win64_return(s, 0);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });

        // getsockopt(s, level, optname, optval, optlen*)
        ws("getsockopt", 7, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const int win_lvl = static_cast<int>(win64_arg(s, 1));
            const int win_opt = static_cast<int>(win64_arg(s, 2));
            const std::uint64_t val_ptr = win64_arg(s, 3);
            const std::uint64_t len_ptr = win64_arg(s, 4);
            if (val_ptr == 0U || len_ptr == 0U) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            const int guest_len = get<std::int32_t>(len_ptr);
            if (guest_len <= 0) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            if (win_lvl == 0xFFFF && win_opt == 0x1007 && guest_len >= 4) {  // SO_ERROR
                int perr = 0;
                socklen_t plen = sizeof(perr);
                if (::getsockopt(fd, SOL_SOCKET, SO_ERROR, &perr, &plen) != 0) {
                    teb::set_error(s, errno_to_wsa(errno));
                    return win64_return(s, kSocketError);
                }
                const std::uint32_t werr = (perr == 0) ? 0U : errno_to_wsa(perr);
                put<std::uint32_t>(val_ptr, werr);
                put<std::int32_t>(len_ptr, 4);
                return win64_return(s, 0);
            }
            if (win_lvl == 0xFFFF && (win_opt == 0x1005 || win_opt == 0x1006) && guest_len >= 4) {
                timeval tv{};
                socklen_t tvlen = sizeof(tv);
                const int popt = (win_opt == 0x1005) ? SO_SNDTIMEO : SO_RCVTIMEO;
                if (::getsockopt(fd, SOL_SOCKET, popt, &tv, &tvlen) != 0) {
                    teb::set_error(s, errno_to_wsa(errno));
                    return win64_return(s, kSocketError);
                }
                const std::uint32_t ms = static_cast<std::uint32_t>(tv.tv_sec * 1000LL + tv.tv_usec / 1000LL);
                put<std::uint32_t>(val_ptr, ms);
                put<std::int32_t>(len_ptr, 4);
                return win64_return(s, 0);
            }
            if (win_lvl == 0xFFFF && win_opt == 0x0080) {  // SO_LINGER
                if (guest_len < 4) {
                    teb::set_error(s, kWsaeFault);
                    return win64_return(s, kSocketError);
                }
                linger lg{};
                socklen_t lglen = sizeof(lg);
                if (::getsockopt(fd, SOL_SOCKET, SO_LINGER, &lg, &lglen) != 0) {
                    teb::set_error(s, errno_to_wsa(errno));
                    return win64_return(s, kSocketError);
                }
                put<std::uint16_t>(val_ptr, static_cast<std::uint16_t>(lg.l_onoff != 0 ? 1U : 0U));
                put<std::uint16_t>(val_ptr + 2U, static_cast<std::uint16_t>(std::clamp(lg.l_linger, 0, 0xFFFF)));
                put<std::int32_t>(len_ptr, 4);
                return win64_return(s, 0);
            }
            int plvl = 0, popt = 0;
            if (!map_sockopt(win_lvl, win_opt, plvl, popt)) {
                teb::set_error(s, kWsaeNoProtoOpt);
                return win64_return(s, kSocketError);
            }
            socklen_t plen = static_cast<socklen_t>(guest_len);
            if (::getsockopt(fd, plvl, popt,
                             reinterpret_cast<void*>(static_cast<std::uintptr_t>(val_ptr)), &plen) != 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            put<std::int32_t>(len_ptr, static_cast<std::int32_t>(plen));
            win64_return(s, 0);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });

        // ioctlsocket(s, cmd, argp)
        ws("ioctlsocket", 10, [this](CpuState& s) {
            const std::uint64_t handle = win64_arg(s, 0);
            const int fd = lookup_fd(s, handle);
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const std::uint32_t cmd = static_cast<std::uint32_t>(win64_arg(s, 1));
            const std::uint64_t argp = win64_arg(s, 2);
            if (argp == 0U) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            if (cmd == 0x8004667EU) {  // FIONBIO
                const bool nb = (get<std::uint32_t>(argp) != 0U);
                const int fl = ::fcntl(fd, F_GETFL, 0);
                if (fl < 0 || ::fcntl(fd, F_SETFL, nb ? (fl | O_NONBLOCK) : (fl & ~O_NONBLOCK)) != 0) {
                    teb::set_error(s, errno_to_wsa(errno));
                    return win64_return(s, kSocketError);
                }
                const std::lock_guard<std::mutex> lock(sock_m_);
                if (auto it = sockets_.find(handle); it != sockets_.end()) it->second.nonblocking = nb;
                return win64_return(s, 0);
            }
            if (cmd == 0x4004667FU) {  // FIONREAD
                int avail = 0;
                if (::ioctl(fd, FIONREAD, &avail) != 0) {
                    teb::set_error(s, errno_to_wsa(errno));
                    return win64_return(s, kSocketError);
                }
                put<std::uint32_t>(argp, static_cast<std::uint32_t>(std::max(0, avail)));
                return win64_return(s, 0);
            }
            win64_return(s, 0);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });

        // WSAIoctl(s, dwIoControlCode, lpvInBuffer, cbInBuffer, lpvOutBuffer, cbOutBuffer, lpcbBytesReturned, ...)
        ws("WSAIoctl", 0, [this](CpuState& s) {
            const std::uint64_t handle = win64_arg(s, 0);
            const int fd = lookup_fd(s, handle);
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            const std::uint32_t code = static_cast<std::uint32_t>(win64_arg(s, 1));
            const std::uint64_t in_buf = win64_arg(s, 2);
            const std::uint32_t in_len = static_cast<std::uint32_t>(win64_arg(s, 3));
            const std::uint64_t out_buf = win64_arg(s, 4);
            const std::uint32_t out_len = static_cast<std::uint32_t>(win64_arg(s, 5));
            const std::uint64_t ret_ptr = win64_arg(s, 6);
            if (ret_ptr != 0U) put<std::uint32_t>(ret_ptr, 0U);
            if (code == 0x9800000CU) {
                // SIO_UDP_CONNRESET: Windows UDP ICMP port-unreachable suppression; POSIX doesn't need it.
                return win64_return(s, 0);
            }
            if (code == 0x8004667EU) {  // FIONBIO
                if (in_buf == 0U || in_len < 4U) {
                    teb::set_error(s, kWsaeFault);
                    return win64_return(s, kSocketError);
                }
                const bool nb = (get<std::uint32_t>(in_buf) != 0U);
                const int fl = ::fcntl(fd, F_GETFL, 0);
                if (fl < 0 || ::fcntl(fd, F_SETFL, nb ? (fl | O_NONBLOCK) : (fl & ~O_NONBLOCK)) != 0) {
                    teb::set_error(s, errno_to_wsa(errno));
                    return win64_return(s, kSocketError);
                }
                {
                    const std::lock_guard<std::mutex> lock(sock_m_);
                    if (auto it = sockets_.find(handle); it != sockets_.end()) it->second.nonblocking = nb;
                }
                return win64_return(s, 0);
            }
            if (code == 0x4004667FU) {  // FIONREAD
                if (out_buf == 0U || out_len < 4U) {
                    teb::set_error(s, kWsaeFault);
                    return win64_return(s, kSocketError);
                }
                int avail = 0;
                if (::ioctl(fd, FIONREAD, &avail) != 0) {
                    teb::set_error(s, errno_to_wsa(errno));
                    return win64_return(s, kSocketError);
                }
                put<std::uint32_t>(out_buf, static_cast<std::uint32_t>(std::max(0, avail)));
                if (ret_ptr != 0U) put<std::uint32_t>(ret_ptr, 4U);
                return win64_return(s, 0);
            }
            teb::set_error(s, kWsaeOpNotSupp);
            win64_return(s, kSocketError);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });

        ws("getpeername", 5, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            sockaddr_storage ss{};
            socklen_t slen = sizeof(ss);
            if (::getpeername(fd, reinterpret_cast<sockaddr*>(&ss), &slen) != 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            if (!posix_to_win_sockaddr(ss, slen, win64_arg(s, 1), win64_arg(s, 2))) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            win64_return(s, 0);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });
        ws("getsockname", 6, [this](CpuState& s) {
            const int fd = lookup_fd(s, win64_arg(s, 0));
            if (fd < 0) return win64_return(s, kSocketError);
#if !defined(_WIN32)
            sockaddr_storage ss{};
            socklen_t slen = sizeof(ss);
            if (::getsockname(fd, reinterpret_cast<sockaddr*>(&ss), &slen) != 0) {
                teb::set_error(s, errno_to_wsa(errno));
                return win64_return(s, kSocketError);
            }
            if (!posix_to_win_sockaddr(ss, slen, win64_arg(s, 1), win64_arg(s, 2))) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            win64_return(s, 0);
#else
            (void)fd;
            teb::set_error(s, kWsaeNetDown);
            win64_return(s, kSocketError);
#endif
        });

        // gethostname(name, namelen)
        ws("gethostname", 57, [](CpuState& s) {
            static constexpr char kName[] = "wse2-android";
            const std::uint64_t buf = win64_arg(s, 0);
            if (buf == 0 || static_cast<std::int32_t>(win64_arg(s, 1)) < static_cast<std::int32_t>(sizeof(kName))) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kSocketError);
            }
            std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(buf)), kName, sizeof(kName));
            win64_return(s, 0);
        });

        // gethostbyname(name) -> thread-local Win64 hostent*
        ws("gethostbyname", 52, [this](CpuState& s) {
            if (!config.online) {
                teb::set_error(s, kWsaHostNotFound);
                return win64_return(s, 0);
            }
#if !defined(_WIN32)
            const std::string host = crt_detail::guest_string(win64_arg(s, 0));
            const std::string query = host.empty() ? std::string("localhost") : host;
            addrinfo hints{};
            hints.ai_family = AF_INET;
            hints.ai_socktype = SOCK_STREAM;
            addrinfo* res = nullptr;
            if (::getaddrinfo(query.c_str(), nullptr, &hints, &res) != 0 || res == nullptr) {
                teb::set_error(s, kWsaHostNotFound);
                return win64_return(s, 0);
            }
            struct alignas(8) WinHostent {
                std::uint64_t h_name;
                std::uint64_t h_aliases;
                std::int16_t h_addrtype;
                std::int16_t h_length;
                std::uint32_t pad;
                std::uint64_t h_addr_list;
            };
            thread_local WinHostent he{};
            thread_local char name_buf[256]{};
            thread_local std::uint32_t addrs[16]{};
            thread_local std::uint64_t addr_ptrs[17]{};
            thread_local std::uint64_t aliases[1]{0U};

            std::size_t cnt = 0;
            for (addrinfo* p = res; p != nullptr && cnt < 16U; p = p->ai_next) {
                if (p->ai_family == AF_INET && p->ai_addr != nullptr) {
                    const auto* sin = reinterpret_cast<const sockaddr_in*>(p->ai_addr);
                    std::uint32_t ip = sin->sin_addr.s_addr;
                    bool dup = false;
                    for (std::size_t k = 0; k < cnt; ++k) {
                        if (addrs[k] == ip) { dup = true; break; }
                    }
                    if (!dup) {
                        addrs[cnt] = ip;
                        addr_ptrs[cnt] = static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(&addrs[cnt]));
                        ++cnt;
                    }
                }
            }
            ::freeaddrinfo(res);
            if (cnt == 0U) {
                teb::set_error(s, kWsaHostNotFound);
                return win64_return(s, 0);
            }
            addr_ptrs[cnt] = 0U;
            std::snprintf(name_buf, sizeof(name_buf), "%s", query.c_str());
            he.h_name = static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(name_buf));
            he.h_aliases = static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(aliases));
            he.h_addrtype = 2;  // AF_INET
            he.h_length = 4;
            he.pad = 0U;
            he.h_addr_list = static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(addr_ptrs));
            win64_return(s, static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(&he)));
#else
            teb::set_error(s, kWsaHostNotFound);
            win64_return(s, 0);
#endif
        });

        ws("gethostbyaddr", 51, [this](CpuState& s) {
            if (!config.online) {
                teb::set_error(s, kWsaHostNotFound);
                return win64_return(s, 0);
            }
#if !defined(_WIN32)
            const std::uint64_t addr_ptr = win64_arg(s, 0);
            const int len = static_cast<int>(win64_arg(s, 1));
            const int type = static_cast<int>(win64_arg(s, 2));
            if (addr_ptr == 0U || type != 2 || len != 4) {
                teb::set_error(s, kWsaHostNotFound);
                return win64_return(s, 0);
            }
            sockaddr_in sin{};
            sin.sin_family = AF_INET;
            std::memcpy(&sin.sin_addr.s_addr, reinterpret_cast<const void*>(static_cast<std::uintptr_t>(addr_ptr)), 4);
            struct alignas(8) WinHostent {
                std::uint64_t h_name;
                std::uint64_t h_aliases;
                std::int16_t h_addrtype;
                std::int16_t h_length;
                std::uint32_t pad;
                std::uint64_t h_addr_list;
            };
            thread_local WinHostent he{};
            thread_local char host_buf[256]{};
            thread_local std::uint32_t addr_val = 0U;
            thread_local std::uint64_t addr_ptrs[2]{};
            thread_local std::uint64_t aliases[1]{0U};
            if (::getnameinfo(reinterpret_cast<const sockaddr*>(&sin), sizeof(sin),
                              host_buf, sizeof(host_buf), nullptr, 0, 0) != 0) {
                format_ipv4(sin.sin_addr.s_addr, host_buf);
            }
            addr_val = sin.sin_addr.s_addr;
            addr_ptrs[0] = static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(&addr_val));
            addr_ptrs[1] = 0U;
            he.h_name = static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(host_buf));
            he.h_aliases = static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(aliases));
            he.h_addrtype = 2;
            he.h_length = 4;
            he.pad = 0U;
            he.h_addr_list = static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(addr_ptrs));
            win64_return(s, static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(&he)));
#else
            teb::set_error(s, kWsaHostNotFound);
            win64_return(s, 0);
#endif
        });

        // getaddrinfo(pNodeName, pServiceName, pHints, ppResult)
        ws("getaddrinfo", 0, [this](CpuState& s) {
            const std::uint64_t pp_res = win64_arg(s, 3);
            if (pp_res != 0U) put<std::uint64_t>(pp_res, 0U);
            if (!config.online) {
                teb::set_error(s, kWsaHostNotFound);
                return win64_return(s, kWsaHostNotFound);
            }
#if !defined(_WIN32)
            if (pp_res == 0U) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kWsaeFault);
            }
            const std::uint64_t node_ptr = win64_arg(s, 0);
            const std::uint64_t serv_ptr = win64_arg(s, 1);
            const std::uint64_t hints_ptr = win64_arg(s, 2);
            const std::string node = node_ptr != 0U ? crt_detail::guest_string(node_ptr) : std::string();
            const std::string serv = serv_ptr != 0U ? crt_detail::guest_string(serv_ptr) : std::string();
            addrinfo hints{};
            if (hints_ptr != 0U) {
                const int wflags = get<std::int32_t>(hints_ptr);
                const int wfam = get<std::int32_t>(hints_ptr + 4U);
                const int wtype = get<std::int32_t>(hints_ptr + 8U);
                const int wproto = get<std::int32_t>(hints_ptr + 12U);
                if ((wflags & 0x01) != 0) hints.ai_flags |= AI_PASSIVE;
                if ((wflags & 0x02) != 0) hints.ai_flags |= AI_CANONNAME;
                if ((wflags & 0x04) != 0) hints.ai_flags |= AI_NUMERICHOST;
                hints.ai_family = win_to_posix_af(wfam);
                hints.ai_socktype = wtype;
                hints.ai_protocol = wproto;
            }
            addrinfo* res = nullptr;
            const int gai = ::getaddrinfo(node_ptr != 0U ? node.c_str() : nullptr,
                                          serv_ptr != 0U ? serv.c_str() : nullptr,
                                          hints_ptr != 0U ? &hints : nullptr, &res);
            if (gai != 0 || res == nullptr) {
                teb::set_error(s, kWsaHostNotFound);
                return win64_return(s, kWsaHostNotFound);
            }

            // Build linked Win64 ADDRINFOA list in a single owned heap block for clean freeaddrinfo.
            struct WinAddrInfoNode {
                std::int32_t ai_flags = 0;
                std::int32_t ai_family = 0;
                std::int32_t ai_socktype = 0;
                std::int32_t ai_protocol = 0;
                std::uint64_t ai_addrlen = 0;
                std::uint64_t ai_canonname = 0;
                std::uint64_t ai_addr = 0;
                std::uint64_t ai_next = 0;
            };
            static_assert(sizeof(WinAddrInfoNode) == 48U);
            struct OwnedAddrInfoList {
                std::vector<WinAddrInfoNode> nodes;
                std::vector<std::array<std::uint8_t, 28>> addrs;
                std::vector<std::string> canons;
            };
            auto owned = std::make_unique<OwnedAddrInfoList>();
            for (addrinfo* p = res; p != nullptr; p = p->ai_next) {
                if (p->ai_family != AF_INET && p->ai_family != AF_INET6) continue;
                if (p->ai_addr == nullptr) continue;
                WinAddrInfoNode n{};
                n.ai_flags = p->ai_flags;
                n.ai_family = (p->ai_family == AF_INET6) ? 23 : 2;
                n.ai_socktype = p->ai_socktype;
                n.ai_protocol = p->ai_protocol;
                std::array<std::uint8_t, 28> sa{};
                if (p->ai_family == AF_INET) {
                    n.ai_addrlen = 16U;
                    std::memcpy(sa.data(), p->ai_addr, std::min<std::size_t>(16U, p->ai_addrlen));
                    const std::uint16_t wf = 2U;
                    std::memcpy(sa.data(), &wf, 2U);
                } else {
                    n.ai_addrlen = 28U;
                    std::memcpy(sa.data(), p->ai_addr, std::min<std::size_t>(28U, p->ai_addrlen));
                    const std::uint16_t wf = 23U;
                    std::memcpy(sa.data(), &wf, 2U);
                }
                owned->nodes.push_back(n);
                owned->addrs.push_back(sa);
                owned->canons.emplace_back(p->ai_canonname != nullptr ? p->ai_canonname : "");
            }
            ::freeaddrinfo(res);
            if (owned->nodes.empty()) {
                teb::set_error(s, kWsaHostNotFound);
                return win64_return(s, kWsaHostNotFound);
            }
            for (std::size_t i = 0; i < owned->nodes.size(); ++i) {
                owned->nodes[i].ai_addr =
                    static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(owned->addrs[i].data()));
                if (!owned->canons[i].empty()) {
                    owned->nodes[i].ai_canonname =
                        static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(owned->canons[i].c_str()));
                }
                if (i + 1U < owned->nodes.size()) {
                    owned->nodes[i].ai_next =
                        static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(&owned->nodes[i + 1U]));
                }
            }
            const std::uint64_t head =
                static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(owned->nodes.data()));
            {
                const std::lock_guard<std::mutex> lock(addrinfo_m_);
                addrinfo_allocs_.emplace(head, std::shared_ptr<void>(owned.release(), [](void* p) {
                    delete static_cast<OwnedAddrInfoList*>(p);
                }));
            }
            put<std::uint64_t>(pp_res, head);
            win64_return(s, 0);
#else
            teb::set_error(s, kWsaHostNotFound);
            win64_return(s, kWsaHostNotFound);
#endif
        });

        ws("freeaddrinfo", 0, [this](CpuState& s) {
            const std::uint64_t head = win64_arg(s, 0);
            if (head != 0U) {
                const std::lock_guard<std::mutex> lock(addrinfo_m_);
                addrinfo_allocs_.erase(head);
            }
            win64_return(s, 0);
        });

        ws("getnameinfo", 0, [this](CpuState& s) {
            if (!config.online) {
                teb::set_error(s, kWsaHostNotFound);
                return win64_return(s, kWsaHostNotFound);
            }
#if !defined(_WIN32)
            sockaddr_storage ss{};
            socklen_t slen = 0;
            if (!win_to_posix_sockaddr(win64_arg(s, 0), static_cast<int>(win64_arg(s, 1)), ss, slen)) {
                teb::set_error(s, kWsaeFault);
                return win64_return(s, kWsaeFault);
            }
            const std::uint64_t host_ptr = win64_arg(s, 2);
            const std::uint32_t host_len = static_cast<std::uint32_t>(win64_arg(s, 3));
            const std::uint64_t serv_ptr = win64_arg(s, 4);
            const std::uint32_t serv_len = static_cast<std::uint32_t>(win64_arg(s, 5));
            const int wflags = static_cast<int>(win64_arg(s, 6));
            int pflags = 0;
            if ((wflags & 0x02) != 0) pflags |= NI_NUMERICHOST;
            if ((wflags & 0x08) != 0) pflags |= NI_NUMERICSERV;
            if ((wflags & 0x10) != 0) pflags |= NI_DGRAM;
            const int r = ::getnameinfo(
                reinterpret_cast<const sockaddr*>(&ss), slen,
                host_ptr != 0U ? reinterpret_cast<char*>(static_cast<std::uintptr_t>(host_ptr)) : nullptr,
                host_ptr != 0U ? host_len : 0U,
                serv_ptr != 0U ? reinterpret_cast<char*>(static_cast<std::uintptr_t>(serv_ptr)) : nullptr,
                serv_ptr != 0U ? serv_len : 0U, pflags);
            if (r != 0) {
                teb::set_error(s, kWsaHostNotFound);
                return win64_return(s, kWsaHostNotFound);
            }
            win64_return(s, 0);
#else
            teb::set_error(s, kWsaHostNotFound);
            win64_return(s, kWsaHostNotFound);
#endif
        });

        // Byte order (x64 is little-endian; network order is big-endian).
        ws("htons", 9, [](CpuState& s) { win64_return(s, swap16(static_cast<std::uint16_t>(win64_arg(s, 0)))); });
        ws("ntohs", 15, [](CpuState& s) { win64_return(s, swap16(static_cast<std::uint16_t>(win64_arg(s, 0)))); });
        ws("htonl", 8, [](CpuState& s) { win64_return(s, swap32(static_cast<std::uint32_t>(win64_arg(s, 0)))); });
        ws("ntohl", 14, [](CpuState& s) { win64_return(s, swap32(static_cast<std::uint32_t>(win64_arg(s, 0)))); });

        // inet_addr("a.b.c.d") -> network-order address; INADDR_NONE when malformed.
        ws("inet_addr", 11, [](CpuState& s) {
            std::uint32_t a = 0;
            win64_return(s, parse_ipv4(crt_detail::guest_string(win64_arg(s, 0)), a) ? a : 0xFFFFFFFFU);
        });
        // inet_ntoa(in_addr): per-thread static buffer, as Windows.
        ws("inet_ntoa", 12, [](CpuState& s) {
            thread_local char buf[16];
            format_ipv4(static_cast<std::uint32_t>(win64_arg(s, 0)), buf);
            win64_return(s, static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(buf)));
        });
        // inet_pton(family, src, dst): supports AF_INET (2) and AF_INET6 (23).
        ws("inet_pton", 0, [](CpuState& s) {
            const std::uint64_t fam = win64_arg(s, 0);
            const std::string src = crt_detail::guest_string(win64_arg(s, 1));
            const std::uint64_t dst = win64_arg(s, 2);
            if (fam == 2U) {
                std::uint32_t a = 0;
                if (!parse_ipv4(src, a)) return win64_return(s, 0);
                put<std::uint32_t>(dst, a);
                return win64_return(s, 1);
            }
#if !defined(_WIN32)
            if (fam == 23U) {
                std::uint8_t ip6[16]{};
                const int r = ::inet_pton(AF_INET6, src.c_str(), ip6);
                if (r == 1 && dst != 0U) {
                    std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(dst)), ip6, 16);
                }
                return win64_return(s, static_cast<std::uint64_t>(r));
            }
#endif
            teb::set_error(s, kWsaeAfNoSupport);
            win64_return(s, kSocketError);
        });
        // inet_ntop(family, src, dst, size) -> dst or NULL. Supports AF_INET (2) and AF_INET6 (23).
        ws("inet_ntop", 0, [](CpuState& s) {
            const std::uint64_t fam = win64_arg(s, 0);
            const std::uint64_t src = win64_arg(s, 1);
            const std::uint64_t dst = win64_arg(s, 2);
            const std::uint64_t cap = win64_arg(s, 3);
            if (fam == 2U) {
                char buf[16];
                format_ipv4(get<std::uint32_t>(src), buf);
                if (dst == 0U || cap <= std::strlen(buf)) {
                    teb::set_error(s, kWsaeInval);
                    return win64_return(s, 0);
                }
                std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(dst)), buf, std::strlen(buf) + 1);
                return win64_return(s, dst);
            }
#if !defined(_WIN32)
            if (fam == 23U && src != 0U && dst != 0U) {
                char buf[INET6_ADDRSTRLEN]{};
                if (::inet_ntop(AF_INET6,
                                reinterpret_cast<const void*>(static_cast<std::uintptr_t>(src)),
                                buf, sizeof(buf)) == nullptr) {
                    teb::set_error(s, kWsaeInval);
                    return win64_return(s, 0);
                }
                const std::size_t n = std::strlen(buf);
                if (cap <= n) {
                    teb::set_error(s, kWsaeInval);
                    return win64_return(s, 0);
                }
                std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(dst)), buf, n + 1);
                return win64_return(s, dst);
            }
#endif
            teb::set_error(s, kWsaeAfNoSupport);
            win64_return(s, 0);
        });

        // --- WinHTTP --------------------------------------------------------------------------
        auto http = [&](const char* name, Runtime::ImportShim shim) { n += rt_.set_import("WINHTTP.dll", name, shim); };

        // WinHttpOpen(pszAgentW, dwAccessType, pszProxyW, pszProxyBypassW, dwFlags)
        http("WinHttpOpen", [this](CpuState& s) {
            const std::uint64_t h = next_handle_ += 4;
            WinHttpSession sess{};
            sess.user_agent = read_wide_string(win64_arg(s, 0));
            const std::lock_guard<std::mutex> lock(http_m_);
            sessions_.emplace(h, std::move(sess));
            win64_return(s, h);
        });
        // WinHttpConnect(hSession, pswzServerName, nServerPort, dwReserved)
        http("WinHttpConnect", [this](CpuState& s) {
            const std::uint64_t sess_h = win64_arg(s, 0);
            const std::string host = read_wide_string(win64_arg(s, 1));
            const std::uint16_t port = static_cast<std::uint16_t>(win64_arg(s, 2));
            const std::uint64_t h = next_handle_ += 4;
            const std::lock_guard<std::mutex> lock(http_m_);
            WinHttpConn conn{};
            conn.session_handle = sess_h;
            conn.host = host;
            conn.port = port;
            if (auto it = sessions_.find(sess_h); it != sessions_.end()) {
                conn.connect_timeout_ms = it->second.connect_timeout_ms;
                conn.read_timeout_ms = it->second.read_timeout_ms;
                conn.user_agent = it->second.user_agent;
            }
            conns_.emplace(h, std::move(conn));
            win64_return(s, h);
        });
        // WinHttpOpenRequest(hConnect, pwszVerb, pwszObjectName, pwszVersion, pwszReferrer, ppwszAcceptTypes, dwFlags)
        http("WinHttpOpenRequest", [this](CpuState& s) {
            const std::uint64_t conn_h = win64_arg(s, 0);
            std::string verb = read_wide_string(win64_arg(s, 1));
            if (verb.empty()) verb = "GET";
            std::string path = read_wide_string(win64_arg(s, 2));
            if (path.empty()) path = "/";
            else if (path.front() != '/') path.insert(path.begin(), '/');
            const std::uint32_t flags = static_cast<std::uint32_t>(win64_arg(s, 6));
            const std::uint64_t h = next_handle_ += 4;
            const std::lock_guard<std::mutex> lock(http_m_);
            WinHttpReq req{};
            req.verb = std::move(verb);
            req.path = std::move(path);
            req.secure = (flags & kWinhttpFlagSecure) != 0U;
            if (auto it = conns_.find(conn_h); it != conns_.end()) {
                req.host = it->second.host;
                req.port = it->second.port;
                req.connect_timeout_ms = it->second.connect_timeout_ms;
                req.read_timeout_ms = it->second.read_timeout_ms;
                req.user_agent = it->second.user_agent;
            }
            reqs_.emplace(h, std::move(req));
            win64_return(s, h);
        });
        http("WinHttpCloseHandle", [this](CpuState& s) {
            const std::uint64_t h = win64_arg(s, 0);
            const std::lock_guard<std::mutex> lock(http_m_);
            reqs_.erase(h);
            conns_.erase(h);
            sessions_.erase(h);
            win64_return(s, 1);
        });
        http("WinHttpSetOption", [](CpuState& s) { win64_return(s, 1); });
        // WinHttpSetTimeouts(hInternet, nResolveTimeout, nConnectTimeout, nSendTimeout, nReceiveTimeout)
        http("WinHttpSetTimeouts", [this](CpuState& s) {
            const std::uint64_t h = win64_arg(s, 0);
            const int conn_ms = static_cast<int>(win64_arg(s, 2));
            const int recv_ms = static_cast<int>(win64_arg(s, 4));
            const std::lock_guard<std::mutex> lock(http_m_);
            if (auto it = sessions_.find(h); it != sessions_.end()) {
                if (conn_ms > 0) it->second.connect_timeout_ms = conn_ms;
                if (recv_ms > 0) it->second.read_timeout_ms = recv_ms;
            }
            if (auto it = reqs_.find(h); it != reqs_.end()) {
                if (conn_ms > 0) it->second.connect_timeout_ms = conn_ms;
                if (recv_ms > 0) it->second.read_timeout_ms = recv_ms;
            }
            win64_return(s, 1);
        });
        // WinHttpAddRequestHeaders(hRequest, lpszHeaders, dwHeadersLength, dwModifiers)
        http("WinHttpAddRequestHeaders", [this](CpuState& s) {
            const std::uint64_t h = win64_arg(s, 0);
            const std::string hdr = read_wide_string_len(win64_arg(s, 1), static_cast<std::int32_t>(win64_arg(s, 2)));
            const std::lock_guard<std::mutex> lock(http_m_);
            if (auto it = reqs_.find(h); it != reqs_.end() && !hdr.empty()) {
                if (!it->second.headers.empty() && it->second.headers.back() != '\n') it->second.headers += "\r\n";
                it->second.headers += hdr;
            }
            win64_return(s, 1);
        });
        // WinHttpSendRequest(hRequest, lpszHeaders, dwHeadersLength, lpOptional, dwOptionalLength, dwTotalLength, dwContext)
        http("WinHttpSendRequest", [this](CpuState& s) {
            if (!config.online) {
                teb::set_error(s, kErrorWinhttpNameNotResolved);
                return win64_return(s, 0);
            }
            const std::uint64_t h = win64_arg(s, 0);
            const std::string hdr = read_wide_string_len(win64_arg(s, 1), static_cast<std::int32_t>(win64_arg(s, 2)));
            const std::uint64_t opt_ptr = win64_arg(s, 3);
            const std::uint32_t opt_len = static_cast<std::uint32_t>(win64_arg(s, 4));
            const std::uint32_t total_len = static_cast<std::uint32_t>(win64_arg(s, 5));

            WinHttpReq req_copy{};
            bool defer_send = false;
            {
                const std::lock_guard<std::mutex> lock(http_m_);
                auto it = reqs_.find(h);
                if (it == reqs_.end()) {
                    teb::set_error(s, kErrorWinhttpIncorrectHandleType);
                    return win64_return(s, 0);
                }
                if (!hdr.empty()) {
                    if (!it->second.headers.empty() && it->second.headers.back() != '\n') it->second.headers += "\r\n";
                    it->second.headers += hdr;
                }
                it->second.body.clear();
                if (opt_ptr != 0U && opt_len > 0U) {
                    const auto* p = reinterpret_cast<const std::uint8_t*>(static_cast<std::uintptr_t>(opt_ptr));
                    it->second.body.assign(p, p + opt_len);
                }
                it->second.expected_body_len = total_len;
                it->second.sent = true;
                it->second.executed = false;
                it->second.received = false;
                it->second.read_pos = 0U;
                it->second.response = {};
                defer_send = (total_len > opt_len);
                if (!defer_send) req_copy = it->second;
            }
            if (defer_send) return win64_return(s, 1);

            NetHttpResponse resp{};
            std::uint32_t win_err = 0U;
            if (!perform_http_request(req_copy, resp, win_err)) {
                teb::set_error(s, win_err != 0U ? win_err : kErrorWinhttpCannotConnect);
                return win64_return(s, 0);
            }
            const std::lock_guard<std::mutex> lock(http_m_);
            if (auto it = reqs_.find(h); it != reqs_.end()) {
                it->second.response = std::move(resp);
                it->second.executed = true;
            }
            win64_return(s, 1);
        });
        // WinHttpWriteData(hRequest, lpBuffer, dwNumberOfBytesToWrite, lpdwNumberOfBytesWritten)
        http("WinHttpWriteData", [this](CpuState& s) {
            if (!config.online) {
                teb::set_error(s, kErrorWinhttpIncorrectHandleState);
                return win64_return(s, 0);
            }
            const std::uint64_t h = win64_arg(s, 0);
            const std::uint64_t buf_ptr = win64_arg(s, 1);
            const std::uint32_t len = static_cast<std::uint32_t>(win64_arg(s, 2));
            const std::uint64_t written_ptr = win64_arg(s, 3);
            const std::lock_guard<std::mutex> lock(http_m_);
            auto it = reqs_.find(h);
            if (it == reqs_.end() || !it->second.sent) {
                teb::set_error(s, kErrorWinhttpIncorrectHandleState);
                return win64_return(s, 0);
            }
            if (buf_ptr != 0U && len > 0U) {
                const auto* p = reinterpret_cast<const std::uint8_t*>(static_cast<std::uintptr_t>(buf_ptr));
                it->second.body.insert(it->second.body.end(), p, p + len);
            }
            if (written_ptr != 0U) put<std::uint32_t>(written_ptr, len);
            win64_return(s, 1);
        });
        // WinHttpReceiveResponse(hRequest, lpReserved)
        http("WinHttpReceiveResponse", [this](CpuState& s) {
            if (!config.online) {
                teb::set_error(s, kErrorWinhttpIncorrectHandleState);
                return win64_return(s, 0);
            }
            const std::uint64_t h = win64_arg(s, 0);
            WinHttpReq req_copy{};
            bool need_exec = false;
            {
                const std::lock_guard<std::mutex> lock(http_m_);
                auto it = reqs_.find(h);
                if (it == reqs_.end() || !it->second.sent) {
                    teb::set_error(s, kErrorWinhttpIncorrectHandleState);
                    return win64_return(s, 0);
                }
                if (it->second.executed) {
                    it->second.received = true;
                    return win64_return(s, 1);
                }
                need_exec = true;
                req_copy = it->second;
            }
            if (need_exec) {
                NetHttpResponse resp{};
                std::uint32_t win_err = 0U;
                if (!perform_http_request(req_copy, resp, win_err)) {
                    teb::set_error(s, win_err != 0U ? win_err : kErrorWinhttpCannotConnect);
                    return win64_return(s, 0);
                }
                const std::lock_guard<std::mutex> lock(http_m_);
                if (auto it = reqs_.find(h); it != reqs_.end()) {
                    it->second.response = std::move(resp);
                    it->second.executed = true;
                    it->second.received = true;
                }
            }
            win64_return(s, 1);
        });
        // WinHttpQueryDataAvailable(hRequest, lpdwNumberOfBytesAvailable)
        http("WinHttpQueryDataAvailable", [this](CpuState& s) {
            if (!config.online) {
                teb::set_error(s, kErrorWinhttpIncorrectHandleState);
                return win64_return(s, 0);
            }
            const std::uint64_t h = win64_arg(s, 0);
            const std::uint64_t out_ptr = win64_arg(s, 1);
            const std::lock_guard<std::mutex> lock(http_m_);
            auto it = reqs_.find(h);
            if (it == reqs_.end() || !it->second.received) {
                teb::set_error(s, kErrorWinhttpIncorrectHandleState);
                return win64_return(s, 0);
            }
            const std::size_t rem = (it->second.read_pos < it->second.response.body.size())
                                        ? (it->second.response.body.size() - it->second.read_pos)
                                        : 0U;
            // Cap each reported chunk to 64 KiB like Windows WinHTTP so large responses stream
            // incrementally without giant single-chunk guest allocations.
            const std::size_t avail = std::min<std::size_t>(rem, 65536U);
            if (out_ptr != 0U) put<std::uint32_t>(out_ptr, static_cast<std::uint32_t>(avail));
            win64_return(s, 1);
        });
        // WinHttpReadData(hRequest, lpBuffer, dwNumberOfBytesToRead, lpdwNumberOfBytesRead)
        http("WinHttpReadData", [this](CpuState& s) {
            if (!config.online) {
                teb::set_error(s, kErrorWinhttpIncorrectHandleState);
                return win64_return(s, 0);
            }
            const std::uint64_t h = win64_arg(s, 0);
            const std::uint64_t buf_ptr = win64_arg(s, 1);
            const std::uint32_t want = static_cast<std::uint32_t>(win64_arg(s, 2));
            const std::uint64_t read_ptr = win64_arg(s, 3);
            const std::lock_guard<std::mutex> lock(http_m_);
            auto it = reqs_.find(h);
            if (it == reqs_.end() || !it->second.received) {
                teb::set_error(s, kErrorWinhttpIncorrectHandleState);
                return win64_return(s, 0);
            }
            const auto& body = it->second.response.body;
            const std::size_t rem = (it->second.read_pos < body.size()) ? (body.size() - it->second.read_pos) : 0U;
            const std::size_t take = std::min<std::size_t>(rem, want);
            if (take > 0U && buf_ptr != 0U) {
                std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(buf_ptr)),
                            body.data() + it->second.read_pos, take);
                it->second.read_pos += take;
            }
            if (read_ptr != 0U) put<std::uint32_t>(read_ptr, static_cast<std::uint32_t>(take));
            win64_return(s, 1);
        });
        // WinHttpQueryHeaders(hRequest, dwInfoLevel, pwszName, lpBuffer, lpdwBufferLength, lpdwIndex)
        http("WinHttpQueryHeaders", [this](CpuState& s) {
            if (!config.online) {
                teb::set_error(s, kErrorWinhttpIncorrectHandleState);
                return win64_return(s, 0);
            }
            const std::uint64_t h = win64_arg(s, 0);
            const std::uint32_t level = static_cast<std::uint32_t>(win64_arg(s, 1));
            const std::uint64_t buf_ptr = win64_arg(s, 3);
            const std::uint64_t len_ptr = win64_arg(s, 4);
            const std::lock_guard<std::mutex> lock(http_m_);
            auto it = reqs_.find(h);
            if (it == reqs_.end() || !it->second.received || len_ptr == 0U) {
                teb::set_error(s, kErrorWinhttpIncorrectHandleState);
                return win64_return(s, 0);
            }
            const std::uint32_t query = level & 0xFFFFU;
            const bool as_number = (level & 0x20000000U) != 0U;  // WINHTTP_QUERY_FLAG_NUMBER
            if (query == 19U) {  // WINHTTP_QUERY_STATUS_CODE
                if (as_number) {
                    if (buf_ptr != 0U && get<std::uint32_t>(len_ptr) >= 4U) {
                        put<std::uint32_t>(buf_ptr, static_cast<std::uint32_t>(it->second.response.status));
                        put<std::uint32_t>(len_ptr, 4U);
                        return win64_return(s, 1);
                    }
                    put<std::uint32_t>(len_ptr, 4U);
                    teb::set_error(s, 122U);  // ERROR_INSUFFICIENT_BUFFER
                    return win64_return(s, 0);
                }
                const std::string code_str = std::to_string(it->second.response.status);
                return win64_return(s, write_wide_out(s, code_str, buf_ptr, len_ptr) ? 1 : 0);
            }
            if (query == 5U) {  // WINHTTP_QUERY_CONTENT_LENGTH
                if (as_number) {
                    if (buf_ptr != 0U && get<std::uint32_t>(len_ptr) >= 4U) {
                        put<std::uint32_t>(buf_ptr, static_cast<std::uint32_t>(it->second.response.body.size()));
                        put<std::uint32_t>(len_ptr, 4U);
                        return win64_return(s, 1);
                    }
                    put<std::uint32_t>(len_ptr, 4U);
                    teb::set_error(s, 122U);
                    return win64_return(s, 0);
                }
                return win64_return(s, write_wide_out(s, std::to_string(it->second.response.body.size()), buf_ptr, len_ptr) ? 1 : 0);
            }
            return win64_return(s, write_wide_out(s, it->second.response.raw_headers, buf_ptr, len_ptr) ? 1 : 0);
        });

        n += rt_.set_import("WININET.dll", "DeleteUrlCacheEntry", [this](CpuState& s) {
            if (config.online) return win64_return(s, 1);
            teb::set_error(s, 2);  // ERROR_FILE_NOT_FOUND
            win64_return(s, 0);
        });

        // URLDownloadToFileA(pCaller, szURL, szFileName, dwReserved, lpfnCB) -> HRESULT (0 = S_OK)
        n += rt_.set_import("urlmon.dll", "URLDownloadToFileA", [this](CpuState& s) {
            if (!config.online) return win64_return(s, kInetEResourceNotFound);
            const std::string url = crt_detail::guest_string(win64_arg(s, 1));
            const std::string file = crt_detail::guest_string(win64_arg(s, 2));
            if (url.empty() || file.empty()) return win64_return(s, kInetEResourceNotFound);

            NetHttpResponse resp{};
            std::uint32_t win_err = 0U;
            if (!perform_http_url("GET", url, {}, {}, 15000, 30000, resp, win_err) ||
                resp.status < 200 || resp.status >= 300) {
                return win64_return(s, kInetEResourceNotFound);
            }
            bool written = false;
            if (config.write_file) {
                written = config.write_file(file, resp.body);
            } else {
                std::ofstream out(file, std::ios::binary | std::ios::trunc);
                if (out) {
                    if (!resp.body.empty()) {
                        out.write(reinterpret_cast<const char*>(resp.body.data()),
                                  static_cast<std::streamsize>(resp.body.size()));
                    }
                    written = static_cast<bool>(out);
                }
            }
            win64_return(s, written ? 0ULL : kInetEResourceNotFound);
        });
        return n;
    }

private:
#if defined(MSG_NOSIGNAL)
    static constexpr int kMsgNoSignal = MSG_NOSIGNAL;
#else
    static constexpr int kMsgNoSignal = 0;
#endif

    struct SockEntry {
        int fd = -1;
        int af = 2;
        int type = 1;
        int proto = 0;
        bool nonblocking = false;
    };

    struct WinHttpSession {
        std::string user_agent;
        int connect_timeout_ms = 15000;
        int read_timeout_ms = 20000;
    };
    struct WinHttpConn {
        std::uint64_t session_handle = 0;
        std::string host;
        std::uint16_t port = 0;
        std::string user_agent;
        int connect_timeout_ms = 15000;
        int read_timeout_ms = 20000;
    };
    struct WinHttpReq {
        std::string host;
        std::uint16_t port = 0;
        std::string verb = "GET";
        std::string path = "/";
        std::string user_agent;
        std::string headers;
        std::vector<std::uint8_t> body;
        std::uint32_t expected_body_len = 0;
        bool secure = false;
        int connect_timeout_ms = 15000;
        int read_timeout_ms = 20000;
        bool sent = false;
        bool executed = false;
        bool received = false;
        std::size_t read_pos = 0;
        NetHttpResponse response{};
    };

    void cleanup_all() noexcept {
        {
            const std::lock_guard<std::mutex> lock(sock_m_);
#if !defined(_WIN32)
            for (const auto& [h, e] : sockets_) {
                (void)h;
                if (e.fd >= 0) (void)::close(e.fd);
            }
#endif
            sockets_.clear();
        }
        {
            const std::lock_guard<std::mutex> lock(addrinfo_m_);
            addrinfo_allocs_.clear();
        }
    }

    static std::uint64_t swap16(std::uint16_t v) { return static_cast<std::uint16_t>((v >> 8) | (v << 8)); }
    static std::uint64_t swap32(std::uint32_t v) {
        return ((v & 0xFFU) << 24) | ((v & 0xFF00U) << 8) | ((v >> 8) & 0xFF00U) | (v >> 24);
    }

    static bool parse_ipv4(const std::string& t, std::uint32_t& out) {
        std::uint32_t parts[4] = {};
        int count = 0;
        std::uint32_t cur = 0;
        bool digits = false;
        for (std::size_t i = 0; i <= t.size(); ++i) {
            const char c = i < t.size() ? t[i] : '.';
            if (c >= '0' && c <= '9') {
                cur = cur * 10 + static_cast<std::uint32_t>(c - '0');
                digits = true;
                if (cur > 255) return false;
            } else if (c == '.' && digits && count < 4) {
                parts[count++] = cur;
                cur = 0;
                digits = false;
            } else {
                return false;
            }
        }
        if (count != 4) return false;
        out = parts[0] | (parts[1] << 8) | (parts[2] << 16) | (parts[3] << 24);
        return true;
    }

    static void format_ipv4(std::uint32_t a, char* buf) {
        std::snprintf(buf, 16, "%u.%u.%u.%u", a & 0xFF, (a >> 8) & 0xFF, (a >> 16) & 0xFF, a >> 24);
    }

    static std::string read_wide_string(std::uint64_t addr) {
        if (addr == 0U) return {};
        std::string out;
        for (std::size_t i = 0; i < 65536U; ++i) {
            const std::uint16_t ch = crt_detail::get<std::uint16_t>(addr + i * 2U);
            if (ch == 0U) break;
            if (ch < 0x80U) {
                out.push_back(static_cast<char>(ch));
            } else if (ch < 0x800U) {
                out.push_back(static_cast<char>(0xC0U | (ch >> 6)));
                out.push_back(static_cast<char>(0x80U | (ch & 0x3FU)));
            } else {
                out.push_back(static_cast<char>(0xE0U | (ch >> 12)));
                out.push_back(static_cast<char>(0x80U | ((ch >> 6) & 0x3FU)));
                out.push_back(static_cast<char>(0x80U | (ch & 0x3FU)));
            }
        }
        return out;
    }

    static std::string read_wide_string_len(std::uint64_t addr, std::int32_t len) {
        if (addr == 0U) return {};
        if (len < 0) return read_wide_string(addr);
        std::string out;
        out.reserve(static_cast<std::size_t>(len));
        for (std::int32_t i = 0; i < len && i < 65536; ++i) {
            const std::uint16_t ch = crt_detail::get<std::uint16_t>(addr + static_cast<std::uint64_t>(i) * 2U);
            if (ch == 0U) break;
            if (ch < 0x80U) out.push_back(static_cast<char>(ch));
        }
        return out;
    }

    static bool write_wide_out(CpuState& s, const std::string& text, std::uint64_t buf_ptr, std::uint64_t len_ptr) {
        const std::uint32_t needed_bytes = static_cast<std::uint32_t>((text.size() + 1U) * 2U);
        const std::uint32_t cap = crt_detail::get<std::uint32_t>(len_ptr);
        if (buf_ptr == 0U || cap < needed_bytes) {
            crt_detail::put<std::uint32_t>(len_ptr, needed_bytes);
            teb::set_error(s, 122U);  // ERROR_INSUFFICIENT_BUFFER
            return false;
        }
        for (std::size_t i = 0; i < text.size(); ++i) {
            crt_detail::put<std::uint16_t>(buf_ptr + i * 2U, static_cast<std::uint8_t>(text[i]));
        }
        crt_detail::put<std::uint16_t>(buf_ptr + text.size() * 2U, 0U);
        crt_detail::put<std::uint32_t>(len_ptr, static_cast<std::uint32_t>(text.size() * 2U));
        return true;
    }

    std::uint64_t register_fd(int fd, int af, int type, int proto, bool nb) {
        const std::uint64_t h = next_sock_.fetch_add(4U);
        const std::lock_guard<std::mutex> lock(sock_m_);
        sockets_.emplace(h, SockEntry{fd, af, type, proto, nb});
        return h;
    }

    int lookup_fd_silent(std::uint64_t handle) {
        const std::lock_guard<std::mutex> lock(sock_m_);
        const auto it = sockets_.find(handle);
        return it != sockets_.end() ? it->second.fd : -1;
    }

    int lookup_fd(CpuState& s, std::uint64_t handle) {
        if (!config.online) {
            teb::set_error(s, kWsaeNotSock);
            return -1;
        }
        const int fd = lookup_fd_silent(handle);
        if (fd < 0) teb::set_error(s, kWsaeNotSock);
        return fd;
    }

    std::uint64_t create_socket(CpuState& s, int win_af, int type, int proto) {
        if (!config.online) {
            teb::set_error(s, kWsaeNetDown);
            return kInvalidSocket;
        }
#if !defined(_WIN32)
        const int af = win_to_posix_af(win_af);
        if (af < 0) {
            teb::set_error(s, kWsaeAfNoSupport);
            return kInvalidSocket;
        }
        const int fd = ::socket(af, type, proto);
        if (fd < 0) {
            teb::set_error(s, errno_to_wsa(errno));
            return kInvalidSocket;
        }
        (void)::fcntl(fd, F_SETFD, FD_CLOEXEC);
        return register_fd(fd, af, type, proto, false);
#else
        (void)win_af; (void)type; (void)proto;
        teb::set_error(s, kWsaeNetDown);
        return kInvalidSocket;
#endif
    }

#if !defined(_WIN32)
    static int win_to_posix_af(int win_af) noexcept {
        if (win_af == 0) return AF_UNSPEC;
        if (win_af == 2) return AF_INET;
        if (win_af == 23) return AF_INET6;
        return -1;
    }

    static int map_msg_flags(int wflags) noexcept {
        int pf = 0;
        if ((wflags & 0x1) != 0) pf |= MSG_OOB;
        if ((wflags & 0x2) != 0) pf |= MSG_PEEK;
        if ((wflags & 0x4) != 0) pf |= MSG_DONTROUTE;
        return pf;
    }

    static std::uint32_t errno_to_wsa(int e) noexcept {
        switch (e) {
        case EACCES: return 10013;
        case EFAULT: return kWsaeFault;
        case EINVAL: return kWsaeInval;
        case EMFILE: return 10024;
        case EAGAIN:
#if defined(EWOULDBLOCK) && EWOULDBLOCK != EAGAIN
        case EWOULDBLOCK:
#endif
            return kWsaeWouldBlock;
        case EINPROGRESS: return kWsaeInProgress;
        case EALREADY: return kWsaeAlready;
        case EBADF:
        case ENOTSOCK: return kWsaeNotSock;
        case EDESTADDRREQ: return 10039;
        case EMSGSIZE: return kWsaeMsgSize;
        case EPROTOTYPE: return 10041;
        case ENOPROTOOPT: return kWsaeNoProtoOpt;
        case EPROTONOSUPPORT: return 10043;
        case EOPNOTSUPP: return 10045;
        case EAFNOSUPPORT: return kWsaeAfNoSupport;
        case EADDRINUSE: return kWsaeAddrInUse;
        case EADDRNOTAVAIL: return kWsaeAddrNotAvail;
        case ENETDOWN: return kWsaeNetDown;
        case ENETUNREACH: return kWsaeNetUnreach;
        case ECONNABORTED: return kWsaeConnAborted;
        case ECONNRESET:
        case EPIPE: return kWsaeConnReset;
        case ENOBUFS:
        case ENOMEM: return kWsaeNoBufs;
        case EISCONN: return kWsaeIsConn;
        case ENOTCONN: return kWsaeNotConn;
        case ESHUTDOWN: return 10058;
        case ETIMEDOUT: return kWsaeTimedOut;
        case ECONNREFUSED: return kWsaeConnRefused;
        case EHOSTUNREACH: return kWsaeHostUnreach;
        default: return kWsaeInval;
        }
    }

    static bool map_sockopt(int win_lvl, int win_opt, int& plvl, int& popt) noexcept {
        if (win_lvl == 0xFFFF) {  // SOL_SOCKET
            plvl = SOL_SOCKET;
            switch (win_opt) {
            case 0x0001: popt = SO_DEBUG; return true;
            case 0x0004: popt = SO_REUSEADDR; return true;
            case 0x0008: popt = SO_KEEPALIVE; return true;
            case 0x0010: popt = SO_DONTROUTE; return true;
            case 0x0020: popt = SO_BROADCAST; return true;
            case 0x0080: popt = SO_LINGER; return true;
            case 0x0100: popt = SO_OOBINLINE; return true;
            case 0x1001: popt = SO_SNDBUF; return true;
            case 0x1002: popt = SO_RCVBUF; return true;
            case 0x1007: popt = SO_ERROR; return true;
            case 0x1008: popt = SO_TYPE; return true;
            default: return false;
            }
        }
        if (win_lvl == 6) {  // IPPROTO_TCP
            plvl = IPPROTO_TCP;
            if (win_opt == 1) {
                popt = TCP_NODELAY;
                return true;
            }
            return false;
        }
        if (win_lvl == 0) {  // IPPROTO_IP
            plvl = IPPROTO_IP;
            switch (win_opt) {
            case 3: popt = IP_TOS; return true;
            case 4: popt = IP_TTL; return true;
            case 9: popt = IP_MULTICAST_IF; return true;
            case 10: popt = IP_MULTICAST_TTL; return true;
            case 11: popt = IP_MULTICAST_LOOP; return true;
            case 12: popt = IP_ADD_MEMBERSHIP; return true;
            case 13: popt = IP_DROP_MEMBERSHIP; return true;
            default: return false;
            }
        }
        if (win_lvl == 41) {  // IPPROTO_IPV6
            plvl = IPPROTO_IPV6;
            if (win_opt == 27) {
                popt = IPV6_V6ONLY;
                return true;
            }
            return false;
        }
        return false;
    }

    static bool win_to_posix_sockaddr(std::uint64_t ptr, int len, sockaddr_storage& out, socklen_t& out_len) noexcept {
        if (ptr == 0U || len < 2) return false;
        std::memset(&out, 0, sizeof(out));
        const std::uint16_t wfam = crt_detail::get<std::uint16_t>(ptr);
        if (wfam == 2U && len >= 16) {
            std::memcpy(&out, reinterpret_cast<const void*>(static_cast<std::uintptr_t>(ptr)), 16U);
            reinterpret_cast<sockaddr_in*>(&out)->sin_family = AF_INET;
            out_len = sizeof(sockaddr_in);
            return true;
        }
        if (wfam == 23U && len >= 28) {
            std::memcpy(&out, reinterpret_cast<const void*>(static_cast<std::uintptr_t>(ptr)), 28U);
            reinterpret_cast<sockaddr_in6*>(&out)->sin6_family = AF_INET6;
            out_len = sizeof(sockaddr_in6);
            return true;
        }
        return false;
    }

    static bool posix_to_win_sockaddr(const sockaddr_storage& ss, socklen_t slen,
                                      std::uint64_t ptr, std::uint64_t len_ptr) noexcept {
        if (ptr == 0U || len_ptr == 0U) return false;
        const int cap = crt_detail::get<std::int32_t>(len_ptr);
        if (ss.ss_family == AF_INET) {
            if (cap < 16) {
                crt_detail::put<std::int32_t>(len_ptr, 16);
                return false;
            }
            std::uint8_t buf[16]{};
            std::memcpy(buf, &ss, std::min<std::size_t>(16U, slen));
            const std::uint16_t wfam = 2U;
            std::memcpy(buf, &wfam, 2U);
            std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(ptr)), buf, 16U);
            crt_detail::put<std::int32_t>(len_ptr, 16);
            return true;
        }
        if (ss.ss_family == AF_INET6) {
            if (cap < 28) {
                crt_detail::put<std::int32_t>(len_ptr, 28);
                return false;
            }
            std::uint8_t buf[28]{};
            std::memcpy(buf, &ss, std::min<std::size_t>(28U, slen));
            const std::uint16_t wfam = 23U;
            std::memcpy(buf, &wfam, 2U);
            std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(ptr)), buf, 28U);
            crt_detail::put<std::int32_t>(len_ptr, 28);
            return true;
        }
        return false;
    }
#endif

    // --- HTTP / HTTPS execution (Android HttpURLConnection transport OR built-in POSIX HTTP/1.1) ---
    bool perform_http_request(const WinHttpReq& req, NetHttpResponse& out, std::uint32_t& win_err) {
        std::string host = req.host;
        while (!host.empty() && host.back() == '/') host.pop_back();
        const std::uint16_t default_port = req.secure ? 443U : 80U;
        const std::uint16_t port = req.port != 0U ? req.port : default_port;
        std::string url = (req.secure ? "https://" : "http://") + host;
        if (port != default_port) url += ":" + std::to_string(port);
        url += req.path;
        std::string headers = req.headers;
        if (!req.user_agent.empty() && headers.find("User-Agent:") == std::string::npos &&
            headers.find("user-agent:") == std::string::npos) {
            if (!headers.empty() && headers.back() != '\n') headers += "\r\n";
            headers += "User-Agent: " + req.user_agent;
        }
        return perform_http_url(req.verb, url, headers, req.body,
                                req.connect_timeout_ms, req.read_timeout_ms, out, win_err);
    }

    static bool parse_http_url(std::string_view url, bool& https, std::string& host,
                               std::uint16_t& port, std::string& path) {
        https = false;
        std::string_view rest = url;
        if (rest.rfind("http://", 0U) == 0U) {
            rest.remove_prefix(7U);
            https = false;
        } else if (rest.rfind("https://", 0U) == 0U) {
            rest.remove_prefix(8U);
            https = true;
        } else {
            return false;
        }
        const std::size_t slash = rest.find('/');
        std::string_view authority = (slash == std::string_view::npos) ? rest : rest.substr(0U, slash);
        path = (slash == std::string_view::npos) ? "/" : std::string(rest.substr(slash));
        port = https ? 443U : 80U;
        if (authority.empty()) return false;
        if (authority.front() == '[') {
            const std::size_t rb = authority.find(']');
            if (rb == std::string_view::npos) return false;
            host = std::string(authority.substr(1U, rb - 1U));
            if (rb + 1U < authority.size() && authority[rb + 1U] == ':') {
                port = static_cast<std::uint16_t>(std::strtoul(std::string(authority.substr(rb + 2U)).c_str(), nullptr, 10));
            }
        } else {
            const std::size_t colon = authority.rfind(':');
            if (colon != std::string_view::npos) {
                host = std::string(authority.substr(0U, colon));
                port = static_cast<std::uint16_t>(std::strtoul(std::string(authority.substr(colon + 1U)).c_str(), nullptr, 10));
            } else {
                host = std::string(authority);
            }
        }
        return !host.empty() && port != 0U;
    }

    static std::vector<std::uint8_t> decode_chunked_body(std::span<const std::uint8_t> raw) {
        std::vector<std::uint8_t> out;
        std::size_t pos = 0;
        while (pos < raw.size()) {
            std::size_t line_end = pos;
            while (line_end + 1U < raw.size() && !(raw[line_end] == '\r' && raw[line_end + 1U] == '\n')) ++line_end;
            if (line_end + 1U >= raw.size()) break;
            std::size_t chunk_sz = 0;
            bool overflow = false;
            bool any_digit = false;
            for (std::size_t i = pos; i < line_end; ++i) {
                const char c = static_cast<char>(raw[i]);
                if (c == ';') break;
                std::size_t digit = 0;
                if (c >= '0' && c <= '9') digit = static_cast<std::size_t>(c - '0');
                else if (c >= 'a' && c <= 'f') digit = static_cast<std::size_t>(10 + c - 'a');
                else if (c >= 'A' && c <= 'F') digit = static_cast<std::size_t>(10 + c - 'A');
                else if (c == ' ' || c == '\t') continue;
                else break;
                any_digit = true;
                if (chunk_sz > ((std::numeric_limits<std::size_t>::max() - digit) >> 4U)) {
                    overflow = true;
                    break;
                }
                chunk_sz = (chunk_sz << 4U) | digit;
            }
            pos = line_end + 2U;
            if (!any_digit || (!overflow && chunk_sz == 0U)) break;
            const std::size_t rem = raw.size() - pos;
            if (overflow || chunk_sz > rem) chunk_sz = rem;
            out.insert(out.end(), raw.begin() + static_cast<std::ptrdiff_t>(pos),
                       raw.begin() + static_cast<std::ptrdiff_t>(pos + chunk_sz));
            pos += chunk_sz;
            if (pos + 2U <= raw.size() && raw[pos] == '\r' && raw[pos + 1U] == '\n') pos += 2U;
        }
        return out;
    }

    bool perform_http_url(const std::string& method,
                          const std::string& url,
                          const std::string& extra_headers,
                          std::span<const std::uint8_t> body,
                          int connect_timeout_ms,
                          int read_timeout_ms,
                          NetHttpResponse& out,
                          std::uint32_t& win_err) {
        if (config.http_transport) {
            if (config.http_transport(method, url, extra_headers, body, connect_timeout_ms, read_timeout_ms, out)) {
                if (config.on_log) {
                    config.on_log("http " + method + " " + url + " -> " + std::to_string(out.status) +
                                  " (" + std::to_string(out.body.size()) + " B)");
                }
                return true;
            }
            const bool can_fallback_http = (url.rfind("http://", 0U) == 0U);
            if (config.on_log) {
                config.on_log("http_transport failed for " + method + " " + url +
                              (can_fallback_http ? "; trying POSIX HTTP/1.1 fallback" : ""));
            }
            if (!can_fallback_http) {
                win_err = kErrorWinhttpCannotConnect;
                return false;
            }
        }
#if !defined(_WIN32)
        std::string cur_url = url;
        std::string cur_method = method.empty() ? "GET" : method;
        std::span<const std::uint8_t> cur_body = body;
        for (int hop = 0; hop < 5; ++hop) {
            bool https = false;
            std::string host, path;
            std::uint16_t port = 80;
            if (!parse_http_url(cur_url, https, host, port, path)) {
                win_err = kErrorWinhttpInvalidUrl;
                return false;
            }
            if (https) {
                // Plain POSIX fallback has no TLS stack; if redirected from http:// to https://,
                // hand off to the platform HTTPS transport when wired.
                if (hop > 0 && config.http_transport &&
                    config.http_transport(cur_method, cur_url, extra_headers, cur_body,
                                          connect_timeout_ms, read_timeout_ms, out)) {
                    if (config.on_log) {
                        config.on_log("http redirect->https " + cur_method + " " + cur_url + " -> " +
                                      std::to_string(out.status) + " (" + std::to_string(out.body.size()) + " B)");
                    }
                    return true;
                }
                win_err = kErrorWinhttpCannotConnect;
                return false;
            }
            addrinfo hints{};
            hints.ai_family = AF_UNSPEC;
            hints.ai_socktype = SOCK_STREAM;
            addrinfo* res = nullptr;
            const std::string port_s = std::to_string(port);
            if (::getaddrinfo(host.c_str(), port_s.c_str(), &hints, &res) != 0 || res == nullptr) {
                win_err = kErrorWinhttpNameNotResolved;
                return false;
            }
            int fd = -1;
            const int cto = connect_timeout_ms > 0 ? connect_timeout_ms : 15000;
            for (addrinfo* p = res; p != nullptr; p = p->ai_next) {
                const int sfd = ::socket(p->ai_family, p->ai_socktype, p->ai_protocol);
                if (sfd < 0) continue;
                (void)::fcntl(sfd, F_SETFD, FD_CLOEXEC);
                const int fl = ::fcntl(sfd, F_GETFL, 0);
                if (fl >= 0) (void)::fcntl(sfd, F_SETFL, fl | O_NONBLOCK);
                const int cr = ::connect(sfd, p->ai_addr, p->ai_addrlen);
                bool connected = (cr == 0);
                if (!connected && errno == EINPROGRESS) {
                    pollfd pfd{sfd, POLLOUT, 0};
                    if (::poll(&pfd, 1, cto) > 0 && (pfd.revents & POLLOUT) != 0) {
                        int soerr = 0;
                        socklen_t sl = sizeof(soerr);
                        if (::getsockopt(sfd, SOL_SOCKET, SO_ERROR, &soerr, &sl) == 0 && soerr == 0) {
                            connected = true;
                        }
                    }
                }
                if (connected) {
                    if (fl >= 0) (void)::fcntl(sfd, F_SETFL, fl);
                    fd = sfd;
                    break;
                }
                (void)::close(sfd);
            }
            ::freeaddrinfo(res);
            if (fd < 0) {
                win_err = kErrorWinhttpCannotConnect;
                return false;
            }

            const int rto = read_timeout_ms > 0 ? read_timeout_ms : 20000;
            timeval tv{};
            tv.tv_sec = rto / 1000;
            tv.tv_usec = (rto % 1000) * 1000;
            (void)::setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
            (void)::setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

            std::string req_str = cur_method + " " + path + " HTTP/1.1\r\nHost: " + host;
            if (port != 80U) req_str += ":" + port_s;
            req_str += "\r\nConnection: close\r\nAccept-Encoding: identity\r\n";
            if (!extra_headers.empty()) {
                req_str += extra_headers;
                if (req_str.size() < 2U || req_str.substr(req_str.size() - 2U) != "\r\n") req_str += "\r\n";
            }
            if (!cur_body.empty()) {
                req_str += "Content-Length: " + std::to_string(cur_body.size()) + "\r\n";
            }
            req_str += "\r\n";

            auto send_all = [&](const std::uint8_t* data, std::size_t len) -> bool {
                std::size_t off = 0;
                while (off < len) {
                    const ssize_t w = ::send(fd, data + off, len - off, kMsgNoSignal);
                    if (w <= 0) return false;
                    off += static_cast<std::size_t>(w);
                }
                return true;
            };
            bool ok = send_all(reinterpret_cast<const std::uint8_t*>(req_str.data()), req_str.size());
            if (ok && !cur_body.empty()) ok = send_all(cur_body.data(), cur_body.size());

            std::vector<std::uint8_t> raw;
            if (ok) {
                std::uint8_t buf[8192];
                for (;;) {
                    const ssize_t r = ::recv(fd, buf, sizeof(buf), 0);
                    if (r > 0) {
                        raw.insert(raw.end(), buf, buf + r);
                        if (raw.size() > 64U * 1024U * 1024U) break;  // 64 MiB safety cap
                    } else if (r == 0) {
                        break;
                    } else {
                        if (errno == EINTR) continue;
                        ok = false;
                        break;
                    }
                }
            }
            (void)::close(fd);
            if (!ok || raw.empty()) {
                win_err = kErrorWinhttpConnectionError;
                return false;
            }

            // Split headers and body at "\r\n\r\n".
            std::size_t sep = std::string::npos;
            for (std::size_t i = 0; i + 3U < raw.size(); ++i) {
                if (raw[i] == '\r' && raw[i + 1U] == '\n' && raw[i + 2U] == '\r' && raw[i + 3U] == '\n') {
                    sep = i;
                    break;
                }
            }
            if (sep == std::string::npos) {
                win_err = kErrorWinhttpConnectionError;
                return false;
            }
            const std::string hdrs(reinterpret_cast<const char*>(raw.data()), sep);
            int status = 0;
            const std::size_t sp1 = hdrs.find(' ');
            if (sp1 != std::string::npos) status = std::atoi(hdrs.c_str() + sp1 + 1U);

            std::string low_hdrs = hdrs;
            for (char& c : low_hdrs) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));

            if ((status == 301 || status == 302 || status == 303 || status == 307 || status == 308) && hop + 1 < 5) {
                const std::size_t loc = low_hdrs.find("\nlocation:");
                if (loc != std::string::npos) {
                    std::size_t vs = loc + 10U;
                    while (vs < hdrs.size() && (hdrs[vs] == ' ' || hdrs[vs] == '\t')) ++vs;
                    std::size_t ve = hdrs.find('\r', vs);
                    if (ve == std::string::npos) ve = hdrs.find('\n', vs);
                    std::string next = hdrs.substr(vs, ve == std::string::npos ? std::string::npos : ve - vs);
                    if (!next.empty()) {
                        if (next.front() == '/') {
                            cur_url = "http://" + host + (port != 80U ? (":" + port_s) : "") + next;
                        } else {
                            cur_url = next;
                        }
                        if (status == 303) {
                            cur_method = "GET";
                            cur_body = {};
                        }
                        continue;
                    }
                }
            }

            out.status = status;
            out.raw_headers = hdrs;
            const std::span<const std::uint8_t> body_span(raw.data() + sep + 4U, raw.size() - (sep + 4U));
            if (low_hdrs.find("transfer-encoding: chunked") != std::string::npos) {
                out.body = decode_chunked_body(body_span);
            } else {
                out.body.assign(body_span.begin(), body_span.end());
            }
            if (config.on_log) {
                config.on_log("http-posix " + cur_method + " " + cur_url + " -> " + std::to_string(out.status) +
                              " (" + std::to_string(out.body.size()) + " B)");
            }
            return true;
        }
#endif
        win_err = kErrorWinhttpCannotConnect;
        return false;
    }

    Runtime& rt_;
    std::atomic<int> started_{0};
    std::atomic<std::uint64_t> next_handle_{0x00C00000};
    std::atomic<std::uint64_t> next_sock_{0x1000};
    std::mutex sock_m_;
    std::unordered_map<std::uint64_t, SockEntry> sockets_;
    std::mutex addrinfo_m_;
    std::unordered_map<std::uint64_t, std::shared_ptr<void>> addrinfo_allocs_;
    std::mutex http_m_;
    std::unordered_map<std::uint64_t, WinHttpSession> sessions_;
    std::unordered_map<std::uint64_t, WinHttpConn> conns_;
    std::unordered_map<std::uint64_t, WinHttpReq> reqs_;
};

}  // namespace wse::recomp::shim
