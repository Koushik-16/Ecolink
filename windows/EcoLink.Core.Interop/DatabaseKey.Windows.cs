using System.Security.Cryptography;

namespace EcoLink.Core;

/// <summary>On Windows, a key inside the TPM wraps it, or the Windows account (DPAPI) if the TPM cannot be used.</summary>
public static partial class DatabaseKey
{
    private const byte Tpm = 1;
    private const byte Dpapi = 2;
    private const string DefaultName = "EcoLink database key";
    private static readonly CngProvider TpmProvider = new("Microsoft Platform Crypto Provider");

    private static byte[] Unwrap(byte[] saved, string tpmKeyName) => saved[0] switch
    {
        Tpm => UnwrapWithTpm(saved.AsSpan(1), tpmKeyName),
        Dpapi => ProtectedData.Unprotect(saved[1..], null, DataProtectionScope.CurrentUser),
        _ => throw new CryptographicException("The key file is damaged."),
    };

    private static void WritePrivate(string path, byte[] wrapped) => File.WriteAllBytes(path, wrapped);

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
