using System;
using System.Net;
using System.Net.WebSockets;
using System.Text;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Logging;

namespace Pinglet;

public sealed record PingletEvent(int V, string Kind, string App, string Title, string Body);

public interface IEventReceiver
{
    void Receive(PingletEvent item);
}

/// <summary>Local TLS WebSocket transport. No notification bodies are logged or persisted.</summary>
public sealed class LocalServer : IAsyncDisposable
{
    private readonly Identity identity;
    private readonly IEventReceiver receiver;
    private WebApplication? app;
    private CancellationTokenSource sessions = new();
    private int connections;
    public int ActiveConnections => Volatile.Read(ref connections);
    public event Action? ConnectionsChanged;
    public LocalServer(Identity identity, IEventReceiver receiver) { this.identity = identity; this.receiver = receiver; }
    public async Task StartAsync(IPAddress? address = null, int port = 47831)
    {
        var builder = WebApplication.CreateSlimBuilder();
        builder.Logging.ClearProviders();
        builder.WebHost.ConfigureKestrel(options => options.Listen(address ?? IPAddress.Any, port,
            listen => listen.UseHttps(identity.Certificate)));
        app = builder.Build();
        app.UseWebSockets(new WebSocketOptions { KeepAliveInterval = Timeout.InfiniteTimeSpan });
        app.Map("/ws", Handle);
        await app.StartAsync();
    }
    public string[] Addresses => app?.Urls is { } urls ? System.Linq.Enumerable.ToArray(urls) : Array.Empty<string>();
    public void DisconnectPeers() { sessions.Cancel(); sessions.Dispose(); sessions = new CancellationTokenSource(); }
    private async Task Handle(HttpContext context)
    {
        if (!context.WebSockets.IsWebSocketRequest || !identity.Authenticate(context.Request.Headers.Authorization.ToString()))
        { context.Response.StatusCode = 401; return; }
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(context.RequestAborted, sessions.Token);
        using var ws = await context.WebSockets.AcceptWebSocketAsync();
        Interlocked.Increment(ref connections);
        ConnectionsChanged?.Invoke();
        var buffer = new byte[16384];
        try
        {
            while (ws.State == WebSocketState.Open && !linked.IsCancellationRequested)
            {
                int count = 0;
                WebSocketReceiveResult part;
                do
                {
                    if (count == buffer.Length) { ws.Abort(); return; }
                    part = await ws.ReceiveAsync(new ArraySegment<byte>(buffer, count, buffer.Length - count), linked.Token);
                    if (part.MessageType == WebSocketMessageType.Close) return;
                    if (part.MessageType != WebSocketMessageType.Text) { ws.Abort(); return; }
                    count += part.Count;
                } while (!part.EndOfMessage);
                try
                {
                    var item = JsonSerializer.Deserialize<PingletEvent>(buffer.AsSpan(0, count),
                        new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
                    if (item is { V: 1 } && (item.Kind == "notification" || item.Kind == "call")
                        && item.App is { Length: <= 120 } && item.Title is { Length: <= 240 }
                        && item.Body is { Length: <= 2000 }) receiver.Receive(item);
                }
                catch (JsonException) { ws.Abort(); return; }
            }
        }
        catch (OperationCanceledException) { }
        catch (WebSocketException) { }
        finally
        {
            Array.Clear(buffer);
            Interlocked.Decrement(ref connections);
            ConnectionsChanged?.Invoke();
        }
    }
    public async ValueTask DisposeAsync()
    {
        sessions.Cancel();
        if (app is not null) { await app.StopAsync(); await app.DisposeAsync(); }
        sessions.Dispose();
    }
}
