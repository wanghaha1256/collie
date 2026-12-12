package collie

import (
	"net"
	"net/netip"
	"net/url"
	"strings"
)

var sharedGatewayIP = netip.MustParsePrefix("100.64.0.0/10")

func isPublicHTTPSOrigin(base *url.URL) bool {
	if base.Scheme != "https" || base.Hostname() == "" || base.User != nil ||
		base.RawQuery != "" || base.ForceQuery || base.Fragment != "" || strings.Trim(base.Path, "/") != "" {
		return false
	}
	host := strings.ToLower(strings.TrimSuffix(base.Hostname(), "."))
	if ip := net.ParseIP(host); ip != nil {
		addr := netip.AddrFrom16([16]byte(ip)).Unmap()
		return ip.IsGlobalUnicast() && !ip.IsPrivate() && !sharedGatewayIP.Contains(addr)
	}
	return strings.Contains(host, ".") && !strings.HasSuffix(host, ".localhost") && !strings.HasSuffix(host, ".ts.net")
}

func publicPairingURL(raw string, allowPrefix bool) bool {
	base, err := url.Parse(raw)
	if err != nil {
		return false
	}
	if allowPrefix {
		base.Path, base.RawPath = "", ""
	}
	if !isPublicHTTPSOrigin(base) {
		return false
	}
	host := strings.ToLower(strings.TrimSuffix(base.Hostname(), "."))
	return !strings.HasSuffix(host, ".local") && !strings.HasSuffix(host, ".internal") && !strings.HasSuffix(host, ".home.arpa")
}

func (s *Server) pairingHTTPSAddress() string {
	for _, raw := range s.publicURLs {
		addr := strings.TrimRight(strings.TrimSpace(raw), "/")
		if publicPairingURL(addr, false) {
			return addr
		}
	}
	return ""
}

// Keep APNS origins path-free. Only phone pairing needs the relay's full
// public path. A manual -url takes precedence over the outbound endpoint.
func (s *Server) phonePairingAddress() string {
	if s.mobileRelay == nil {
		return s.pairingHTTPSAddress()
	}
	raw := s.mobileRelay.publicBase()
	for _, v := range s.publicURLs {
		if v = strings.TrimRight(strings.TrimSpace(v), "/"); v != "" {
			raw = v
			break
		}
	}
	if !publicPairingURL(raw, true) {
		return ""
	}
	return raw
}
