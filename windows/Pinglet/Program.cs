using System;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media.Imaging;
using System.Windows.Media;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Threading.Tasks;
using Microsoft.Toolkit.Uwp.Notifications;
using QRCoder;
using Forms = System.Windows.Forms;

namespace Pinglet;

public sealed class ToastReceiver : IEventReceiver
{
    public event Action<string>? DeliveryStatusChanged;
    public void Receive(PingletEvent item)
    {
        Application.Current.Dispatcher.BeginInvoke(() =>
        {
            try
            {
                var toast = new ToastContentBuilder().AddText(item.App).AddText(item.Title).AddText(item.Body);
                var icon = ToastIcons.Resolve(item.Icon);
                if (icon is not null) toast.AddAppLogoOverride(icon, ToastGenericAppLogoCrop.Circle);
                toast.Show();
                DeliveryStatusChanged?.Invoke($"Toast submitted at {DateTime.Now:t}");
            }
            catch (Exception e)
            {
                DeliveryStatusChanged?.Invoke($"Toast failed at {DateTime.Now:t} ({e.GetType().Name})");
            }
        });
    }
}

public static class Program
{
    [STAThread]
    public static void Main(string[] args)
    {
        if (args.Contains("--self-test"))
        {
            try { SelfTest.Run().GetAwaiter().GetResult(); Environment.ExitCode = 0; }
            catch (Exception e) { Console.Error.WriteLine(e); Environment.ExitCode = 1; }
            return;
        }
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        using var identity = new Identity();
        var receiver = new ToastReceiver();
        var server = new LocalServer(identity, receiver);
        try { server.StartAsync().GetAwaiter().GetResult(); }
        catch (Exception)
        {
            MessageBox.Show("Could not start the local server. Check whether port 47831 is already in use.", "Pinglet");
            server.DisposeAsync().AsTask().GetAwaiter().GetResult();
            return;
        }
        LanAdvertisement? advertisement = null;
        try { advertisement = new LanAdvertisement(identity.Fingerprint); }
        catch (Exception) { /* Direct QR endpoints remain available if mDNS fails. */ }
        var window = new PairWindow(identity, server, receiver);
        using var tray = new Forms.NotifyIcon { Icon = System.Drawing.SystemIcons.Application, Text = "Pinglet", Visible = true };
        void UpdateTray() => tray.Text = server.ActiveConnections == 0
            ? "Pinglet · No phone connected" : $"Pinglet · {server.ActiveConnections} phone connected";
        UpdateTray();
        server.ConnectionsChanged += () => app.Dispatcher.BeginInvoke(new Action(UpdateTray));
        var menu = new Forms.ContextMenuStrip();
        menu.Items.Add("Open Pinglet", null, (_, _) => { window.Show(); window.Activate(); });
        menu.Items.Add("Test toast", null, (_, _) => receiver.Receive(new(1, "notification", "Pinglet", "Synthetic test", "Hello from Windows.")));
        menu.Items.Add("Exit", null, (_, _) => { window.AllowClose = true; app.Shutdown(); });
        tray.ContextMenuStrip = menu;
        tray.DoubleClick += (_, _) => { window.Show(); window.Activate(); };
        window.Show();
        try { app.Run(); }
        finally { tray.Visible = false; menu.Dispose(); advertisement?.Dispose(); server.DisposeAsync().AsTask().GetAwaiter().GetResult(); }
    }
}

public sealed class PairWindow : Window
{
    public bool AllowClose { get; set; }
    private readonly Identity identity;
    private readonly LocalServer server;
    private readonly ComboBox addresses = new();
    private readonly Image qr = new() { Width = 300, Height = 300, Visibility = Visibility.Collapsed };
    private readonly TextBlock status = new() { TextWrapping = TextWrapping.Wrap };
    private readonly TextBlock connection = new() { FontSize = 16, FontWeight = FontWeights.SemiBold };
    private readonly TextBlock delivery = new() { Text = "No toast submitted yet.", TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 12) };
    private readonly TextBlock disconnect = new() { TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 12) };
    private readonly Border connectionCard = new() { CornerRadius = new CornerRadius(12), Padding = new Thickness(14), Margin = new Thickness(0, 12, 0, 18) };
    public PairWindow(Identity identity, LocalServer server, IEventReceiver receiver)
    {
        this.identity = identity; this.server = server;
        Title = "Pinglet"; Width = 440; Height = 660; WindowStartupLocation = WindowStartupLocation.CenterScreen;
        Background = Brush("#F1F5F9"); Foreground = Brush("#172B4D"); FontFamily = new FontFamily("Segoe UI");
        var panel = new StackPanel { Margin = new Thickness(20) };
        Content = new ScrollViewer { Content = panel, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        panel.Children.Add(new TextBlock { Text = "Pinglet", FontSize = 30, FontWeight = FontWeights.Bold });
        panel.Children.Add(new TextBlock { Text = "Local notification bridge", Foreground = Brush("#526780") });
        connectionCard.Child = connection;
        panel.Children.Add(connectionCard);
        panel.Children.Add(delivery);
        panel.Children.Add(disconnect);
        if (receiver is ToastReceiver toastReceiver)
            toastReceiver.DeliveryStatusChanged += text => delivery.Text = text;
        UpdateConnection();
        server.ConnectionsChanged += () => Dispatcher.BeginInvoke(new Action(UpdateConnection));
        panel.Children.Add(new TextBlock { Text = "Pair Android", FontSize = 21, FontWeight = FontWeights.SemiBold, Margin = new Thickness(0,0,0,8) });
        panel.Children.Add(new TextBlock { Text = "Select this PC's Wi-Fi address." });
        foreach (var ip in NetworkInterface.GetAllNetworkInterfaces()
            .Where(n => n.OperationalStatus == OperationalStatus.Up && n.NetworkInterfaceType != NetworkInterfaceType.Loopback)
            .SelectMany(n => n.GetIPProperties().UnicastAddresses)
            .Where(a => a.Address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(a.Address))
            .Select(a => a.Address.ToString()).Distinct())
            addresses.Items.Add(ip);
        addresses.SelectedIndex = addresses.Items.Count > 0 ? 0 : -1;
        addresses.Margin = new Thickness(0,5,0,5);
        panel.Children.Add(addresses);
        var show = new Button { Content = "Show pairing QR", Margin = new Thickness(0,4,0,4) };
        show.Click += (_, _) => ShowQr();
        StyleButton(show, true);
        panel.Children.Add(show);
        panel.Children.Add(qr);
        panel.Children.Add(status);
        status.Margin = new Thickness(0, 8, 0, 8);
        status.Foreground = Brush("#526780");
        status.Text = "Keep the QR private. Anyone with it can connect.";
        var rotate = new Button { Content = "Rotate pairing secret", Margin = new Thickness(0,4,0,4) };
        rotate.Click += (_, _) => {
            if (MessageBox.Show("Invalidate existing pairings?", "Pinglet", MessageBoxButton.YesNo) != MessageBoxResult.Yes) return;
            identity.Rotate(); server.DisconnectPeers(); qr.Source = null; qr.Visibility = Visibility.Collapsed; status.Text = "Pairing secret rotated.";
        };
        panel.Children.Add(rotate);
        StyleButton(rotate, false);
        var test = new Button { Content = "Test Windows toast" };
        test.Click += (_, _) => receiver.Receive(new(1, "notification", "Pinglet", "Synthetic test", "Hello from Windows."));
        panel.Children.Add(test);
        StyleButton(test, false);
        Closing += (_, e) => { if (!AllowClose) { e.Cancel = true; Hide(); qr.Source = null; qr.Visibility = Visibility.Collapsed; } };
    }
    private static SolidColorBrush Brush(string color) => (SolidColorBrush)new BrushConverter().ConvertFromString(color)!;
    private static void StyleButton(Button button, bool primary)
    {
        button.Padding = new Thickness(12, 8, 12, 8);
        button.Background = Brush(primary ? "#126E73" : "#FFFFFF");
        button.Foreground = Brush(primary ? "#FFFFFF" : "#172B4D");
        button.BorderBrush = Brush(primary ? "#126E73" : "#CBD5E1");
        button.Cursor = System.Windows.Input.Cursors.Hand;
    }
    private void UpdateConnection()
    {
        int count = server.ActiveConnections;
        disconnect.Text = "Last disconnect: " + server.LastDisconnect;
        connection.Text = count == 0 ? "●  Disconnected" : $"●  Connected · {count} phone{(count == 1 ? "" : "s")}";
        connectionCard.Background = Brush(count == 0 ? "#E2E8F0" : "#CCF3E4");
        connection.Foreground = Brush(count == 0 ? "#475569" : "#116346");
    }
    private void ShowQr()
    {
        if (addresses.SelectedItem is not string address) { status.Text = "No active IPv4 address found."; return; }
        using var generator = new QRCodeGenerator();
        using var data = generator.CreateQrCode(identity.PairingQr(address), QRCodeGenerator.ECCLevel.M);
        using var code = new PngByteQRCode(data);
        var image = new BitmapImage();
        image.BeginInit(); image.CacheOption = BitmapCacheOption.OnLoad;
        using var stream = new MemoryStream(code.GetGraphic(8));
        image.StreamSource = stream; image.EndInit(); image.Freeze();
        qr.Source = image;
        qr.Visibility = Visibility.Visible;
        status.Text = "Scan in Pinglet on Android. Local port 47831.";
    }
}
