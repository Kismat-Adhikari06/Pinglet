using Makaretu.Dns;

namespace Pinglet;

public sealed class LanAdvertisement : System.IDisposable
{
    private readonly ServiceDiscovery discovery = new();
    private readonly ServiceProfile profile;
    public LanAdvertisement(string fingerprint)
    {
        profile = new ServiceProfile("Pinglet-" + fingerprint[..16], "_pinglet._tcp", 47831);
        discovery.Advertise(profile);
        discovery.Announce(profile);
    }
    public void Dispose()
    {
        discovery.Unadvertise(profile);
        discovery.Dispose();
    }
}
