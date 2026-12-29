using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace PasteBounce
{
    /// <summary>One Ethernet, Wi-Fi or VPN connection of this PC.</summary>
    internal sealed class Network
    {
        private static readonly string[] VirtualWords = { "virtual", "hyper-v", "vmware", "virtualbox", "vpn", "tap-", "tunnel", "wireguard", "wintun", "tailscale", "zerotier", "bluetooth", "loopback" };

        public string Id;
        public string Name;
        public IPAddress[] Addresses;
        public bool HasGateway;
        /// <summary>A real Ethernet or Wi-Fi card, not a VPN or a virtual machine's network.</summary>
        public bool IsCard;

        public override string ToString() { return Name + "  (" + string.Join(", ", Addresses.Select(a => a.ToString())) + (IsCard ? ")" : ", VPN or virtual)"); }

        /// <summary>Connections that work right now, the likeliest ones first.</summary>
        public static Network[] All()
        {
            var found = new List<Network>();
            try
            {
                foreach (NetworkInterface nic in NetworkInterface.GetAllNetworkInterfaces())
                {
                    if (nic.OperationalStatus != OperationalStatus.Up || nic.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                    IPInterfaceProperties p = nic.GetIPProperties();
                    IPAddress[] addresses = p.UnicastAddresses.Select(a => a.Address).Where(a => a.AddressFamily == AddressFamily.InterNetwork).ToArray();
                    if (addresses.Length == 0) continue;
                    bool cardType = nic.NetworkInterfaceType == NetworkInterfaceType.Ethernet || nic.NetworkInterfaceType == NetworkInterfaceType.GigabitEthernet
                        || nic.NetworkInterfaceType == NetworkInterfaceType.Wireless80211;
                    string about = (nic.Name + " " + nic.Description).ToLowerInvariant();
                    found.Add(new Network
                    {
                        Id = nic.Id,
                        Name = nic.Name,
                        Addresses = addresses,
                        HasGateway = p.GatewayAddresses.Any(g => g.Address.AddressFamily == AddressFamily.InterNetwork && !g.Address.Equals(IPAddress.Any)),
                        IsCard = cardType && !VirtualWords.Any(about.Contains)
                    });
                }
            }
            catch (Exception e) { Log.Write("Network connections: " + e.Message); }
            return found.OrderByDescending(n => n.IsCard).ThenByDescending(n => n.HasGateway).ToArray();
        }

        /// <summary>
        /// The addresses to type into the phone. On automatic, a VPN that happens to be on (Proton, for example) is left
        /// out: its address would only work until it is switched off.
        /// </summary>
        public static IPAddress[] AddressesFor(string chosen)
        {
            Network[] all = All();
            if (chosen != "") return all.Where(n => n.Id == chosen).SelectMany(n => n.Addresses).ToArray();
            Network[] best = all.Where(n => n.IsCard && n.HasGateway).ToArray();
            if (best.Length == 0) best = all.Where(n => n.IsCard).ToArray();
            if (best.Length == 0) best = all.Where(n => n.HasGateway).ToArray();
            return best.SelectMany(n => n.Addresses).ToArray();
        }

        /// <summary>Asked before Windows is, so that nobody allows a port in the firewall that can't be used.</summary>
        public static bool IsTaken(int port)
        {
            try { return IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners().Any(l => l.Port == port); }
            catch (NetworkInformationException) { return false; }
        }

        /// <summary>Whether a phone may come in through this address of the PC.</summary>
        public static bool Accepts(string chosen, IPAddress local)
        {
            return chosen == "" || IPAddress.IsLoopback(local) || AddressesFor(chosen).Contains(local);
        }
    }
}
