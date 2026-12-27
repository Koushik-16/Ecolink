using System.Collections.Concurrent;

namespace EcoLink.Core;

/// <summary>
/// The database without the waiting: settings are read from memory, and everything is written by one thread, in order.
/// Every write waits for the disk, which would be felt in the window.
/// </summary>
internal sealed class StoreQueue : IDisposable
{
    private readonly Store _store;
    private readonly ConcurrentDictionary<string, string?> _settings = new();
    /// <summary>Settings that wait. A slider changes one many times; only the newest value is written.</summary>
    private readonly ConcurrentDictionary<string, bool> _waiting = new();
    private readonly BlockingCollection<Action> _work = [];
    private readonly Thread _writer;

    public StoreQueue(Store store)
    {
        _store = store;
        _writer = new Thread(Write) { IsBackground = true, Name = "EcoLink database" };
        _writer.Start();
    }

    /// <summary>Something could not be saved, for example because the disk is full. Comes on any thread.</summary>
    public event Action<Exception>? Failed;

    public string? Get(string key) => _settings.GetOrAdd(key, _store.Setting);

    public void Set(string key, string value)
    {
        if (_settings.TryGetValue(key, out var old) && old == value) return;
        _settings[key] = value;
        if (_waiting.TryAdd(key, true)) Add(store =>
        {
            _waiting.TryRemove(key, out _);
            store.SetSetting(key, _settings[key] ?? "");
        });
    }

    public void Add(Action<Store> write)
    {
        try
        {
            _work.Add(() => write(_store));
        }
        catch (InvalidOperationException)
        {
            // EcoLink is closing.
        }
    }

    /// <summary>Reads after everything before it was written. Waits for the disk.</summary>
    public T Read<T>(Func<Store, T> read)
    {
        using var written = new ManualResetEventSlim();
        _work.Add(written.Set);
        written.Wait();
        return read(_store);
    }

    private void Write()
    {
        foreach (var work in _work.GetConsumingEnumerable())
        {
            try
            {
                work();
            }
            catch (CoreException e)
            {
                Failed?.Invoke(e);
            }
        }
    }

    /// <summary>Writes what still waits.</summary>
    public void Dispose()
    {
        _work.CompleteAdding();
        _writer.Join();
        _work.Dispose();
        _store.Dispose();
    }
}
