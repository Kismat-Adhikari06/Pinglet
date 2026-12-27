using System;
using System.IO;
using System.Net;
using System.Net.WebSockets;
using System.Security.Cryptography;
using System.Text;
using System.Threading.Tasks;

namespace Pinglet;

internal sealed class TestReceiver : IEventReceiver
{
    internal readonly TaskCompletionSource<PingletEvent> Received = new(TaskCreationOptions.RunContinuationsAsynchronously);
    public void Receive(PingletEvent item) => Received.TrySetResult(item);
}
internal static class SelfTest
{
    internal static async Task Run()
    {
        var dir = Path.Combine(Path.GetTempPath(), "Pinglet-test-" + Guid.NewGuid().ToString("N"));
        using var identity = new Identity(dir);
        var receiver = new TestReceiver();
        await using var server = new LocalServer(identity, receiver);
        try
        {
            await server.StartAsync(IPAddress.Loopback, 0);
            var url = server.Addresses[0].Replace("https://", "wss://") + "/ws";
            using (var untrusted = Create(identity, identity.Token, false))
            {
                try { await untrusted.ConnectAsync(new Uri(url), default); throw new Exception("Invalid certificate accepted"); }
                catch (WebSocketException) { }
            }
            using (var bad = Create(identity, "wrong"))
            {
                try { await bad.ConnectAsync(new Uri(url), default); throw new Exception("Invalid token accepted"); }
                catch (WebSocketException) { }
            }
            using (var good = Create(identity, identity.Token))
            {
                await good.ConnectAsync(new Uri(url), default);
                var bytes = Encoding.UTF8.GetBytes("""{"v":1,"kind":"notification","app":"Test","title":"Synthetic","body":"Hello"}""");
                await good.SendAsync(bytes.AsMemory(), WebSocketMessageType.Text, true, default);
                var result = await receiver.Received.Task.WaitAsync(TimeSpan.FromSeconds(10));
                if (result.Title != "Synthetic") throw new Exception("Unexpected event");
                good.Abort();
            }
            Console.WriteLine("TLS pinning, authentication and synthetic delivery passed.");
        }
        finally { try { Directory.Delete(dir, true); } catch (IOException) { } }
    }
    private static ClientWebSocket Create(Identity identity, string token, bool trustPin = true)
    {
        var ws = new ClientWebSocket();
        ws.Options.SetRequestHeader("Authorization", "Bearer " + token);
        ws.Options.RemoteCertificateValidationCallback = (_, cert, _, _) =>
            trustPin && cert is not null && Convert.ToHexString(SHA256.HashData(cert.GetRawCertData())).ToLowerInvariant() == identity.Fingerprint;
        return ws;
    }
}
