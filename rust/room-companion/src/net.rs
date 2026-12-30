use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, UdpSocket};

/// Allows only local/private networks and Tailscale CGNAT (`100.64.0.0/10`).
/// Public internet peers are always rejected.
pub fn is_allowed_peer(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => is_allowed_v4(v4),
        IpAddr::V6(v6) => {
            if let Some(mapped) = v6.to_ipv4_mapped() {
                return is_allowed_v4(mapped);
            }
            is_allowed_v6(v6)
        }
    }
}

fn is_allowed_v4(ip: Ipv4Addr) -> bool {
    let [a, b, _, _] = ip.octets();
    ip.is_loopback()
        || ip.is_private()
        || ip.is_link_local()
        // Tailscale / RFC 6598 CGNAT 100.64.0.0/10
        || (a == 100 && (64..=127).contains(&b))
}

fn is_allowed_v6(ip: Ipv6Addr) -> bool {
    let seg0 = ip.segments()[0];
    ip.is_loopback()
        // Unique Local Address fc00::/7
        || (seg0 & 0xfe00) == 0xfc00
        // Link-local fe80::/10
        || (seg0 & 0xffc0) == 0xfe80
}

/// Discovers usable local IPv4 addresses (LAN + Tailscale) so the pairing QR works on both.
pub fn discover_local_hosts() -> Vec<String> {
    let mut hosts = Vec::new();
    #[cfg(unix)]
    {
        for ip in unix_ipv4_addrs() {
            if !ip.is_loopback() && is_allowed_v4(ip) {
                let s = ip.to_string();
                if !hosts.contains(&s) {
                    hosts.push(s);
                }
            }
        }
    }
    // Fallback / cross-platform default-route probe (no packet leaves the machine for UDP connect).
    for target in ["192.168.1.1:80", "10.0.0.1:80", "100.100.100.100:80"] {
        if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
            if sock.connect(target).is_ok() {
                if let Ok(addr) = sock.local_addr() {
                    if let IpAddr::V4(v4) = addr.ip() {
                        if !v4.is_loopback() && is_allowed_v4(v4) {
                            let s = v4.to_string();
                            if !hosts.contains(&s) {
                                hosts.push(s);
                            }
                        }
                    }
                }
            }
        }
    }
    // Prefer RFC1918 LAN addresses before Tailscale CGNAT so home Wi-Fi is tried first.
    hosts.sort_by_key(|h| {
        let is_ts = h
            .parse::<Ipv4Addr>()
            .map(|ip| {
                let [a, b, _, _] = ip.octets();
                a == 100 && (64..=127).contains(&b)
            })
            .unwrap_or(false);
        (is_ts, h.clone())
    });
    if hosts.is_empty() {
        hosts.push("127.0.0.1".to_string());
    }
    hosts
}

#[cfg(unix)]
fn unix_ipv4_addrs() -> Vec<Ipv4Addr> {
    let mut out = Vec::new();
    unsafe {
        let mut addrs: *mut libc::ifaddrs = std::ptr::null_mut();
        if libc::getifaddrs(&mut addrs) != 0 {
            return out;
        }
        let mut cur = addrs;
        while !cur.is_null() {
            let ifa = &*cur;
            if !ifa.ifa_addr.is_null()
                && i32::from((*ifa.ifa_addr).sa_family) == libc::AF_INET
                && (ifa.ifa_flags & (libc::IFF_UP as u32)) != 0
            {
                let sin = &*(ifa.ifa_addr as *const libc::sockaddr_in);
                let ip = Ipv4Addr::from(u32::from_be(sin.sin_addr.s_addr));
                out.push(ip);
            }
            cur = ifa.ifa_next;
        }
        libc::freeifaddrs(addrs);
    }
    out
}

pub fn percent_encode(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for b in input.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~' | b',') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

pub fn build_pairing_uri(
    hosts: &[String],
    port: u16,
    fingerprint_hex: &str,
    code_hex: &str,
    name: &str,
) -> String {
    format!(
        "roomscan://pair?hosts={}&port={}&fp={}&code={}&name={}",
        percent_encode(&hosts.join(",")),
        port,
        fingerprint_hex,
        code_hex,
        percent_encode(name)
    )
}

pub fn host_display_name() -> String {
    if let Ok(h) = std::env::var("ROOM_COMPANION_NAME") {
        let trimmed = h.trim();
        if !trimmed.is_empty() {
            return trimmed.to_string();
        }
    }
    #[cfg(unix)]
    {
        let mut buf = [0u8; 128];
        let ok = unsafe { libc::gethostname(buf.as_mut_ptr() as *mut libc::c_char, buf.len()) };
        if ok == 0 {
            let end = buf.iter().position(|&b| b == 0).unwrap_or(buf.len());
            if let Ok(s) = std::str::from_utf8(&buf[..end]) {
                let t = s.trim();
                if !t.is_empty() {
                    return t.to_string();
                }
            }
        }
    }
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .ok()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "My Computer".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn private_and_tailscale_peers_allowed_public_rejected() {
        assert!(is_allowed_peer("127.0.0.1".parse().unwrap()));
        assert!(is_allowed_peer("192.168.178.42".parse().unwrap()));
        assert!(is_allowed_peer("10.0.0.5".parse().unwrap()));
        assert!(is_allowed_peer("172.16.0.1".parse().unwrap()));
        assert!(is_allowed_peer("100.106.47.27".parse().unwrap()));
        assert!(is_allowed_peer("::1".parse().unwrap()));
        assert!(is_allowed_peer("fd12:3456::1".parse().unwrap()));
        assert!(is_allowed_peer("fe80::1".parse().unwrap()));
        assert!(is_allowed_peer("::ffff:192.168.1.5".parse().unwrap()));
        assert!(is_allowed_peer("::ffff:100.106.47.27".parse().unwrap()));

        assert!(!is_allowed_peer("8.8.8.8".parse().unwrap()));
        assert!(!is_allowed_peer("1.1.1.1".parse().unwrap()));
        assert!(!is_allowed_peer("100.63.255.255".parse().unwrap()));
        assert!(!is_allowed_peer("100.128.0.1".parse().unwrap()));
        assert!(!is_allowed_peer("2001:4860:4860::8888".parse().unwrap()));
        assert!(!is_allowed_peer("::ffff:8.8.8.8".parse().unwrap()));
    }
}
