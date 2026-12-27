using System.Net.Sockets;

namespace EcoLink.Linux.Services;

/// <summary>EcoLink runs once for each user. A second start only hands its files over and shows the window.</summary>
internal sealed class OnlyCopy : IDisposable
{
    private readonly FileStream _lock;
    private readonly string _address;
    private Socket? _listener;

    private OnlyCopy(FileStream held, string address) => (_lock, _address) = (held, address);

    /// <summary>Null if EcoLink already runs; then it got the message.</summary>
    public static OnlyCopy? Take(string folder, string[] message)
    {
        // The folder for running programs is empty after each sign-in and belongs to this user alone.
        if (Environment.GetEnvironmentVariable("XDG_RUNTIME_DIR") is { Length: > 0 } running && Directory.Exists(running)) running = Path.Combine(running, "ecolink");
        else running = folder;
        // Test copies with another data folder do not count.
        running += Environment.GetEnvironmentVariable("ECOLINK_DATA_DIR") is null ? "" : "-test";
        Directory.CreateDirectory(running);
        var address = Path.Combine(running, "socket");
        try
        {
            return new OnlyCopy(new FileStream(Path.Combine(running, "lock"), FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None), address);
        }
        catch (IOException)
        {
            try
            {
                using var socket = new Socket(AddressFamily.Unix, SocketType.Stream, ProtocolType.Unspecified);
                socket.Connect(new UnixDomainSocketEndPoint(address));
                using var writer = new StreamWriter(new NetworkStream(socket));
                foreach (var line in message) writer.WriteLine(line);
            }
            catch (SocketException)
            {
                // It is starting or ending right now.
            }
            return null;
        }
    }

    /// <param name="received">Gets the files, or nothing if only the window is wanted. Comes on another thread.</param>
    public void Listen(Action<string[]> received)
    {
        // Left over from a crash. The lock says that nobody uses it.
        File.Delete(_address);
        _listener = new Socket(AddressFamily.Unix, SocketType.Stream, ProtocolType.Unspecified);
        _listener.Bind(new UnixDomainSocketEndPoint(_address));
        _listener.Listen(4);
        new Thread(() =>
        {
            try
            {
                while (true)
                {
                    using var socket = _listener.Accept();
                    socket.ReceiveTimeout = 2000;
                    using var reader = new StreamReader(new NetworkStream(socket));
                    received(reader.ReadToEnd().Split('\n', StringSplitOptions.RemoveEmptyEntries));
                }
            }
            catch (Exception e) when (e is SocketException or ObjectDisposedException or IOException)
            {
                // EcoLink ends.
            }
        }) { IsBackground = true, Name = "EcoLink start" }.Start();
    }

    public void Dispose()
    {
        _listener?.Dispose();
        _lock.Dispose();
    }
}
