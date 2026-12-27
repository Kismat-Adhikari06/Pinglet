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
    internal int Count;
    public void Receive(PingletEvent item) { System.Threading.Interlocked.Increment(ref Count); Received.TrySetResult(item); }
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
                var id = Guid.NewGuid().ToString();
                var encoder = new System.Windows.Media.Imaging.PngBitmapEncoder();
                var bitmap = System.Windows.Media.Imaging.BitmapSource.Create(1, 1, 96, 96,
                    System.Windows.Media.PixelFormats.Bgra32, null, new byte[] { 0, 128, 255, 255 }, 4);
                encoder.Frames.Add(System.Windows.Media.Imaging.BitmapFrame.Create(bitmap));
                using var png = new MemoryStream();
                encoder.Save(png);
                var icon = Convert.ToBase64String(png.ToArray());
                var bytes = System.Text.Json.JsonSerializer.SerializeToUtf8Bytes(new {
                    v = 1, id, kind = "notification", app = "Test", title = "Synthetic", body = "Hello", icon
                });
                await good.SendAsync(bytes.AsMemory(), WebSocketMessageType.Text, true, default);
                var result = await receiver.Received.Task.WaitAsync(TimeSpan.FromSeconds(10));
                if (result.Title != "Synthetic") throw new Exception("Unexpected event");
                if (result.Icon != icon || ToastIcons.Resolve(result.Icon, Path.Combine(dir, "icons")) is null ||
                    ToastIcons.Resolve("not an image", Path.Combine(dir, "icons")) is not null)
                    throw new Exception("Icon validation failed");
                var reply = new byte[128];
                using var timeout = new System.Threading.CancellationTokenSource(TimeSpan.FromSeconds(10));
                var ack = await good.ReceiveAsync(reply.AsMemory(), timeout.Token);
                if (!Encoding.UTF8.GetString(reply, 0, ack.Count).Contains(id)) throw new Exception("Missing acknowledgment");
                await good.SendAsync(bytes.AsMemory(), WebSocketMessageType.Text, true, timeout.Token);
                await good.ReceiveAsync(reply.AsMemory(), timeout.Token);
                if (receiver.Count != 1) throw new Exception("Duplicate event delivered");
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
