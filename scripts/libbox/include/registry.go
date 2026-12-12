// Android registry for the configuration emitted by data/Compiler.kt.
// The full desktop registry also pulls in server implementations and unrelated
// outbound protocols. Keep the registrations here in sync with the importer.
package include

import (
	"github.com/sagernet/sing-box/adapter/certificate"
	"github.com/sagernet/sing-box/adapter/endpoint"
	"github.com/sagernet/sing-box/adapter/inbound"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/adapter/service"
	"github.com/sagernet/sing-box/dns"
	"github.com/sagernet/sing-box/dns/transport"
	"github.com/sagernet/sing-box/dns/transport/fakeip"
	"github.com/sagernet/sing-box/dns/transport/local"
	"github.com/sagernet/sing-box/protocol/block"
	"github.com/sagernet/sing-box/protocol/direct"
	"github.com/sagernet/sing-box/protocol/group"
	"github.com/sagernet/sing-box/protocol/shadowsocks"
	"github.com/sagernet/sing-box/protocol/trojan"
	"github.com/sagernet/sing-box/protocol/tun"
	"github.com/sagernet/sing-box/protocol/vless"
	"github.com/sagernet/sing-box/protocol/vmess"
)

func InboundRegistry() *inbound.Registry {
	r := inbound.NewRegistry()
	tun.RegisterInbound(r)
	return r
}

func OutboundRegistry() *outbound.Registry {
	r := outbound.NewRegistry()
	block.RegisterOutbound(r)
	direct.RegisterOutbound(r)
	group.RegisterSelector(r)
	group.RegisterURLTest(r)
	shadowsocks.RegisterOutbound(r)
	trojan.RegisterOutbound(r)
	vless.RegisterOutbound(r)
	vmess.RegisterOutbound(r)
	return r
}

func DNSTransportRegistry() *dns.TransportRegistry {
	r := dns.NewTransportRegistry()
	local.RegisterTransport(r)
	transport.RegisterUDP(r)
	transport.RegisterTCP(r)
	transport.RegisterTLS(r)
	transport.RegisterHTTPS(r)
	fakeip.RegisterTransport(r)
	return r
}

func ServiceRegistry() *service.Registry {
	r := service.NewRegistry()
	registerOOMKillerService(r)
	return r
}

func EndpointRegistry() *endpoint.Registry { return endpoint.NewRegistry() }

func CertificateProviderRegistry() *certificate.Registry { return certificate.NewRegistry() }
