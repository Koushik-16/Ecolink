using System.Security.Cryptography;
using EcoLink.Core;

namespace EcoLink.Tests;

public sealed class DataTests : IDisposable
{
    private readonly string _folder = Directory.CreateTempSubdirectory("ecolink-test-").FullName;

    public void Dispose() => Directory.Delete(_folder, recursive: true);

    [Fact]
    public void DatabaseKeyIsStableAndProtected()
    {
        var path = Path.Combine(_folder, "db.key");
        var key = DatabaseKey.LoadOrCreate(path);
        Assert.Equal(32, key.Length);
        Assert.Equal(key, DatabaseKey.LoadOrCreate(path));
        if (OperatingSystem.IsWindows()) Assert.True(File.ReadAllBytes(path).AsSpan().IndexOf(key) < 0);
        // Nobody else may read it.
        else Assert.Equal(UnixFileMode.UserRead | UnixFileMode.UserWrite, File.GetUnixFileMode(path));
        Assert.NotEqual(key, DatabaseKey.LoadOrCreate(Path.Combine(_folder, "other.key")));
    }

#if WINDOWS
    [Fact]
    public async Task FirstUseByTwoCopiesAtOnceLosesNoKey()
    {
        var provider = new CngProvider("Microsoft Platform Crypto Provider");
        var tpmKey = $"EcoLink test {Guid.NewGuid():N}";
        try
        {
            var paths = Enumerable.Range(0, 3).Select(i => Path.Combine(_folder, $"{i}.key")).ToArray();
            var keys = await Task.WhenAll(paths.Select(p => Task.Run(() => DatabaseKey.LoadOrCreate(p, tpmKey))));
            Assert.Equal(keys, paths.Select(p => DatabaseKey.LoadOrCreate(p, tpmKey)));
        }
        finally
        {
            if (CngKey.Exists(tpmKey, provider)) CngKey.Open(tpmKey, provider).Delete();
        }
    }
#endif

    [Fact]
    public void ADamagedKeyFileIsReportedAndKept()
    {
        var path = Path.Combine(_folder, "db.key");
        DatabaseKey.LoadOrCreate(path);
        var bytes = File.ReadAllBytes(path);
        bytes[^1] ^= 1;
        File.WriteAllBytes(path, bytes);
        Assert.ThrowsAny<CryptographicException>(() => DatabaseKey.LoadOrCreate(path));
        Assert.Equal(bytes, File.ReadAllBytes(path));
    }

#if WINDOWS
    [Fact]
    public void AnUnknownProgramIsNotAllowedThroughTheFirewall() =>
        Assert.False(Firewall.Allows(Path.Combine(_folder, "unknown.exe")));
#endif

    [Fact]
    public void CsvEscapesNamesAndDefusesFormulas()
    {
        var csv = ActivityCsv.Create([
            new LogEntry(1, 0, "connected", "id", "Ann's \"big\", phone", ""),
            new LogEntry(2, 0, "connected", "id", "=1+1", ""),
        ]);
        Assert.Contains(",\"Ann's \"\"big\"\", phone\",id\r\n", csv);
        Assert.Contains(",'=1+1,id\r\n", csv);
    }
}
