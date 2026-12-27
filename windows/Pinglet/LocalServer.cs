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

public sealed record PingletEvent(int V, string Kind, string App, string Title, string Body, string? Id = null, string? Icon = null);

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
    private readonly object deliveredLock = new();
    private readonly System.Collections.Generic.HashSet<string> delivered = new();
    private readonly System.Collections.Generic.Queue<string> deliveryOrder = new();
    public int ActiveConnections => Volatile.Read(ref connections);
    public string LastDisconnect { get; private set; } = "No disconnect recorded.";
    public event Action? ConnectionsChanged;
    public LocalServer(Identity identity, IEventReceiver receiver) { this.identity = identity; this.receiver = receiver; }
    public async Task StartAsync(IPAddress? address = null, int port = 47831)
    {
        var builder = WebApplication.CreateSlimBuilder();
        builder.Logging.ClearProviders();
        builder.WebHost.ConfigureKestrel(options => options.Listen(address ?? IPAddress.Any, port,
            listen => listen.UseHttps(identity.Certificate)));
        app = builder.Build();
        app.UseWebSockets(new WebSocketOptions {
            KeepAliveInterval = TimeSpan.FromSeconds(90),
            KeepAliveTimeout = TimeSpan.FromSeconds(20)
        });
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
        context.Response.Headers["X-Pinglet-Ack"] = "1";
        context.Response.Headers["X-Pinglet-Icons"] = "1";
        using var ws = await context.WebSockets.AcceptWebSocketAsync();
        Interlocked.Increment(ref connections);
        ConnectionsChanged?.Invoke();
        var buffer = new byte[49152];
        string endReason = "Connection ended";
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
                    if (part.MessageType == WebSocketMessageType.Close) { endReason = "Peer closed"; return; }
                    if (part.MessageType != WebSocketMessageType.Text) { ws.Abort(); return; }
                    count += part.Count;
                } while (!part.EndOfMessage);
                try
                {
                    var item = JsonSerializer.Deserialize<PingletEvent>(buffer.AsSpan(0, count),
                        new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
                    if (item is { V: 1 } && (item.Kind == "notification" || item.Kind == "call")
                        && item.App is { Length: <= 120 } && item.Title is { Length: <= 240 }
                        && item.Body is { Length: <= 2000 })
                    {
                        if (item.Icon is { Length: > 16384 }) item = item with { Icon = null };
                        bool forward = true;
                        if (item.Id is { Length: 36 } && Guid.TryParseExact(item.Id, "D", out _))
                        {
                            lock (deliveredLock)
                            {
                                forward = delivered.Add(item.Id);
                                if (forward)
                                {
                                    deliveryOrder.Enqueue(item.Id);
                                    if (deliveryOrder.Count > 512) delivered.Remove(deliveryOrder.Dequeue());
                                }
                            }
                            if (forward) receiver.Receive(item);
                            var ack = JsonSerializer.SerializeToUtf8Bytes(new { ack = item.Id });
                            await ws.SendAsync(ack.AsMemory(), WebSocketMessageType.Text, true, linked.Token);
                        }
                        else receiver.Receive(item);
                    }
                }
                catch (JsonException) { ws.Abort(); return; }
            }
        }
        catch (OperationCanceledException) { endReason = "Request cancelled"; }
        catch (WebSocketException e)
        {
            endReason = "WebSocket " + e.WebSocketErrorCode;
            if (e.InnerException is System.Net.Sockets.SocketException socketError)
                endReason += " / " + socketError.SocketErrorCode;
            else if (e.InnerException is not null) endReason += " / " + e.InnerException.GetType().Name;
        }
        finally
        {
            Array.Clear(buffer);
            LastDisconnect = $"{DateTime.Now:T} · {endReason}";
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
