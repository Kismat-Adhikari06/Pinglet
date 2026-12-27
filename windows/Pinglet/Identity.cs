using System;
using System.IO;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text.Json;

namespace Pinglet;

public sealed class Identity : IDisposable
{
    public X509Certificate2 Certificate { get; private set; }
    public string Token { get; private set; }
    public string Fingerprint => Convert.ToHexString(SHA256.HashData(Certificate.RawData)).ToLowerInvariant();
    private readonly string path;
    private readonly byte[] pfx;
    private sealed record Saved(string Pfx, string Token);
    public Identity(string? directory = null)
    {
        directory ??= Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Pinglet");
        Directory.CreateDirectory(directory);
        path = Path.Combine(directory, "identity.dat");
        if (File.Exists(path))
        {
            var bytes = ProtectedData.Unprotect(File.ReadAllBytes(path), null, DataProtectionScope.CurrentUser);
            var saved = JsonSerializer.Deserialize<Saved>(bytes) ?? throw new InvalidDataException("Invalid identity");
            pfx = Convert.FromBase64String(saved.Pfx);
            Certificate = X509CertificateLoader.LoadPkcs12(pfx, null,
                X509KeyStorageFlags.DefaultKeySet);
            Token = saved.Token;
            CryptographicOperations.ZeroMemory(bytes);
        }
        else
        {
            using var rsa = RSA.Create(3072);
            var request = new CertificateRequest("CN=Pinglet Local", rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
            request.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, true));
            request.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature | X509KeyUsageFlags.KeyEncipherment, true));
            request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(
                new OidCollection { new Oid("1.3.6.1.5.5.7.3.1") }, false));
            using var cert = request.CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-5), DateTimeOffset.UtcNow.AddYears(5));
            pfx = cert.Export(X509ContentType.Pfx);
            Certificate = X509CertificateLoader.LoadPkcs12(pfx, null, X509KeyStorageFlags.DefaultKeySet);
            Token = NewToken();
            Save();
        }
    }
    private static string NewToken() => Convert.ToHexString(RandomNumberGenerator.GetBytes(32)).ToLowerInvariant();
    private void Save()
    {
        var bytes = JsonSerializer.SerializeToUtf8Bytes(new Saved(Convert.ToBase64String(pfx), Token));
        try { File.WriteAllBytes(path, ProtectedData.Protect(bytes, null, DataProtectionScope.CurrentUser)); }
        finally { CryptographicOperations.ZeroMemory(bytes); }
    }
    public void Rotate() { Token = NewToken(); Save(); }
    public bool Authenticate(string? header)
    {
        if (header is null || !header.StartsWith("Bearer ", StringComparison.Ordinal)) return false;
        var value = System.Text.Encoding.UTF8.GetBytes(header[7..]);
        return CryptographicOperations.FixedTimeEquals(value, System.Text.Encoding.UTF8.GetBytes(Token));
    }
    public string PairingQr(string address) => JsonSerializer.Serialize(new {
        v = 1, url = $"wss://{address}:47831/ws", fp = Fingerprint, token = Token
    });
    public void Dispose() { Certificate.Dispose(); CryptographicOperations.ZeroMemory(pfx); }
}
