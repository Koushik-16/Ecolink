using System.Runtime.InteropServices;
using EcoLink.Core;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Rfcomm;
using Windows.Devices.Radios;
using Windows.Networking.Sockets;
using Windows.Storage.Streams;

namespace EcoLink.App.Services;

/// <summary>
/// Lets devices that are paired in the Bluetooth settings connect when there is no common network. EcoLink's own
/// encryption and trust are used on top, exactly as on Wi-Fi. Works with every Bluetooth version.
/// </summary>
internal sealed class BluetoothLink : IDisposable
{
    /// <summary>Part of the protocol.</summary>
    private static readonly Guid Service = new("284f4860-a8c7-48df-ba4d-72bec4b412d7");
    private const uint NameAttribute = 0x100;
    /// <summary>SDP type of a text of up to 255 bytes in UTF-8.</summary>
    private const byte TextType = 0x25;

    private readonly Func<RadioChannel, RadioLink?> _open;
    private readonly SemaphoreSlim _gate = new(1);
    private Radio? _radio;
    private RfcommServiceProvider? _provider;
    private StreamSocketListener? _listener;
    private bool _disposed;

    /// <param name="open">Is called on any thread.</param>
    public BluetoothLink(Func<RadioChannel, RadioLink?> open)
    {
        _open = open;
        _ = Task.Run(FindRadioAsync);
    }

    private async Task FindRadioAsync()
    {
        try
        {
            if (await BluetoothAdapter.GetDefaultAsync() is not { IsClassicSupported: true } adapter) return;
            _radio = await adapter.GetRadioAsync();
            if (_radio is null) return;
            _radio.StateChanged += OnRadioChanged;
        }
        catch (Exception e) when (e is COMException or UnauthorizedAccessException)
        {
            return;
        }
        await UpdateAsync();
    }

    private void OnRadioChanged(Radio sender, object args) => _ = Task.Run(UpdateAsync);

    /// <summary>Listens while Bluetooth is on.</summary>
    private async Task UpdateAsync()
    {
        await _gate.WaitAsync();
        try
        {
            var on = !_disposed && _radio is { State: RadioState.On };
            if (on == _provider is not null) return;
            if (on) await StartAsync();
            else Stop();
        }
        catch (Exception e) when (e is COMException or UnauthorizedAccessException or FileNotFoundException)
        {
            // Bluetooth was just turned off. The next change tries again.
            Stop();
        }
        finally
        {
            _gate.Release();
        }
    }

    private async Task StartAsync()
    {
        var provider = await RfcommServiceProvider.CreateAsync(RfcommServiceId.FromUuid(Service));
        _provider = provider;
        _listener = new StreamSocketListener();
        _listener.ConnectionReceived += (_, e) => Serve(e.Socket);
        await _listener.BindServiceNameAsync(
            provider.ServiceId.AsString(), SocketProtectionLevel.BluetoothEncryptionWithAuthentication);
        using var name = new DataWriter { UnicodeEncoding = UnicodeEncoding.Utf8 };
        name.WriteByte(TextType);
        name.WriteByte((byte)"EcoLink".Length);
        name.WriteString("EcoLink");
        provider.SdpRawAttributes[NameAttribute] = name.DetachBuffer();
        provider.StartAdvertising(_listener);
    }

    private void Stop()
    {
        try
        {
            if (_listener is not null) _provider?.StopAdvertising();
        }
        catch (COMException)
        {
            // It was not advertising.
        }
        _listener?.Dispose();
        (_provider, _listener) = (null, null);
    }

    private void Serve(StreamSocket socket)
    {
        var channel = new Channel(socket);
        if (_open(channel) is not { } link)
        {
            channel.Disconnect();
            return;
        }
        new Thread(() => Read(socket, channel, link)) { IsBackground = true, Name = "EcoLink Bluetooth" }.Start();
    }

    private static void Read(StreamSocket socket, Channel channel, RadioLink link)
    {
        try
        {
            using var input = socket.InputStream.AsStreamForRead(0);
            var buffer = new byte[8 * 1024];
            while (input.Read(buffer) is > 0 and var count) link.Received(buffer[..count]);
        }
        catch (Exception e) when (IsClosed(e))
        {
            // The device is out of reach.
        }
        finally
        {
            link.Closed();
            link.Dispose();
            channel.Disconnect();
        }
    }

    private static bool IsClosed(Exception e) => e is IOException or COMException or ObjectDisposedException or OperationCanceledException;

    private sealed class Channel(StreamSocket socket) : RadioChannel
    {
        private readonly Stream _output = socket.OutputStream.AsStreamForWrite(0);
        private int _closed;

        public bool Write(byte[] data)
        {
            try
            {
                _output.Write(data);
                _output.Flush();
                return true;
            }
            catch (Exception e) when (IsClosed(e))
            {
                return false;
            }
        }

        public void Disconnect()
        {
            if (Interlocked.Exchange(ref _closed, 1) == 0) socket.Dispose();
        }
    }

    public void Dispose()
    {
        _disposed = true;
        if (_radio is not null) _radio.StateChanged -= OnRadioChanged;
        _ = Task.Run(UpdateAsync);
    }
}
