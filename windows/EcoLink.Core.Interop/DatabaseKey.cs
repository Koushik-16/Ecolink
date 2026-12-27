using System.Security.Cryptography;

namespace EcoLink.Core;

/// <summary>
/// The random key of the local database. On disk it is wrapped by a key inside the TPM, or by
/// the Windows account (DPAPI) if the TPM cannot be used.
/// </summary>
public static class DatabaseKey
{
    private const byte Tpm = 1;
    private const byte Dpapi = 2;
    private const string DefaultTpmKeyName = "EcoLink database key";
    private static readonly CngProvider TpmProvider = new("Microsoft Platform Crypto Provider");

    /// <summary>Returns the saved key, or creates one if the file does not exist.</summary>
    /// <exception cref="CryptographicException">The saved key can no longer be unwrapped.</exception>
    public static byte[] LoadOrCreate(string path) => LoadOrCreate(path, DefaultTpmKeyName);

    /// <summary>
    /// Moves the database and its key into a new folder, both or neither: one is worthless without the other.
    /// </summary>
    /// <exception cref="IOException">A file is still in use. Nothing was moved.</exception>
    public static string MoveToBackup(string directory)
    {
        var backup = Path.Combine(directory, $"backup-{DateTime.Now:yyyyMMdd-HHmmss}");
        Directory.CreateDirectory(backup);
        var moved = new List<(string From, string To)>();
        try
        {
            foreach (var name in new[] { "ecolink.db", "ecolink.db-wal", "ecolink.db-shm", "db.key" })
            {
                var (from, to) = (Path.Combine(directory, name), Path.Combine(backup, name));
                if (!File.Exists(from)) continue;
                File.Move(from, to);
                moved.Add((from, to));
            }
            return backup;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            foreach (var (from, to) in moved) File.Move(to, from);
            Directory.Delete(backup);
            throw;
        }
    }

    internal static byte[] LoadOrCreate(string path, string tpmKeyName)
    {
        if (File.Exists(path))
        {
            var saved = File.ReadAllBytes(path);
            return saved.Length < 2
                ? throw new CryptographicException("The key file is damaged.")
                : saved[0] switch
                {
                    Tpm => UnwrapWithTpm(saved.AsSpan(1), tpmKeyName),
                    Dpapi => ProtectedData.Unprotect(saved[1..], null, DataProtectionScope.CurrentUser),
                    _ => throw new CryptographicException("The key file is damaged."),
                };
        }
        var key = RandomNumberGenerator.GetBytes(32);
        // Written under another name first, so a crash cannot leave half a key behind.
        var temporary = path + ".new";
        File.WriteAllBytes(temporary, Wrap(key, tpmKeyName));
        File.Move(temporary, path);
        return key;
    }

    private static byte[] Wrap(byte[] key, string tpmKeyName)
    {
        try
        {
            using var rsa = new RSACng(OpenOrCreateTpmKey(tpmKeyName));
            byte[] wrapped = [Tpm, .. rsa.Encrypt(key, RSAEncryptionPadding.OaepSHA256)];
            // Some TPMs accept a key but fail to use it: check before relying on it.
            if (UnwrapWithTpm(wrapped.AsSpan(1), tpmKeyName).AsSpan().SequenceEqual(key)) return wrapped;
        }
        catch (CryptographicException)
        {
            // No usable TPM.
        }
        return [Dpapi, .. ProtectedData.Protect(key, null, DataProtectionScope.CurrentUser)];
    }

    private static byte[] UnwrapWithTpm(ReadOnlySpan<byte> wrapped, string tpmKeyName)
    {
        using var rsa = new RSACng(CngKey.Open(tpmKeyName, TpmProvider));
        return rsa.Decrypt(wrapped.ToArray(), RSAEncryptionPadding.OaepSHA256);
    }

    private static CngKey OpenOrCreateTpmKey(string name)
    {
        // Two simultaneous creations do not fail: the second key silently replaces the first,
        // and whatever the first one wrapped is lost. So only one process may create at a time.
        using var mutex = new Mutex(false, $@"Local\{name}");
        try
        {
            mutex.WaitOne();
        }
        catch (AbandonedMutexException)
        {
            // The previous owner crashed; the lock is ours now.
        }
        try
        {
            return CngKey.Exists(name, TpmProvider) ? CngKey.Open(name, TpmProvider) : CreateTpmKey(name);
        }
        finally
        {
            mutex.ReleaseMutex();
        }
    }

    private static CngKey CreateTpmKey(string name)
    {
        var parameters = new CngKeyCreationParameters
        {
            Provider = TpmProvider,
            ExportPolicy = CngExportPolicies.None,
            KeyUsage = CngKeyUsages.Decryption,
        };
        parameters.Parameters.Add(new CngProperty("Length", BitConverter.GetBytes(2048), CngPropertyOptions.None));
        return CngKey.Create(CngAlgorithm.Rsa, name, parameters);
    }
}
